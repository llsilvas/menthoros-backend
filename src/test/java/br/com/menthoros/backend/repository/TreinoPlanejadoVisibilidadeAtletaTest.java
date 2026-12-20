package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * fix-athlete-visibility-predicate (GAP-142): {@code findVisiveisParaAtletaNoPeriodo} só devolve
 * treino de plano visível ao atleta — a mesma regra de {@code PlanoSemanalRepository.VISIVEL_AO_ATLETA}.
 */
@Transactional
class TreinoPlanejadoVisibilidadeAtletaTest extends AbstractIntegrationTest {

    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;

    @PersistenceContext
    private EntityManager entityManager;

    @Nested
    @DisplayName("findVisiveisParaAtletaNoPeriodo")
    class VisiveisParaAtletaNoPeriodo {

        @Test
        @DisplayName("N1: plano nunca aprovado não expõe o treino de hoje")
        void planoNuncaAprovadoNaoExpoeHoje() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje, null);
            salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).isEmpty();
        }

        @ParameterizedTest(name = "hoje + {0}")
        @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14})
        @DisplayName("N2: plano nunca aprovado não expõe treino em nenhum dia da janela da home")
        void planoNuncaAprovadoNaoExpoeJanela(int k) {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            LocalDate dia = hoje.plusDays(k);
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, dia, null);
            salvarTreino(plano, dia, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje.plusDays(14))).isEmpty();
        }

        @Test
        @DisplayName("N4: plano aprovado expõe o treino")
        void planoAprovadoExpoe() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null);
            TreinoPlanejado treino = salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).extracting(TreinoPlanejado::getId)
                    .containsExactly(treino.getId());
        }

        @Test
        @DisplayName("N5: plano rejeitado não expõe o treino")
        void planoRejeitadoNaoExpoe() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.REJEITADO, hoje, null);
            salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).isEmpty();
        }

        @Test
        @DisplayName("N6: plano reaberto por prova continua expondo o treino")
        void planoReabertoPorProvaExpoe() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje,
                    MotivoReaberturaRevisao.PROVA_INSERIDA);
            TreinoPlanejado treino = salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).extracting(TreinoPlanejado::getId)
                    .containsExactly(treino.getId());
        }

        @Test
        @DisplayName("N7: treino em revisão no plano reaberto não chega ao atleta; o resto da semana sim")
        void treinoEmRevisaoOculto() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje,
                    MotivoReaberturaRevisao.PROVA_INSERIDA);
            TreinoPlanejado emRevisao = salvarTreino(plano, hoje, LocalDateTime.now());
            emRevisao.setRevisaoPendente(true);
            treinoPlanejadoRepository.save(emRevisao);
            TreinoPlanejado intacto = salvarTreino(plano, hoje, LocalDateTime.now().minusMinutes(1));
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).extracting(TreinoPlanejado::getId)
                    .containsExactly(intacto.getId());
            assertThat(treinoPlanejadoRepository.existsVisivelParaAtleta(
                    emRevisao.getId(), atleta.getAssessoria().getId())).isFalse();
        }

        @Test
        @DisplayName("N7e: depois da aprovação o treino volta a aparecer")
        void treinoPublicadoReaparece() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null);
            TreinoPlanejado treino = salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).extracting(TreinoPlanejado::getId)
                    .containsExactly(treino.getId());
            assertThat(treinoPlanejadoRepository.existsVisivelParaAtleta(
                    treino.getId(), atleta.getAssessoria().getId())).isTrue();
        }

        @Test
        @DisplayName("N8: plano mais novo não aprovado cede ao treino do plano aprovado anterior no mesmo dia")
        void planoNovoNaoAprovadoCedeAoAprovado() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal aprovado = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null);
            TreinoPlanejado doAprovado = salvarTreino(aprovado, hoje, LocalDateTime.now().minusDays(2));
            // semana deslocada em um dia (o índice único barra dois planos ativos na mesma semana); ainda contém hoje
            PlanoSemanal novo = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje.plusDays(1), null);
            salvarTreino(novo, hoje, LocalDateTime.now().minusDays(3)); // criado antes: venceria a ordenação
            flushClear();

            assertThat(buscar(atleta, hoje, hoje)).extracting(TreinoPlanejado::getId)
                    .containsExactly(doAprovado.getId());
        }

        @Test
        @DisplayName("N9: o atleta dono consultado com outro tenant não recebe o treino")
        void outroTenantNaoRecebe() {
            Atleta atleta = seedAtleta();
            Atleta deOutraAssessoria = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null);
            salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            List<TreinoPlanejado> resultado = treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(
                    atleta.getId(), deOutraAssessoria.getAssessoria().getId(), hoje, hoje);

            assertThat(resultado).isEmpty();
        }
    }

    @Nested
    @DisplayName("findFirstForManualMatch")
    class ManualMatch {

        private static final List<TreinoExecucaoStatus> ELEGIVEIS =
                List.of(TreinoExecucaoStatus.PENDENTE, TreinoExecucaoStatus.PERDIDO);

        @Test
        @DisplayName("A3c: planejado de plano não visível não é candidato ao vínculo")
        void naoVisivelNaoCasa() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje, null);
            salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(manualMatch(atleta, hoje)).isEmpty();
        }

        @Test
        @DisplayName("A3c: planejado de plano visível continua casando")
        void visivelCasa() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null);
            TreinoPlanejado treino = salvarTreino(plano, hoje, LocalDateTime.now());
            flushClear();

            assertThat(manualMatch(atleta, hoje)).get().extracting(TreinoPlanejado::getId)
                    .isEqualTo(treino.getId());
        }

        @Test
        @DisplayName("A3c: com os dois no mesmo dia, vence o visível mesmo sendo o mais novo")
        void visivelVenceNaoVisivelMaisAntigo() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal oculto = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje, null);
            salvarTreino(oculto, hoje, LocalDateTime.now().minusDays(3));
            PlanoSemanal aprovado = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje.plusDays(1), null);
            TreinoPlanejado visivel = salvarTreino(aprovado, hoje, LocalDateTime.now());
            flushClear();

            assertThat(manualMatch(atleta, hoje)).get().extracting(TreinoPlanejado::getId)
                    .isEqualTo(visivel.getId());
        }

        @Test
        @DisplayName("N7j: treino em revisão não é candidato ao vínculo do registro manual")
        void emRevisaoNaoCasa() {
            Atleta atleta = seedAtleta();
            LocalDate hoje = LocalDate.now();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje,
                    MotivoReaberturaRevisao.PROVA_INSERIDA);
            TreinoPlanejado treino = salvarTreino(plano, hoje, LocalDateTime.now());
            treino.setRevisaoPendente(true);
            treinoPlanejadoRepository.save(treino);
            flushClear();

            assertThat(manualMatch(atleta, hoje)).isEmpty();
        }

        private java.util.Optional<TreinoPlanejado> manualMatch(Atleta atleta, LocalDate data) {
            return treinoPlanejadoRepository.findFirstForManualMatch(
                    atleta.getId(), atleta.getAssessoria().getId(), data, TipoTreino.CONTINUO, ELEGIVEIS);
        }
    }

    // ---- helpers (espelha PlanoSemanalVisibilidadeAtletaTest) ----

    private List<TreinoPlanejado> buscar(Atleta atleta, LocalDate inicio, LocalDate fim) {
        return treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(
                atleta.getId(), atleta.getAssessoria().getId(), inicio, fim);
    }

    private void flushClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private Atleta seedAtleta() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Visibilidade Treino");
        assessoria.setDominio("visibilidade-treino-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Visibilidade Treino");
        atleta.setEmail("visibilidade-treino-" + UUID.randomUUID() + "@test.com");
        atleta.setObjetivo("Correr 10km");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private PlanoSemanal salvarPlano(Atleta atleta, PlanoReviewStatus reviewStatus, LocalDate diaNaSemana,
                                     MotivoReaberturaRevisao motivoReabertura) {
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(atleta);
        meta.setAssessoria(atleta.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(diaNaSemana.minusDays(3));
        plano.setSemanaFim(diaNaSemana.plusDays(3));
        plano.setVolumePlanejadoKm(BigDecimal.valueOf(40));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(reviewStatus);
        plano.setObjetivoSemanal("Semana base");
        plano.setMotivoReabertura(motivoReabertura);
        return planoSemanalRepository.save(plano);
    }

    private TreinoPlanejado salvarTreino(PlanoSemanal plano, LocalDate data, LocalDateTime criadoEm) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(plano.getAtleta());
        treino.setTenantId(plano.getAssessoria().getId());
        treino.setDataTreino(data);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setDuracaoMin(Duration.ofMinutes(50));
        treino.setDistanciaKm(BigDecimal.valueOf(10.0));
        treino.setCriadoEm(criadoEm);
        return treinoPlanejadoRepository.save(treino);
    }
}
