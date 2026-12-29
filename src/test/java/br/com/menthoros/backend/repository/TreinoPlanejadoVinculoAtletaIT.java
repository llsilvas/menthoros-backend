package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.services.TreinoService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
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
 * fix-athlete-activity-link-visibility, D6: as duas consultas em lote do vínculo atividade-planejado
 * contra o Postgres (dois níveis de visibilidade, devido, ocupação) e o custo fixo delas na lista.
 */
@Transactional
class TreinoPlanejadoVinculoAtletaIT extends AbstractIntegrationTest {

    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private TreinoService treinoService;
    @Autowired private TreinoMapper treinoMapper;

    @PersistenceContext
    private EntityManager entityManager;

    private final LocalDate hoje = LocalDate.now();

    @AfterEach
    void limparTenant() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("findIdsVisiveisAoAtleta")
    class IdsVisiveis {

        @Test
        @DisplayName("A5b: planejado visível vinculado volta mesmo com data fora da janela")
        void visivelForaDaJanela() {
            Atleta atleta = seedAtleta();
            TreinoPlanejado tp = salvarTreino(salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje.minusDays(40), null),
                    hoje.minusDays(40), TipoTreino.CONTINUO);
            flushClear();

            assertThat(idsVisiveis(atleta, tp)).containsExactly(tp.getId());
        }

        @Test
        @DisplayName("N5: plano não visível não expõe o planejado vinculado")
        void planoNaoVisivel() {
            Atleta atleta = seedAtleta();
            TreinoPlanejado tp = salvarTreino(salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje, null),
                    hoje, TipoTreino.CONTINUO);
            flushClear();

