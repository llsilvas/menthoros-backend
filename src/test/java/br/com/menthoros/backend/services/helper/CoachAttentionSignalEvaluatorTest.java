package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.MotivoRevisaoProva;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.TipoTreino;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("CoachAttentionSignalEvaluator")
class CoachAttentionSignalEvaluatorTest {

    private final CoachAttentionSignalEvaluator evaluator = new CoachAttentionSignalEvaluator();

    @Nested
    @DisplayName("avaliarFadiga")
    class AvaliarFadiga {

        @Test
        @DisplayName("TSB nulo → sem sinal")
        void tsbNulo() {
            assertThat(evaluator.avaliarFadiga(null)).isEmpty();
        }

        @Test
        @DisplayName("TSB ≤ -35 (fadiga excessiva) → CRITICA com rationale e sourceRules")
        void critica() {
            var sinal = evaluator.avaliarFadiga(-40.0).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.FADIGA);
            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias()).singleElement()
                    .satisfies(e -> assertThat(e.label()).isEqualTo("TSB"));
            assertThat(sinal.rationale()).contains("TSB em -40.0").contains("FADIGA_EXCESSIVA").contains("overtraining");
            assertThat(sinal.sourceRules())
                    .contains("CoachAttentionSignalEvaluator.avaliarFadiga")
                    .contains("FaixaTsb.FADIGA_EXCESSIVA");
        }

        @Test
        @DisplayName("TSB em (-35,-30] (fadiga alta) → ALTA com rationale de fadiga elevada (não overtraining)")
        void alta() {
            var sinal = evaluator.avaliarFadiga(-32.0).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("-32.0").contains("FADIGA_ALTA").contains("fadiga elevada");
            assertThat(sinal.rationale()).doesNotContain("overtraining");
            assertThat(sinal.sourceRules()).contains("FaixaTsb.FADIGA_ALTA");
        }

        @Test
        @DisplayName("TSB em (-30,-10] (fadiga moderada) → MEDIA com rationale mencionando ATENCAO")
        void media() {
            var sinal = evaluator.avaliarFadiga(-15.0).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.rationale()).contains("-15.0").contains("ACUMULANDO_FADIGA");
            assertThat(sinal.sourceRules()).contains("FaixaTsb.ACUMULANDO_FADIGA");
        }

        @Test
        @DisplayName("TSB em forma ideal/recuperando (INFO) → sem sinal")
        void formaIdeal() {
            assertThat(evaluator.avaliarFadiga(5.0)).isEmpty();
        }
    }

    @Nested
    @DisplayName("avaliarSobrecarga")
    class AvaliarSobrecarga {

        @Test
        @DisplayName("sem flags → sem sinal")
        void semFlags() {
            assertThat(evaluator.avaliarSobrecarga(false, false, false, false, null)).isEmpty();
        }

        @Test
        @DisplayName("sobrecarga → ALTA com rationale de sobrecarga e sourceRules corretos")
        void sobrecargaAlta() {
            var sinal = evaluator.avaliarSobrecarga(true, false, false, false, null).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.SOBRECARGA);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("sobrecarga ativa");
            assertThat(sinal.sourceRules())
                    .contains("CoachAttentionSignalEvaluator.avaliarSobrecarga")
                    .contains("PlanoMetaDados.alertaSobrecarga");
        }

        @Test
        @DisplayName("necessita descanso → ALTA com rationale de descanso como flag prioritário")
        void necessitaDescansoAlta() {
            var sinal = evaluator.avaliarSobrecarga(false, true, false, false, null).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("descanso");
            assertThat(sinal.sourceRules()).contains("PlanoMetaDados.alertaNecessitaDescanso");
        }

        @Test
        @DisplayName("sobrecarga + descanso → rationale prioriza sobrecarga; sourceRules inclui ambos")
        void sobrecargaEDescanso() {
            var sinal = evaluator.avaliarSobrecarga(true, true, false, false, null).orElseThrow();
            assertThat(sinal.rationale()).contains("sobrecarga ativa");
            assertThat(sinal.sourceRules())
                    .contains("PlanoMetaDados.alertaSobrecarga")
                    .contains("PlanoMetaDados.alertaNecessitaDescanso");
        }

        @Test
        @DisplayName("apenas ramp/dias consecutivos → MEDIA com contagem na evidência e sourceRules correspondentes")
        void rampMedia() {
            var sinal = evaluator.avaliarSobrecarga(false, false, true, true, 6).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.evidencias()).anySatisfy(e -> assertThat(e.value()).isEqualTo("6"));
            assertThat(sinal.rationale()).contains("rampa");
            assertThat(sinal.sourceRules())
                    .contains("PlanoMetaDados.alertaRampAlto")
                    .contains("PlanoMetaDados.alertaDiasConsecutivos");
        }
    }

    @Nested
    @DisplayName("avaliarPuloComDor")
    class AvaliarPuloComDor {

        @Test
        @DisplayName("1.13 — pulo declarado com DOR → ALTA, motivo PULO_DOR, data como evidência")
        void comDor() {
            var dia = java.time.LocalDate.of(2026, 6, 16);

            var sinal = evaluator.avaliarPuloComDor(List.of(
                    new DeclaredSkipSignal(dia, br.com.menthoros.backend.enums.MotivoPulo.DOR),
                    new DeclaredSkipSignal(dia.minusDays(1), br.com.menthoros.backend.enums.MotivoPulo.CANSADO))).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.PULO_DOR);
            assertThat(sinal.evidencias()).containsExactly(new Evidencia("Pulo declarado por dor", "2026-06-16"));
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = br.com.menthoros.backend.enums.MotivoPulo.class, names = {"SEM_TEMPO", "CANSADO", "OUTRO"})
        @DisplayName("1.13 — pulo sem DOR → sem sinal próprio")
        void semDor(br.com.menthoros.backend.enums.MotivoPulo motivo) {
            assertThat(evaluator.avaliarPuloComDor(List.of(new DeclaredSkipSignal(java.time.LocalDate.of(2026, 6, 16), motivo))))
                    .isEmpty();
            assertThat(evaluator.avaliarPuloComDor(List.of(new DeclaredSkipSignal(java.time.LocalDate.of(2026, 6, 16), null))))
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("avaliarAderencia")
    class AvaliarAderencia {

        @Test
        @DisplayName("zero perdidos → sem sinal")
        void zero() {
            assertThat(evaluator.avaliarAderencia(0, 0)).isEmpty();
        }

        @Test
        @DisplayName("2 perdidos → MEDIA com rationale e sourceRules de aderência")
        void dois() {
            var sinal = evaluator.avaliarAderencia(2, 0).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.rationale()).contains("2 treino").contains("14 dias");
            assertThat(sinal.sourceRules())
                    .contains("CoachAttentionSignalEvaluator.avaliarAderencia")
                    .contains("TreinoExecucaoStatus.PERDIDO");
        }

        @Test
        @DisplayName("3 perdidos (corte) → ALTA com contagem no rationale")
        void tres() {
            var sinal = evaluator.avaliarAderencia(3, 0).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("3 treino");
        }

        @Test
        @DisplayName("1.14 — só PARCIAL na janela → sem sinal (D8)")
        void soParcial() {
            assertThat(evaluator.avaliarAderencia(0, 1)).isEmpty();
            assertThat(evaluator.avaliarAderencia(0, 5)).isEmpty();
        }

        @Test
        @DisplayName("1.6 — 1 PERDIDO + 1 PARCIAL → MEDIA com as duas evidências = 1")
        void umPerdidoUmParcial() {
            var sinal = evaluator.avaliarAderencia(1, 1).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.evidencias()).containsExactly(
                    new Evidencia("Treinos perdidos (14d)", "1"),
                    new Evidencia("Treinos parciais (14d)", "1"));
        }

        @Test
        @DisplayName("1.14 — 1 PERDIDO + 2 PARCIAL → MEDIA, razão com os dois separados e sourceRules sem PARCIAL")
        void parcialNaoSomaNaSeveridade() {
            var sinal = evaluator.avaliarAderencia(1, 2).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.rationale())
                    .contains("1 treino(s) perdido(s) nos últimos 14 dias")
                    .contains("2 parcial(is), fora da contagem");
            assertThat(sinal.sourceRules()).noneMatch(r -> r.contains("PARCIAL"));
        }

        @Test
        @DisplayName("1.14 — 3 PERDIDO + PARCIAL → ALTA")
        void tresPerdidosComParcial() {
            assertThat(evaluator.avaliarAderencia(3, 1).orElseThrow().severidade()).isEqualTo(Severidade.ALTA);
        }

        @Test
        @DisplayName("1.7 — 1 pulo declarado (DOR) + 1 falta → MEDIA como 2 não cumpridos, razões separadas e motivo visível")
        void puloDeclaradoNoLimiarComRazaoPropria() {
            var declarados = List.of(new DeclaredSkipSignal(java.time.LocalDate.of(2026, 6, 16), br.com.menthoros.backend.enums.MotivoPulo.DOR));

            var sinal = evaluator.avaliarAderencia(1, declarados, 0).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(evaluator.avaliarAderencia(2, 0).orElseThrow().severidade());
            assertThat(sinal.rationale())
                    .contains("1 treino(s) perdido(s)")
                    .contains("1 pulo(s) declarado(s) pelo atleta (dor)");
            assertThat(sinal.evidencias()).contains(
                    new Evidencia("Treinos perdidos (14d)", "1"),
                    new Evidencia("Pulos declarados (14d)", "1 (dor)"));
            assertThat(sinal.evidencias()).noneMatch(e -> e.value().equals("2026-06-16"));
        }

        @Test
        @DisplayName("1.7 — 3 declarados sem falta → ALTA; sem motivo aparece como \"sem motivo\"")
        void soDeclaradosContamNoLimiar() {
            var d = new DeclaredSkipSignal(java.time.LocalDate.of(2026, 6, 16), null);

            var sinal = evaluator.avaliarAderencia(0, List.of(d, d, d), 0).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).doesNotContain("perdido(s)").contains("sem motivo");
        }

        @Test
        @DisplayName("sem PARCIAL, a razão não menciona parciais")
        void semParcialNaRazao() {
            assertThat(evaluator.avaliarAderencia(2, 0).orElseThrow().rationale()).doesNotContain("parcial");
        }
    }

    @Nested
    @DisplayName("avaliarInatividade")
    class AvaliarInatividade {

        @Test
        @DisplayName("nulo → sem sinal")
        void nulo() {
            assertThat(evaluator.avaliarInatividade(null)).isEmpty();
        }

        @Test
        @DisplayName("6 dias → sem sinal")
        void seis() {
            assertThat(evaluator.avaliarInatividade(6L)).isEmpty();
        }

        @Test
        @DisplayName("7 dias (corte) → MEDIA com rationale e sourceRules de inatividade")
        void sete() {
            var sinal = evaluator.avaliarInatividade(7L).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.rationale()).contains("7 dias");
            assertThat(sinal.sourceRules()).contains("CoachAttentionSignalEvaluator.avaliarInatividade");
        }

        @Test
        @DisplayName("13 dias → MEDIA")
        void treze() {
            assertThat(evaluator.avaliarInatividade(13L).orElseThrow().severidade()).isEqualTo(Severidade.MEDIA);
        }

        @Test
        @DisplayName("14 dias (corte) → ALTA com contagem no rationale")
        void catorze() {
            var sinal = evaluator.avaliarInatividade(14L).orElseThrow();
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("14 dias");
        }
    }

    @Nested
    @DisplayName("avaliarZonasVencidas")
    class AvaliarZonasVencidas {

        @Test
        @DisplayName("em dia → sem sinal")
        void emDia() {
            assertThat(evaluator.avaliarZonasVencidas(false)).isEmpty();
        }

        @Test
        @DisplayName("vencidas → MEDIA com rationale e sourceRules de zonas")
        void vencidas() {
            var sinal = evaluator.avaliarZonasVencidas(true).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.ZONAS_VENCIDAS);
            assertThat(sinal.severidade()).isEqualTo(Severidade.MEDIA);
            assertThat(sinal.rationale()).contains("3 meses").contains("zonas");
            assertThat(sinal.sourceRules())
                    .contains("CoachAttentionSignalEvaluator.avaliarZonasVencidas")
                    .contains("Atleta.precisaAtualizarTestes");
        }
    }

    @Nested
    @DisplayName("avaliarSemPlano")
    class AvaliarSemPlano {

        @Test
        @DisplayName("com plano → sem sinal")
        void comPlano() {
            assertThat(evaluator.avaliarSemPlano(true)).isEmpty();
        }

        @Test
        @DisplayName("sem plano → SEM_PLANO (ALTA) com rationale e sourceRules")
        void semPlano() {
            var sinal = evaluator.avaliarSemPlano(false).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.SEM_PLANO);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.rationale()).contains("sem plano ativo");
            assertThat(sinal.sourceRules()).contains("CoachAttentionSignalEvaluator.avaliarSemPlano");
        }
    }

    @Nested
    @DisplayName("avaliarProvaPendente")
    class AvaliarProvaPendente {

        @Test
        @DisplayName("lista vazia ou nula → sem sinal")
        void semPendentes() {
            assertThat(evaluator.avaliarProvaPendente(List.of())).isEmpty();
            assertThat(evaluator.avaliarProvaPendente(null)).isEmpty();
        }

        @Test
        @DisplayName("prova nova dentro do prazo → ALTA com evidências de prova, data, distância, preparação e motivo")
        void novaDentroDoPrazo() {
            var sinal = evaluator.avaliarProvaPendente(List.of(
                    pendente("Maratona SP", 20, 16, false, MotivoRevisaoProva.NOVA, null))).orElseThrow();

            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.PROVA_ATLETA);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.evidencias()).extracting(e -> e.label())
                    .containsExactly("Prova", "Data", "Distância", "Preparação", "Motivo");
            assertThat(sinal.evidencias().get(0).value()).isEqualTo("Maratona SP");
            assertThat(sinal.evidencias().get(3).value()).isEqualTo("20 de 16 semanas");
            assertThat(sinal.evidencias().get(4).value()).isEqualTo("prova nova");
            assertThat(sinal.sourceRules()).contains("CoachAttentionSignalEvaluator.avaliarProvaPendente");
        }

        @Test
        @DisplayName("preparação curta → CRITICA com '8 de 16 semanas'")
        void preparacaoCurta() {
            var sinal = evaluator.avaliarProvaPendente(List.of(
                    pendente("Maratona SP", 8, 16, true, MotivoRevisaoProva.NOVA, null))).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias().get(3).value()).isEqualTo("8 de 16 semanas");
            assertThat(sinal.rationale()).contains("preparação curta");
        }

        @Test
        @DisplayName("troca de alvo → CRITICA com o nome da alvo anterior no motivo")
        void trocaDeAlvo() {
            var sinal = evaluator.avaliarProvaPendente(List.of(
                    pendente("Maratona SP", 20, 16, false, MotivoRevisaoProva.ALVO_TROCADA, "Meia do Rio"))).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias().get(4).value()).isEqualTo("alvo trocada: antes Meia do Rio");
        }

        @Test
        @DisplayName("duas provas pendentes → evidências das duas")
        void duasProvas() {
            var sinal = evaluator.avaliarProvaPendente(List.of(
                    pendente("A", 20, 16, false, MotivoRevisaoProva.NOVA, null),
                    pendente("B", 10, 12, false, MotivoRevisaoProva.CANCELADA, null))).orElseThrow();

            assertThat(sinal.evidencias()).hasSize(10);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
        }

        private ProvaPendenteSinal pendente(String nome, int faltando, int minimo, boolean curta,
                                            MotivoRevisaoProva motivo, String alvoAnterior) {
            return new ProvaPendenteSinal(nome, java.time.LocalDate.of(2026, 12, 6), "42 KM",
                    faltando, minimo, curta, motivo, alvoAnterior);
        }
    }

    @Nested
    @DisplayName("evaluateRecurringPain")
    class EvaluateRecurringPain {

        private static final LocalDate HOJE = LocalDate.of(2026, 11, 11);

        @Test
        @DisplayName("um único dia com dor → sem sinal")
        void umDia() {
            assertThat(avaliar(dor(10, 5, null))).isEmpty();
        }

        @Test
        @DisplayName("duas sessões com dor no mesmo dia → sem sinal")
        void mesmoDia() {
            assertThat(avaliar(dor(10, 5, null), dor(10, 6, null))).isEmpty();
        }

        @Test
        @DisplayName("dias com dor fora da janela de 7 dias → sem sinal")
        void foraDaJanela() {
            assertThat(avaliar(dor(3, 5, null), dor(2, 6, null))).isEmpty();
        }

        @Test
        @DisplayName("sexto dia anterior ainda está na janela")
        void bordaDaJanela() {
            assertThat(avaliar(dor(5, 5, null), dor(10, 6, null))).isPresent();
        }

        @Test
        @DisplayName("dia sem dor entre os dias com dor → ALTA")
        void diaSemDorNoMeio() {
            var sinal = avaliar(dor(6, 5, null), semDor(8, 4), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.DOR_RECORRENTE);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
        }

        @Test
        @DisplayName("dia sem dor depois do último dia com dor → ALTA")
        void diaSemDorDepois() {
            var sinal = avaliar(dor(9, 4, null), dor(10, 6, null), semDor(11, 3)).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
        }

        @Test
        @DisplayName("dois últimos dias com dor → CRITICA, com evidências do mais recente para o mais antigo")
        void doisUltimosDias() {
            var sinal = avaliar(dor(9, 4, "Senti um pouco a lombar"), dor(10, 6, "Dores na lombar")).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias()).containsExactly(
                    new Evidencia("Dor 10/11", "Contínuo · RPE 6 — \"Dores na lombar\""),
                    new Evidencia("Dor 09/11", "Contínuo · RPE 4 — \"Senti um pouco a lombar\""),
                    new Evidencia("RPE", "4 → 6"));
            assertThat(sinal.rationale()).contains("2 dias");
        }

        @Test
        @DisplayName("sessões com e sem dor no mesmo dia → dia com dor, evidência com o RPE da sessão com dor")
        void sessoesMistasNoMesmoDia() {
            var sinal = avaliar(dor(9, 4, null), dor(10, 5, null), semDor(10, 7)).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias().get(0)).isEqualTo(new Evidencia("Dor 10/11", "Contínuo · RPE 5"));
        }

        @Test
        @DisplayName("no mesmo dia, a evidência usa a sessão com dor de maior RPE")
        void maiorRpeDoDia() {
            var sinal = avaliar(dor(9, 4, null), dor(10, 5, "leve"), dor(10, 8, "forte")).orElseThrow();

            assertThat(sinal.evidencias().get(0).value()).isEqualTo("Contínuo · RPE 8 — \"forte\"");
        }

        @Test
        @DisplayName("no máximo 3 dias com dor nas evidências")
        void maximoTresDias() {
            var sinal = avaliar(dor(6, 3, null), dor(7, 3, null), dor(8, 3, null), dor(9, 3, null)).orElseThrow();

            assertThat(sinal.evidencias()).extracting(Evidencia::label)
                    .containsExactly("Dor 09/11", "Dor 08/11", "Dor 07/11");
        }

        @Test
        @DisplayName("RPE igual ou menor → sem a evidência de subida")
        void rpeNaoSubiu() {
            var sinal = avaliar(dor(9, 6, null), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias()).extracting(Evidencia::label).doesNotContain("RPE");
        }

        @Test
        @DisplayName("rpe nulo → evidência sem RPE e sem a evidência de subida")
        void rpeNulo() {
            var sinal = avaliar(dor(9, null, null), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias()).containsExactly(
                    new Evidencia("Dor 10/11", "Contínuo · RPE 6"),
                    new Evidencia("Dor 09/11", "Contínuo"));
        }

        @Test
        @DisplayName("tipo nulo → 'Treino'")
        void tipoNulo() {
            var sinal = avaliar(
                    new RecentWorkout(HOJE.withDayOfMonth(9), null, 4, true, null), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias().get(1).value()).isEqualTo("Treino · RPE 4");
        }

        @Test
        @DisplayName("comentário em branco é tratado como ausente")
        void comentarioEmBranco() {
            var sinal = avaliar(dor(9, 4, "   "), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias().get(1).value()).isEqualTo("Contínuo · RPE 4");
        }

        @Test
        @DisplayName("comentário de 1000 caracteres → 140 caracteres e '…'")
        void comentarioLongo() {
            var sinal = avaliar(dor(9, 4, "a".repeat(1000)), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias().get(1).value())
                    .isEqualTo("Contínuo · RPE 4 — \"" + "a".repeat(140) + "…\"");
        }

        @Test
        @DisplayName("comentário de exatamente 140 caracteres não é truncado")
        void comentarioNoLimite() {
            var sinal = avaliar(dor(9, 4, "b".repeat(140)), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias().get(1).value()).isEqualTo("Contínuo · RPE 4 — \"" + "b".repeat(140) + "\"");
        }

        @Test
        @DisplayName("comentário longo com emoji no corte não parte o par substituto")
        void comentarioComEmojiNoCorte() {
            String comentario = "a".repeat(139) + "\uD83D\uDE23" + "b".repeat(10);

            var sinal = avaliar(dor(9, 4, comentario), dor(10, 6, null)).orElseThrow();

            assertThat(sinal.evidencias().get(1).value())
                    .isEqualTo("Contínuo · RPE 4 — \"" + "a".repeat(139) + "\uD83D\uDE23…\"");
        }

        @Test
        @DisplayName("sem dor recorrente, a prova-alvo não é consultada")
        void provaNaoConsultadaSemSinal() {
            var sinal = evaluator.evaluateRecurringPain(List.of(dor(10, 5, null)), HOJE,
                    () -> { throw new AssertionError("prova-alvo consultada sem sinal"); });

            assertThat(sinal).isEmpty();
        }

        @Test
        @DisplayName("prova-alvo em até 14 dias vira evidência sem mudar a severidade")
        void provaProxima() {
            var sinal = evaluator.evaluateRecurringPain(
                    List.of(dor(6, 5, null), semDor(8, 4), dor(10, 6, null)), HOJE, () -> Optional.of(11)).orElseThrow();

            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.evidencias()).contains(new Evidencia("Prova-alvo", "em 11 dias"));
        }

        @Test
        @DisplayName("prova-alvo a 15 dias ou mais não vira evidência")
        void provaDistante() {
            var sinal = evaluator.evaluateRecurringPain(
                    List.of(dor(9, 5, null), dor(10, 6, null)), HOJE, () -> Optional.of(15)).orElseThrow();

            assertThat(sinal.evidencias()).extracting(Evidencia::label).doesNotContain("Prova-alvo");
        }

        private Optional<SinalAtencao> avaliar(RecentWorkout... workouts) {
            return evaluator.evaluateRecurringPain(List.of(workouts), HOJE, Optional::empty);
        }

        private RecentWorkout dor(int dia, Integer rpe, String comentario) {
            return new RecentWorkout(HOJE.withDayOfMonth(dia), TipoTreino.CONTINUO, rpe, true, comentario);
        }

        private RecentWorkout semDor(int dia, Integer rpe) {
            return new RecentWorkout(HOJE.withDayOfMonth(dia), TipoTreino.CONTINUO, rpe, false, null);
        }
    }

    @Nested
    @DisplayName("evaluateReportedInjury")
    class EvaluateReportedInjury {

        @Test
        @DisplayName("REPORTED do atleta sem ciência → CRITICA com a descrição na evidência (CA2)")
        void reporteEmAberto() {
            var sinal = evaluator.evaluateReportedInjury(List.of(reporte("dor no joelho")), true, null).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.LESAO_REPORTADA);
            assertThat(sinal.severidade()).isEqualTo(Severidade.CRITICA);
            assertThat(sinal.evidencias()).contains(new Evidencia("Descrição", "dor no joelho"));
        }

        @Test
        @DisplayName("sem descrição → só a data na evidência")
        void semDescricao() {
            var sinal = evaluator.evaluateReportedInjury(List.of(reporte(null)), true, null).orElseThrow();
            assertThat(sinal.evidencias()).extracting(Evidencia::label).containsExactly("Reportada em");
        }

        @ParameterizedTest
        @EnumSource(value = InjuryEventKind.class, names = {"ACKNOWLEDGED", "CLEARED", "CLEARANCE_DECLINED"})
        @DisplayName("ciência, liberação ou recusa do treinador depois do reporte → sem sinal (CA3, CA8)")
        void fechadoPeloCoach(InjuryEventKind kind) {
            var eventos = List.of(reporte("x"), evento(kind, InjuryAuthorRole.COACH, null, null, 2));
            assertThat(evaluator.evaluateReportedInjury(eventos, true, null)).isEmpty();
        }

        @Test
        @DisplayName("novo reporte depois da ciência volta a gerar sinal")
        void novoReporteDepoisDaCiencia() {
            var eventos = List.of(reporte("a"), evento(InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.COACH, null, null, 2),
                    evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "b", 3));
            assertThat(evaluator.evaluateReportedInjury(eventos, true, null).orElseThrow().evidencias())
                    .contains(new Evidencia("Descrição", "b"));
        }

        @Test
        @DisplayName("reporte sem texto cai na descrição anterior do cadastro (CA43)")
        void semTextoUsaDescricaoAnterior() {
            var sinal = evaluator.evaluateReportedInjury(List.of(reporte(null)), true, "dor no joelho").orElseThrow();
            assertThat(sinal.evidencias()).contains(new Evidencia("Descrição anterior", "dor no joelho"))
                    .extracting(Evidencia::label).doesNotContain("Descrição");
        }

        @Test
        @DisplayName("reporte com texto não troca pela descrição anterior (CA43)")
        void comTextoIgnoraDescricaoAnterior() {
            var sinal = evaluator.evaluateReportedInjury(List.of(reporte("torção no tornozelo")), true, "dor no joelho")
                    .orElseThrow();
            assertThat(sinal.evidencias()).contains(new Evidencia("Descrição", "torção no tornozelo"));
            assertThat(sinal.evidencias()).extracting(Evidencia::label).doesNotContain("Descrição anterior");
        }

        @Test
        @DisplayName("sem texto e sem descrição anterior em branco → só a data (CA43)")
        void semNenhuma() {
            var sinal = evaluator.evaluateReportedInjury(List.of(reporte(null)), true, "   ").orElseThrow();
            assertThat(sinal.evidencias()).extracting(Evidencia::label).containsExactly("Reportada em");
        }

        @Test
        @DisplayName("temLesao = false → sem sinal")
        void semLesao() {
            assertThat(evaluator.evaluateReportedInjury(List.of(reporte("x")), false, null)).isEmpty();
        }

        @Test
        @DisplayName("episódio sem eventos (lesão do onboarding) ou nulo → sem sinal")
        void semEventos() {
            assertThat(evaluator.evaluateReportedInjury(List.of(), true, null)).isEmpty();
            assertThat(evaluator.evaluateReportedInjury(null, true, null)).isEmpty();
        }
    }

    @Nested
    @DisplayName("evaluateClearanceRequest")
    class EvaluateClearanceRequest {

        @Test
        @DisplayName("pedido PENDING → ALTA, mesmo com 120 dias (CA17)")
        void pedidoPendente() {
            var antigo = new InjuryEventSignal(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING,
                    OffsetDateTime.now(ZoneOffset.UTC).minusDays(120));
            var sinal = evaluator.evaluateClearanceRequest(List.of(antigo), null, List::of).orElseThrow();
            assertThat(sinal.motivo()).isEqualTo(MotivoAtencao.LIBERACAO_SOLICITADA);
            assertThat(sinal.severidade()).isEqualTo(Severidade.ALTA);
            assertThat(sinal.evidencias()).contains(new Evidencia("Sinal", "sem dor"));
        }

        @Test
        @DisplayName("a descrição vigente da lesão entra na evidência; em branco, não")
        void descricaoDaLesao() {
            var pedido = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, 1, ClearanceRequestStatus.PENDING);
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), " dor no joelho ", List::of).orElseThrow().evidencias())
                    .contains(new Evidencia("Lesão registrada", "dor no joelho"));
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), "  ", List::of).orElseThrow().evidencias())
                    .noneMatch(e -> e.label().equals("Lesão registrada"));
        }

        @Test
        @DisplayName("'Lesão desde' é a data do primeiro reporte do episódio; sem reporte, não aparece")
        void lesaoDesde() {
            var primeiro = new InjuryEventSignal(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "x", null,
                    OffsetDateTime.of(2026, 11, 20, 12, 0, 0, 0, ZoneOffset.UTC));
            var segundo = new InjuryEventSignal(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "y", null,
                    OffsetDateTime.of(2026, 11, 25, 12, 0, 0, 0, ZoneOffset.UTC));
            var pedido = new InjuryEventSignal(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING,
                    OffsetDateTime.of(2026, 11, 28, 12, 0, 0, 0, ZoneOffset.UTC));
            assertThat(evaluator.evaluateClearanceRequest(List.of(primeiro, segundo, pedido), null, List::of).orElseThrow()
                    .evidencias()).contains(new Evidencia("Lesão desde", "20/11"));
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), null, List::of).orElseThrow().evidencias())
                    .noneMatch(e -> e.label().equals("Lesão desde"));
        }

        @Test
        @DisplayName("as datas saem no dia de Brasília: 22h do dia 20 chega do banco como 01h UTC do dia 21")
        void datasNoFusoDeBrasilia() {
            var noite = OffsetDateTime.of(2026, 11, 21, 1, 0, 0, 0, ZoneOffset.UTC);
            var reporte = new InjuryEventSignal(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "x", null, noite);
            var pedido = new InjuryEventSignal(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING, noite);
            assertThat(evaluator.evaluateReportedInjury(List.of(reporte), true, null).orElseThrow().evidencias())
                    .contains(new Evidencia("Reportada em", "20/11"));
            assertThat(evaluator.evaluateClearanceRequest(List.of(reporte, pedido), null, List::of).orElseThrow().evidencias())
                    .contains(new Evidencia("Pedido em", "20/11"), new Evidencia("Lesão desde", "20/11"));
        }

        @Test
        @DisplayName("LIBERADO_MEDICO aparece como 'liberado pelo médico'")
        void liberadoMedico() {
            var pedido = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.LIBERADO_MEDICO, null, 1, ClearanceRequestStatus.PENDING);
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), null, List::of).orElseThrow().evidencias())
                    .contains(new Evidencia("Sinal", "liberado pelo médico"));
        }

        @ParameterizedTest
        @EnumSource(value = ClearanceRequestStatus.class, names = {"CONFIRMED", "DECLINED", "CANCELLED"})
        @DisplayName("pedido já resolvido → sem sinal")
        void pedidoResolvido(ClearanceRequestStatus status) {
            var pedido = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, 1, status);
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), null, List::of)).isEmpty();
        }

        @Test
        @DisplayName("vale o último pedido: recusado e depois um novo PENDING → sinal")
        void ultimoPedidoPendente() {
            var recusado = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, 1, ClearanceRequestStatus.DECLINED);
            var novo = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, 3, ClearanceRequestStatus.PENDING);
            assertThat(evaluator.evaluateClearanceRequest(List.of(recusado, novo), null, List::of)).isPresent();
        }

        @Test
        @DisplayName("a evidência de dor entra no item e só é calculada com pedido pendente")
        void evidenciaDorLazy() {
            var chamadas = new java.util.concurrent.atomic.AtomicInteger();
            java.util.function.Supplier<List<Evidencia>> dor = () -> {
                chamadas.incrementAndGet();
                return List.of(new Evidencia("Dias seguidos sem dor", "9"));
            };
            assertThat(evaluator.evaluateClearanceRequest(List.of(reporte("x")), null, dor)).isEmpty();
            assertThat(chamadas).hasValue(0);

            var pedido = evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, 1, ClearanceRequestStatus.PENDING);
            assertThat(evaluator.evaluateClearanceRequest(List.of(pedido), null, dor).orElseThrow().evidencias())
                    .contains(new Evidencia("Dias seguidos sem dor", "9"));
            assertThat(chamadas).hasValue(1);
        }

        @Test
        @DisplayName("sem pedido ou lista nula → sem sinal")
        void semPedido() {
            assertThat(evaluator.evaluateClearanceRequest(List.of(reporte("x")), null, List::of)).isEmpty();
            assertThat(evaluator.evaluateClearanceRequest(null, null, List::of)).isEmpty();
        }
    }

    private static InjuryEventSignal reporte(String texto) {
        return evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, texto, 1);
    }

    private static InjuryEventSignal evento(InjuryEventKind kind, InjuryAuthorRole autor, ClearanceSignal sinal,
                                            String texto, int dia) {
        return evento(kind, autor, sinal, texto, dia, null);
    }

    private static InjuryEventSignal evento(InjuryEventKind kind, InjuryAuthorRole autor, ClearanceSignal sinal,
                                            String texto, int dia, ClearanceRequestStatus status) {
        return new InjuryEventSignal(kind, autor, sinal, texto, status,
                OffsetDateTime.of(2026, 11, dia, 10, 0, 0, 0, ZoneOffset.UTC));
    }
}
