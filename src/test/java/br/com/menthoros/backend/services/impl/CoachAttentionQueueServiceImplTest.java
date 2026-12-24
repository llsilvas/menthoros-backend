package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.enums.ExplanationConfidence;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;
import br.com.menthoros.backend.enums.MotivoRevisaoProva;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.MetricasDiarias;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.Sensacao;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.MetricasDiariasRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.helper.CoachAttentionSignalEvaluator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("CoachAttentionQueueServiceImpl")
class CoachAttentionQueueServiceImplTest {

    @Mock private AtletaRepository atletaRepository;
    @Mock private MetricasDiariasRepository metricasDiariasRepository;
    @Mock private PlanoMetadadosRepository planoMetadadosRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private br.com.menthoros.backend.repository.ProvaRepository provaRepository;
    @Mock private br.com.menthoros.backend.repository.InjuryEventRepository injuryEventRepository;
    @Mock private br.com.menthoros.backend.repository.CheckinProntidaoRepository checkinProntidaoRepository;

    private CoachAttentionQueueServiceImpl service;
    private UUID tenantId;

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-18T12:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        service = new CoachAttentionQueueServiceImpl(
                atletaRepository, metricasDiariasRepository, planoMetadadosRepository,
                treinoPlanejadoRepository, treinoRealizadoRepository, provaRepository, injuryEventRepository, checkinProntidaoRepository,
                new CoachAttentionSignalEvaluator(), CLOCK);
        tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("getAttentionQueue")
    class GetAttentionQueue {