            assertThat(idsVisiveis(atleta, tp)).isEmpty();
        }

        @Test
        @DisplayName("N6: treino em revisão em plano reaberto não é exposto")
        void treinoEmRevisao() {
            Atleta atleta = seedAtleta();
            TreinoPlanejado tp = salvarTreino(salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje,
                    MotivoReaberturaRevisao.PROVA_INSERIDA), hoje, TipoTreino.CONTINUO);
            tp.setRevisaoPendente(true);
            treinoPlanejadoRepository.save(tp);
            flushClear();

            assertThat(idsVisiveis(atleta, tp)).isEmpty();
        }

        @Test
        @DisplayName("N1/A4: planejado de outro atleta ou consulta com outro tenant não volta")
        void outroAtletaOuTenant() {
            Atleta dono = seedAtleta();
            Atleta outro = seedAtleta();
            TreinoPlanejado tp = salvarTreino(salvarPlano(dono, PlanoReviewStatus.APROVADO, hoje, null),
                    hoje, TipoTreino.CONTINUO);
            flushClear();

            assertThat(treinoPlanejadoRepository.findIdsVisiveisAoAtleta(
                    outro.getId(), dono.getAssessoria().getId(), List.of(tp.getId()))).isEmpty();
            assertThat(treinoPlanejadoRepository.findIdsVisiveisAoAtleta(
                    dono.getId(), outro.getAssessoria().getId(), List.of(tp.getId()))).isEmpty();
        }

        private List<UUID> idsVisiveis(Atleta atleta, TreinoPlanejado tp) {
            return treinoPlanejadoRepository.findIdsVisiveisAoAtleta(
                    atleta.getId(), atleta.getAssessoria().getId(), List.of(tp.getId()));
        }
    }

    @Nested
    @DisplayName("findDiasComPlanejadoLivreVisivel")
    class DiasComPlanejadoLivre {

        @Test
        @DisplayName("A2: planejado visível, devido e livre marca o dia")
        void livreMarcaODia() {
            Atleta atleta = seedAtleta();
            salvarTreino(salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null), hoje, TipoTreino.CONTINUO);
            flushClear();

            assertThat(dias(atleta)).containsExactly(hoje);
        }

        @Test
        @DisplayName("N9: dia só com DESCANSO não conta")
        void descansoNaoConta() {
            Atleta atleta = seedAtleta();
            salvarTreino(salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null), hoje, TipoTreino.DESCANSO);
            flushClear();

            assertThat(dias(atleta)).isEmpty();
        }

        @ParameterizedTest(name = "realizado {0}")
        @ValueSource(strings = {"SINCRONIZADO", "CANCELADO"})
        @DisplayName("N7/N12: planejado com realizado vinculado, cancelado inclusive, não está livre")
        void ocupadoNaoConta(String status) {
            Atleta atleta = seedAtleta();
            TreinoPlanejado tp = salvarTreino(salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje, null),
                    hoje, TipoTreino.CONTINUO);
            TreinoRealizado r = salvarRealizado(atleta, hoje, tp);
            r.setStatusSincronizacao(StatusSincronizacao.valueOf(status));
            treinoRealizadoRepository.save(r);
            flushClear();

            assertThat(dias(atleta)).isEmpty();
        }

        @Test
        @DisplayName("N5/N6: plano não visível ou treino em revisão não marcam o dia")
        void naoVisivelNaoConta() {
            Atleta atleta = seedAtleta();
            salvarTreino(salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje, null), hoje, TipoTreino.CONTINUO);
            TreinoPlanejado emRevisao = salvarTreino(salvarPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO,
                    hoje.plusDays(1), MotivoReaberturaRevisao.PROVA_INSERIDA), hoje, TipoTreino.CONTINUO);
            emRevisao.setRevisaoPendente(true);
            treinoPlanejadoRepository.save(emRevisao);
            flushClear();

            assertThat(dias(atleta)).isEmpty();
        }

        private List<LocalDate> dias(Atleta atleta) {
            return treinoPlanejadoRepository.findDiasComPlanejadoLivreVisivel(
                    atleta.getId(), atleta.getAssessoria().getId(), hoje.minusDays(7), hoje);
        }
    }

    @Nested
    @DisplayName("listarTreinosRecentes")
    class CustoDaLista {

        @ParameterizedTest(name = "{0} atividade(s) vinculada(s)")
        @ValueSource(ints = {1, 3})
        @DisplayName("1.15: o vínculo soma exatamente dois statements SQL, qualquer que seja o tamanho da lista")
        void custoFixo(int quantidade) {
            Atleta atleta = seedAtleta();
            PlanoSemanal plano = salvarPlano(atleta, PlanoReviewStatus.APROVADO, hoje.minusDays(3), null);
            for (int i = 0; i < quantidade; i++) {
                TreinoPlanejado tp = salvarTreino(plano, hoje.minusDays(i), TipoTreino.CONTINUO);
                salvarRealizado(atleta, hoje.minusDays(i), tp);
            }
            salvarRealizado(atleta, hoje.minusDays(5), null);
            flushClear();
            UUID tenantId = atleta.getAssessoria().getId();
            TenantContext.setTenantId(tenantId);
            Statistics stats = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
            stats.setStatisticsEnabled(true);

            stats.clear();
            treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atleta.getId(), tenantId, hoje.minusDays(7), hoje).forEach(treinoMapper::toOutputDto);
            long semVinculo = stats.getPrepareStatementCount();
            flushClear();

            stats.clear();
            var lista = treinoService.listarTreinosRecentes(atleta.getId(), 7);
            long comVinculo = stats.getPrepareStatementCount();

            assertThat(lista).hasSize(quantidade + 1);
            assertThat(comVinculo - semVinculo).isEqualTo(2);
        }
    }

    // ---- helpers (espelha TreinoPlanejadoVisibilidadeAtletaTest) ----

    private void flushClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private Atleta seedAtleta() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Vinculo Atleta");
        assessoria.setDominio("vinculo-atleta-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Vinculo");
        atleta.setEmail("vinculo-atleta-" + UUID.randomUUID() + "@test.com");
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

    private TreinoPlanejado salvarTreino(PlanoSemanal plano, LocalDate data, TipoTreino tipo) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(plano.getAtleta());
        treino.setTenantId(plano.getAssessoria().getId());
        treino.setDataTreino(data);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setTipoTreino(tipo);
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setDuracaoMin(Duration.ofMinutes(50));
        treino.setDistanciaKm(BigDecimal.valueOf(10.0));
        treino.setCriadoEm(LocalDateTime.now());
        return treinoPlanejadoRepository.save(treino);
    }

    private TreinoRealizado salvarRealizado(Atleta atleta, LocalDate data, TreinoPlanejado planejado) {
        TreinoRealizado r = new TreinoRealizado();
        r.setAtleta(atleta);
        r.setTenantId(atleta.getAssessoria().getId());
        r.setDataTreino(data);
        r.setDiaSemana(DiaSemana.SEGUNDA);
        r.setTipoTreino(TipoTreino.CONTINUO);
        r.setTreinoPlanejado(planejado);
        return treinoRealizadoRepository.save(r);
    }
}