        @Test
        @DisplayName("atleta com TSB crítico → item FADIGA CRITICA")
        void fadigaCritica() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            comTsb(atleta, -40.0);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.FADIGA);
                assertThat(item.severity()).isEqualTo(Severidade.CRITICA);
                assertThat(item.priorityScore()).isEqualTo(350);
                assertThat(item.suggestedAction()).isNotBlank();
                assertThat(item.generatedAt()).isEqualTo(CLOCK.instant());
                assertThat(item.evidence()).isNotEmpty();
                assertThat(item.explanation()).isNotNull();
                assertThat(item.explanation().confidence()).isEqualTo(ExplanationConfidence.HIGH);
                assertThat(item.explanation().rationale()).contains("TSB em -40.0").contains("overtraining");
                assertThat(item.explanation().sourceRules())
                        .contains("CoachAttentionSignalEvaluator.avaliarFadiga")
                        .contains("FaixaTsb.FADIGA_EXCESSIVA");
            });
        }

        @Test
        @DisplayName("motivos diferentes no mesmo atleta → 1 item; vence maior peso na mesma severidade, evidências consolidadas")
        void consolidaMotivos() {
            Atleta atleta = atletaAtivo("Bia", true);
            roster(atleta);
            comTsb(atleta, -32.0);              // fadiga ALTA
            comPlano(atleta, true, false, false, false);  // sobrecarga ALTA
            semPerdidos(atleta);
            semAtividade(atleta);

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).singleElement().satisfies(item -> {
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.FADIGA); // peso 50 > sobrecarga 40
                assertThat(item.evidence()).hasSizeGreaterThanOrEqualTo(2); // TSB + sobrecarga
            });
        }

        @Test
        @DisplayName("atleta cujo único sinal é MEDIA (zonas vencidas) → não aparece (corte ALTA/CRITICA)")
        void corteSeveridade() {
            Atleta atleta = atletaAtivo("Caio", false); // precisaTestes=true → zonas vencidas (MEDIA)
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
        }

        @Test
        @DisplayName("atleta sem plano ativo → item SEM_PLANO (ALTA)")
        void semPlano() {
            Atleta atleta = atletaAtivo("Dora", true);
            roster(atleta);
            semTsb(atleta);
            when(planoMetadadosRepository.findByAtletaId(atleta.getId())).thenReturn(Optional.empty());
            semPerdidos(atleta);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.SEM_PLANO);
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
            });
        }

        @Test
        @DisplayName("ordena CRITICA antes de ALTA")
        void ordena() {
            Atleta critico = atletaAtivo("Aaa", true);
            Atleta alto = atletaAtivo("Zzz", true);
            roster(critico, alto);
            comTsb(critico, -40.0);              // CRITICA
            comPlanoSemAlertas(critico);
            semPerdidos(critico);
            semAtividade(critico);
            semTsb(alto);
            when(planoMetadadosRepository.findByAtletaId(alto.getId())).thenReturn(Optional.empty()); // SEM_PLANO ALTA
            semPerdidos(alto);
            semAtividade(alto);

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).extracting(CoachAttentionItemOutputDto::severity)
                    .containsExactly(Severidade.CRITICA, Severidade.ALTA);
        }

        @Test
        @DisplayName("consulta o roster restrito ao tenant do contexto (isolamento)")
        void isolamentoTenant() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            comTsb(atleta, -40.0);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);

            service.getAttentionQueue();

            verify(atletaRepository).findAtivosByTenantIdOrderByNome(tenantId);
        }

        @Test
        @DisplayName("1.6 — 2 PERDIDO + 1 PARCIAL → sem item ADERENCIA (o PARCIAL não soma; MEDIA não chega à fila)")
        void doisPerdidosUmParcialSemItem() {
            Atleta atleta = atletaAtivo("Gil", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            comPlanejados(atleta, TreinoExecucaoStatus.PERDIDO, TreinoExecucaoStatus.PERDIDO, TreinoExecucaoStatus.PARCIAL);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
        }

        @Test
        @DisplayName("1.19 — só PARCIAL na janela → sem item ADERENCIA")
        void soParcialSemItem() {
            Atleta atleta = atletaAtivo("Ivo", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            comPlanejados(atleta, TreinoExecucaoStatus.PARCIAL);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
        }

        @Test
        @DisplayName("1.6 — 3 PERDIDO + 1 PARCIAL → item ALTA com perdidos = 3, parciais = 1 e sourceRules sem PARCIAL")
        void tresPerdidosUmParcialItemAlta() {
            Atleta atleta = atletaAtivo("Hel", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            comPlanejados(atleta, TreinoExecucaoStatus.PERDIDO, TreinoExecucaoStatus.PERDIDO,
                    TreinoExecucaoStatus.PERDIDO, TreinoExecucaoStatus.PARCIAL, TreinoExecucaoStatus.REALIZADO);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.ADERENCIA);
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
                assertThat(item.evidence()).contains(
                        new CoachAttentionItemOutputDto.Evidencia("Treinos perdidos (14d)", "3"),
                        new CoachAttentionItemOutputDto.Evidencia("Treinos parciais (14d)", "1"));
                assertThat(item.explanation().sourceRules()).noneMatch(r -> r.contains("PARCIAL"));
            });
        }

        @Test
        @DisplayName("1.13/1.10 — 1 pulo com DOR + 1 falta → item ALTA PULO_DOR, ADERENCIA em motivos, data do pulo uma vez")
        void puloComDorChegaAFila() {
            Atleta atleta = atletaAtivo("Ivo", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            LocalDate dia = LocalDate.now(CLOCK).minusDays(2);
            comPlanejados(atleta, declarado(dia, br.com.menthoros.backend.enums.MotivoPulo.DOR), perdido());
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.PULO_DOR);
                assertThat(item.motivos()).contains(MotivoAtencao.ADERENCIA);
                assertThat(item.evidence()).filteredOn(e -> e.value().equals(dia.toString())).hasSize(1);
                assertThat(item.evidence()).contains(new CoachAttentionItemOutputDto.Evidencia("Treinos perdidos (14d)", "1"));
            });
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = br.com.menthoros.backend.enums.MotivoPulo.class, names = {"CANSADO"})
        @org.junit.jupiter.params.provider.NullSource
        @DisplayName("1.13/1.10 — pulo sem DOR (ou sem motivo) + 1 falta → só aderência MEDIA, fora da fila")
        void puloSemDorFicaForaDaFila(br.com.menthoros.backend.enums.MotivoPulo motivo) {
            Atleta atleta = atletaAtivo("Juca", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            comPlanejados(atleta, declarado(LocalDate.now(CLOCK).minusDays(2), motivo), perdido());
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
        }

        @Test
        @DisplayName("1.10 — declarado sem motivo é lido como pulo pelo carimbo, não pelo motivo")
        void declaradoSemMotivoLidoPeloCarimbo() {
            Atleta atleta = atletaAtivo("Lia", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            LocalDate dia = LocalDate.now(CLOCK).minusDays(2);
            comPlanejados(atleta, declarado(dia, null), declarado(dia, null), perdido());
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.ADERENCIA);
                assertThat(item.evidence()).contains(
                        new CoachAttentionItemOutputDto.Evidencia("Treinos perdidos (14d)", "1"),
                        new CoachAttentionItemOutputDto.Evidencia("Pulos declarados (14d)", "2 (sem motivo, sem motivo)"));
            });
        }

        @Test
        @DisplayName("atleta INATIVO (paused) não entra na fila")
        void ignoraInativo() {
            Atleta inativo = Atleta.builder().id(UUID.randomUUID()).nome("Eva")
                    .ativo(AtletaStatus.INATIVO).build();
            roster(inativo);

            assertThat(service.getAttentionQueue()).isEmpty();
        }
    }

    @Nested
    @DisplayName("prova pendente de ciência")
    class ProvaPendente {

        @Test
        @DisplayName("atleta sem outros sinais com prova pendente → item PROVA_ATLETA ALTA com 'N de M semanas'")
        void provaPendenteEntraNaFila() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);
            comProvaPendente(atleta, "Maratona SP", 20, false);

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.PROVA_ATLETA);
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
                assertThat(item.evidence()).extracting(Evidencia::value).contains("Maratona SP", "20 de 16 semanas");
            });
        }

        @Test
        @DisplayName("maratona em 8 semanas → CRITICA com '8 de 16 semanas'")
        void preparacaoCurtaCritica() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);
            comProvaPendente(atleta, "Maratona SP", 8, false);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.severity()).isEqualTo(Severidade.CRITICA);
                assertThat(item.evidence()).extracting(Evidencia::value).contains("8 de 16 semanas");
            });
        }

        @Test
        @DisplayName("sem prova pendente → sem item; a consulta é uma só por tenant")
        void semPendenteSomeDaFila() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            semTsb(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
            verify(provaRepository).findPendentesRevisaoByAssessoria(eq(tenantId), any());
        }

        @Test
        @DisplayName("atleta com fadiga CRITICA e prova pendente → um item só, FADIGA principal e prova nas evidências")
        void consolidaComFadiga() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            comTsb(atleta, -40.0);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);
            comProvaPendente(atleta, "Maratona SP", 20, false);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.FADIGA);
                assertThat(item.evidence()).extracting(Evidencia::value).contains("Maratona SP");
            });
        }

        private void comProvaPendente(Atleta atleta, String nome, int semanas, boolean cancelada) {
            LocalDate hoje = LocalDate.now(CLOCK);
            Prova prova = Prova.builder()
                    .id(UUID.randomUUID())
                    .nomeProva(nome)
                    .dataProva(hoje.plusWeeks(semanas))
                    .distancia(DistanciaProva.KM_42)
                    .semanasPreparacao(16)
                    .inicioPreparacao(hoje.plusWeeks(semanas).minusWeeks(16))
                    .statusProva(cancelada ? ProvaStatus.CANCELADA : ProvaStatus.PLANEJADA)
                    .revisadaPeloCoach(false)
                    .motivoRevisao(MotivoRevisaoProva.NOVA)
                    .atleta(atleta)
                    .build();
            when(provaRepository.findPendentesRevisaoByAssessoria(eq(tenantId), any())).thenReturn(List.of(prova));
        }
    }

    @Nested
    @DisplayName("getAttentionQueue — dor recorrente")
    class DorRecorrente {

        private final LocalDate hoje = LocalDate.now(CLOCK);

        @Test
        @DisplayName("dor CRITICA e fadiga CRITICA → DOR_RECORRENTE principal e fadiga nas evidências")
        void dorVenceFadigaNaMesmaSeveridade() {
            ligarSinalDeDor();
            Atleta atleta = atletaPadrao();
            comTsb(atleta, -40.0);
            comRealizados(atleta, realizado(2, 4, Sensacao.DOR), realizado(1, 6, Sensacao.DOR));
            semProva(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.DOR_RECORRENTE);
                assertThat(item.severity()).isEqualTo(Severidade.CRITICA);
                assertThat(item.evidence()).extracting(Evidencia::label).contains("TSB", "RPE");
            });
        }

        @Test
        @DisplayName("dor ALTA e fadiga CRITICA → FADIGA principal e a dor nas evidências")
        void fadigaCriticaVenceDorAlta() {
            ligarSinalDeDor();
            Atleta atleta = atletaPadrao();
            comTsb(atleta, -40.0);
            comRealizados(atleta, realizado(3, 4, Sensacao.DOR), realizado(2, 6, Sensacao.DOR),
                    realizado(1, 3, Sensacao.CALOR));
            semProva(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.FADIGA);
                assertThat(item.evidence()).extracting(Evidencia::label).contains("Dor 16/06", "Dor 15/06");
            });
        }

        @Test
        @DisplayName("realizado sem sensações (sem feedback ou só RPE) não rebaixa para ALTA")
        void semSensacoesNaoRebaixa() {
            ligarSinalDeDor();
            Atleta atleta = atletaPadrao();
            semTsb(atleta);
            comRealizados(atleta, realizado(3, 4, Sensacao.DOR), realizado(2, 6, Sensacao.DOR),
                    realizado(1, 5), realizadoSemSensacoes(0));
            semProva(atleta);

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.DOR_RECORRENTE);
                assertThat(item.severity()).isEqualTo(Severidade.CRITICA);
            });
        }

        @Test
        @DisplayName("consulta com o tenant do contexto e a janela de 7 dias; prova-alvo próxima vira evidência")
        void consultaPorTenantEComProva() {
            ligarSinalDeDor();
            Atleta atleta = atletaPadrao();
            semTsb(atleta);
            comRealizados(atleta, realizado(2, 4, Sensacao.DOR), realizado(1, 6, Sensacao.DOR));
            Prova treino = Prova.builder().dataProva(hoje.plusDays(5)).provaAlvo(false).build();
            Prova alvo = Prova.builder().dataProva(hoje.plusDays(11)).provaAlvo(true).build();
            when(provaRepository.findUpcomingByAtletaIdAndTenantId(atleta.getId(), tenantId, hoje))
                    .thenReturn(List.of(treino, alvo));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item ->
                    assertThat(item.evidence()).contains(new Evidencia("Prova-alvo", "em 11 dias")));
            verify(treinoRealizadoRepository).findWithSensacoesForPainWindow(tenantId, atleta.getId(), hoje.minusDays(6), hoje);
        }

        @Test
        @DisplayName("flag desligado → não consulta realizados nem provas para a dor")
        void flagDesligado() {
            Atleta atleta = atletaPadrao();
            semTsb(atleta);

            assertThat(service.getAttentionQueue()).isEmpty();
            verify(treinoRealizadoRepository, never()).findWithSensacoesForPainWindow(any(), any(), any(), any());
            verify(provaRepository, never()).findUpcomingByAtletaIdAndTenantId(any(), any(), any());
        }

        private void ligarSinalDeDor() {
            ReflectionTestUtils.setField(service, "painSignalEnabled", true);
        }

        private Atleta atletaPadrao() {
            Atleta atleta = atletaAtivo("Ana", true);
            roster(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semAtividade(atleta);
            return atleta;
        }

        private void comRealizados(Atleta atleta, TreinoRealizado... realizados) {
            when(treinoRealizadoRepository.findWithSensacoesForPainWindow(eq(tenantId), eq(atleta.getId()), any(), any()))
                    .thenReturn(List.of(realizados));
        }

        private void semProva(Atleta atleta) {
            when(provaRepository.findUpcomingByAtletaIdAndTenantId(eq(atleta.getId()), eq(tenantId), any()))
                    .thenReturn(List.of());
        }

        private TreinoRealizado realizado(int diasAtras, Integer rpe, Sensacao... sensacoes) {
            TreinoRealizado tr = realizadoSemSensacoes(diasAtras);
            tr.setPercepcaoEsforco(rpe);
            tr.setSensacoes(new HashSet<>(List.of(sensacoes)));
            return tr;
        }

        private TreinoRealizado realizadoSemSensacoes(int diasAtras) {
            TreinoRealizado tr = new TreinoRealizado();
            tr.setDataTreino(hoje.minusDays(diasAtras));
            tr.setTipoTreino(TipoTreino.CONTINUO);
            tr.setSensacoes(new HashSet<>());
            return tr;
        }
    }

    @Nested
    @DisplayName("getAttentionQueue — lesão")
    class Lesao {

        @Test
        @DisplayName("reporte sem ciência → LESAO_REPORTADA CRITICA com a descrição (CA2)")
        void reporteSemCiencia() {
            Atleta atleta = atletaComLesao();
            eventos(atleta, evento(atleta, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "dor no joelho", null, 20));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.LESAO_REPORTADA);
                assertThat(item.severity()).isEqualTo(Severidade.CRITICA);
                assertThat(item.evidence()).contains(new Evidencia("Descrição", "dor no joelho"));
                assertThat(item.motivos()).containsExactly(MotivoAtencao.LESAO_REPORTADA);
            });
        }

        @Test
        @DisplayName("reporte sem texto mostra a descrição da lesão ativa como \"Descrição anterior\" (CA43)")
        void reporteSemTextoUsaDescricaoAnterior() {
            Atleta atleta = atletaComLesao();
            atleta.setDescricaoLesao("dor no joelho");
            eventos(atleta, evento(atleta, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, null, null, 1));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item ->
                    assertThat(item.evidence()).contains(new Evidencia("Descrição anterior", "dor no joelho")));
        }

        @Test
        @DisplayName("pedido PENDING passa pelo corte da fila como ALTA (CA17)")
        void pedidoPassaPeloCorte() {
            Atleta atleta = atletaComLesao();
            eventos(atleta, evento(atleta, InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING, 120));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.LIBERACAO_SOLICITADA);
                assertThat(item.severity()).isEqualTo(Severidade.ALTA);
                assertThat(item.evidence()).extracting(Evidencia::label)
                        .contains("Dias seguidos sem dor", "Treinos sem dor", "Última dor");
            });
        }

        @Test
        @DisplayName("reporte e pedido no mesmo atleta → LESAO_REPORTADA principal e evidências dos dois")
        void doisMotivosNoMesmoItem() {
            Atleta atleta = atletaComLesao();
            eventos(atleta,
                    evento(atleta, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "dor", null, 5),
                    evento(atleta, InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                            ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING, 2));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.LESAO_REPORTADA);
                assertThat(item.motivos()).containsExactly(MotivoAtencao.LESAO_REPORTADA, MotivoAtencao.LIBERACAO_SOLICITADA);
                assertThat(item.evidence()).extracting(Evidencia::label).contains("Descrição", "Sinal");
            });
        }

        @Test
        @DisplayName("INATIVIDADE principal não esconde o pedido: motivos traz LIBERACAO_SOLICITADA (CA32)")
        void inatividadeNaoEsconde() {
            Atleta atleta = atletaAtivo("Ana", true);
            atleta.setTemLesao(true);
            roster(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semTsb(atleta);
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atleta.getId()))
                    .thenReturn(Optional.of(treinoEm(20)));
            eventos(atleta, evento(atleta, InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING, 3));

            assertThat(service.getAttentionQueue()).singleElement().satisfies(item -> {
                assertThat(item.primaryReason()).isEqualTo(MotivoAtencao.INATIVIDADE);
                assertThat(item.motivos()).containsExactly(MotivoAtencao.INATIVIDADE, MotivoAtencao.LIBERACAO_SOLICITADA);
            });
        }

        @Test
        @DisplayName("atleta sem evento do episódio (lesão do cadastro) não entra por lesão")
        void semEventos() {
            Atleta atleta = atletaComLesao();
            when(injuryEventRepository.findEventosDoEpisodioAbertoByTenant(tenantId)).thenReturn(List.of());

            assertThat(service.getAttentionQueue()).isEmpty();
            verify(injuryEventRepository).findEventosDoEpisodioAbertoByTenant(tenantId);
        }

        @Test
        @DisplayName("25 itens INATIVIDADE e um pedido: o pedido fica na fila fora do teto (CA38)")
        void pedidoForaDoTeto() {
            Atleta comPedido = atletaComLesaoEmRoster(inativos(25), "Zeca");
            eventos(comPedido, evento(comPedido, InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                    ClearanceSignal.SEM_DOR, null, ClearanceRequestStatus.PENDING, 3));

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).hasSize(CoachAttentionQueueServiceImpl.MAX_ITENS + 1);
            assertThat(fila).filteredOn(i -> i.atletaId().equals(comPedido.getId())).singleElement()
                    .satisfies(i -> assertThat(i.motivos()).contains(MotivoAtencao.LIBERACAO_SOLICITADA));
        }

        @Test
        @DisplayName("25 itens INATIVIDADE e um reporte: o reporte fica na fila e o teto conta só os demais (CA38)")
        void reporteForaDoTeto() {
            Atleta comReporte = atletaComLesaoEmRoster(inativos(25), "Zeca");
            eventos(comReporte, evento(comReporte, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null,
                    "dor", null, 1));

            List<CoachAttentionItemOutputDto> fila = service.getAttentionQueue();

            assertThat(fila).hasSize(CoachAttentionQueueServiceImpl.MAX_ITENS + 1);
            assertThat(fila.get(0).primaryReason()).isEqualTo(MotivoAtencao.LESAO_REPORTADA);
        }

        @Test
        @DisplayName("o perfil do atleta segue com o limite próprio e não passa pelo teto da fila (CA38)")
        void perfilComLimiteProprio() {
            Atleta atleta = atletaAtivo("Ana", true);
            atleta.setTemLesao(true);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semTsb(atleta);
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atleta.getId()))
                    .thenReturn(Optional.of(treinoEm(0)));
            when(atletaRepository.findByIdAndTenantId(atleta.getId(), tenantId)).thenReturn(Optional.of(atleta));
            when(provaRepository.findPendentesRevisaoByAtleta(eq(atleta.getId()), eq(tenantId), any()))
                    .thenReturn(List.of());
            when(injuryEventRepository.findEventosDoEpisodioAberto(tenantId, atleta.getId())).thenReturn(List.of(
                    evento(atleta, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null, "dor", null, 1)));

            assertThat(service.getSinaisParaAtleta(atleta.getId(), 0)).isEmpty();
            assertThat(service.getSinaisParaAtleta(atleta.getId(), 1)).hasSize(1);
        }

        private List<Atleta> inativos(int n) {
            List<Atleta> lista = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Atleta a = atletaAtivo(String.format("Atleta %02d", i), true);
                comPlanoSemAlertas(a);
                semPerdidos(a);
                semTsb(a);
                when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(a.getId()))
                        .thenReturn(Optional.of(treinoEm(20)));
                lista.add(a);
            }
            return lista;
        }

        private Atleta atletaComLesaoEmRoster(List<Atleta> outros, String nome) {
            Atleta a = atletaAtivo(nome, true);
            a.setTemLesao(true);
            comPlanoSemAlertas(a);
            semPerdidos(a);
            semTsb(a);
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(a.getId()))
                    .thenReturn(Optional.of(treinoEm(0)));
            List<Atleta> todos = new ArrayList<>(outros);
            todos.add(a);
            roster(todos.toArray(new Atleta[0]));
            return a;
        }

        private Atleta atletaComLesao() {
            Atleta atleta = atletaAtivo("Ana", true);
            atleta.setTemLesao(true);
            roster(atleta);
            comPlanoSemAlertas(atleta);
            semPerdidos(atleta);
            semTsb(atleta);
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atleta.getId()))
                    .thenReturn(Optional.of(treinoEm(0)));
            return atleta;
        }

        private void eventos(Atleta atleta, InjuryEvent... eventos) {
            when(injuryEventRepository.findEventosDoEpisodioAbertoByTenant(tenantId)).thenReturn(List.of(eventos));
        }

        private InjuryEvent evento(Atleta atleta, InjuryEventKind kind, InjuryAuthorRole autor, ClearanceSignal sinal,
                                   String texto, ClearanceRequestStatus status, int diasAtras) {
            return InjuryEvent.builder().tenantId(tenantId).athleteId(atleta.getId()).kind(kind).authorRole(autor)
                    .authorUserId(UUID.randomUUID()).signal(sinal).text(texto).requestStatus(status)
                    .createdAt(OffsetDateTime.now(CLOCK).minusDays(diasAtras)).build();
        }
    }

    // ===== Helpers de montagem =====

    private static TreinoRealizado treinoEm(int diasAtras) {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setDataTreino(LocalDate.now(CLOCK).minusDays(diasAtras));
        return tr;
    }

    private void roster(Atleta... atletas) {
        when(atletaRepository.findAtivosByTenantIdOrderByNome(tenantId)).thenReturn(List.of(atletas));
    }

    private Atleta atletaAtivo(String nome, boolean testesEmDia) {
        Atleta.AtletaBuilder b = Atleta.builder().id(UUID.randomUUID()).nome(nome).ativo(AtletaStatus.ATIVO);
        if (testesEmDia) {
            b.dataUltimoTesteFc(LocalDate.now()).dataUltimoTestePace(LocalDate.now());
        }
        return b.build();
    }

    private void comTsb(Atleta atleta, double tsb) {
        MetricasDiarias m = org.mockito.Mockito.mock(MetricasDiarias.class);
        when(m.getTsb()).thenReturn(tsb);
        when(metricasDiariasRepository.findLatestByAtletaId(atleta.getId())).thenReturn(Optional.of(m));
    }

    private void semTsb(Atleta atleta) {
        when(metricasDiariasRepository.findLatestByAtletaId(atleta.getId())).thenReturn(Optional.empty());
    }

    private void comPlanoSemAlertas(Atleta atleta) {
        comPlano(atleta, false, false, false, false);
    }

    private void comPlano(Atleta atleta, boolean sobrecarga, boolean necessitaDescanso,
                          boolean rampAlto, boolean diasConsecutivos) {
        PlanoMetaDados plano = org.mockito.Mockito.mock(PlanoMetaDados.class);
        when(plano.getAlertaSobrecarga()).thenReturn(sobrecarga);
        when(plano.getAlertaNecessitaDescanso()).thenReturn(necessitaDescanso);
        when(plano.getAlertaRampAlto()).thenReturn(rampAlto);
        when(plano.getAlertaDiasConsecutivos()).thenReturn(diasConsecutivos);
        when(planoMetadadosRepository.findByAtletaId(atleta.getId())).thenReturn(Optional.of(plano));
    }

    private void semPerdidos(Atleta atleta) {
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atleta.getId()), any(), any()))
                .thenReturn(List.of());
    }

    private void comPlanejados(Atleta atleta, TreinoPlanejado... planejados) {
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atleta.getId()), any(), any()))
                .thenReturn(List.of(planejados));
    }

    private static TreinoPlanejado declarado(LocalDate dia, br.com.menthoros.backend.enums.MotivoPulo motivo) {
        TreinoPlanejado tp = perdido();
        tp.setDataTreino(dia);
        tp.setPuladoEm(dia.atTime(8, 0));
        tp.setMotivoPulo(motivo);
        return tp;
    }

    private static TreinoPlanejado perdido() {
        TreinoPlanejado tp = new TreinoPlanejado();
        tp.setDataTreino(LocalDate.now(CLOCK).minusDays(1));
        tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
        return tp;
    }

    private void comPlanejados(Atleta atleta, TreinoExecucaoStatus... status) {
        List<TreinoPlanejado> planejados = java.util.Arrays.stream(status).map(st -> {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(LocalDate.now(CLOCK).minusDays(1));
            tp.setStatusTreino(st);
            return tp;
        }).toList();
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atleta.getId()), any(), any()))
                .thenReturn(planejados);
    }

    private void semAtividade(Atleta atleta) {
        when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atleta.getId()))
                .thenReturn(Optional.<TreinoRealizado>empty());
    }
}
