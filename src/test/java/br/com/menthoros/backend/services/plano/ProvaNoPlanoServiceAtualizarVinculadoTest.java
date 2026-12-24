package br.com.menthoros.backend.services.plano;

import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.mapper.TreinoMapperImpl;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.services.PlanoReviewService;
import br.com.menthoros.backend.services.impl.PostApprovalEditCoordinator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * D5 (prova-no-plano-semanal): {@code atualizarTreinoVinculado} — mudança só de nome/tempo
 * objetivo atualiza o treino vinculado sem reabrir a revisão do coach.
 */
@ExtendWith(MockitoExtension.class)
class ProvaNoPlanoServiceAtualizarVinculadoTest {

    @Mock private ProvaRepository provaRepository;
    @Mock private PlanoSemanalRepository planoSemanalRepository;
    @Mock private PlanoReviewService planoReviewService;
    @Mock private PostApprovalEditCoordinator coordinator;
    private final TreinoMapper treinoMapper = new TreinoMapperImpl(null, null);

    private ProvaNoPlanoService service;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        service = new ProvaNoPlanoService(provaRepository, treinoMapper, planoSemanalRepository, planoReviewService, coordinator);
    }

    @Nested
    @DisplayName("atualizarTreinoVinculado")
    class AtualizarTreinoVinculado {

        @Test
        @DisplayName("atualiza descricao/ritmoAlvo/duracaoMin do treino vinculado sem reabrir revisão")
        void atualizaSemReabrir() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Novo Nome da Prova", Duration.ofHours(2));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva, TreinoExecucaoStatus.PENDENTE);
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.APROVADO, vinculado);

            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(plano)).thenReturn(plano);

            service.atualizarTreinoVinculado(prova);

            assertThat(vinculado.getDescricao()).isEqualTo("Novo Nome da Prova");
            assertThat(vinculado.getDuracaoMin()).isEqualTo(Duration.ofHours(2));
            verify(planoReviewService, never()).reabrirRevisao(any(), any(), any());
            assertThat(plano.getReviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
        }

        @Test
        @DisplayName("D2: a atualização do treino vinculado grava o alvo igual ao planejado")
        void atualizacaoGravaAlvoIgualAoPlanejado() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Prova", Duration.ofHours(2));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva, TreinoExecucaoStatus.PENDENTE);
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.APROVADO, vinculado);
            plano.setVolumeAlvoKm(BigDecimal.valueOf(99));
            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(plano)).thenReturn(plano);

            service.atualizarTreinoVinculado(prova);

            assertThat(plano.getVolumeAlvoKm()).isEqualByComparingTo(plano.getVolumePlanejadoKm());
        }

        @Test
        @DisplayName("N7i: em plano reaberto, o treino vinculado atualizado pela prova não entra em revisão")
        void planoReabertoNaoMarca() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Novo Nome", Duration.ofHours(2));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva, TreinoExecucaoStatus.PENDENTE);
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, vinculado);
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);

            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(plano)).thenReturn(plano);

            service.atualizarTreinoVinculado(prova);

            assertThat(vinculado.getDescricao()).isEqualTo("Novo Nome");
            assertThat(vinculado.isRevisaoPendente()).isFalse();
        }

        @Test
        @DisplayName("P11: salvar a Prova restaura data, etapas e observação de um treino divergente")
        void restauraEspelho() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Prova", Duration.ofHours(1));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva.minusDays(1), TreinoExecucaoStatus.PENDENTE);
            vinculado.setObservacao("aquecer 2 km");
            vinculado.setEtapas(new ArrayList<>(List.of(new br.com.menthoros.backend.entity.EtapaTreino())));
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.APROVADO, vinculado);
            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));
            when(coordinator.capturarAntesDaProva(vinculado))
                    .thenReturn(new PostApprovalEditCoordinator.EstadoEnviado(Optional.empty(), "{}"));

            service.atualizarTreinoVinculado(prova);

            assertThat(vinculado.getDataTreino()).isEqualTo(dataProva);
            assertThat(vinculado.getDiaSemana().name())
                    .isEqualTo(br.com.menthoros.backend.util.Utils
                            .converterDayOfWeekParaDiaSemana(dataProva.getDayOfWeek()).name());
            assertThat(vinculado.getObservacao()).isNull();
            assertThat(vinculado.getEtapas()).isEmpty();
            verify(coordinator).capturarAntesDaProva(vinculado);
            verify(coordinator).reenviarSeAProvaMudouORelogio(org.mockito.ArgumentMatchers.eq(plano),
                    org.mockito.ArgumentMatchers.eq(vinculado), any());
        }

        @Test
        @DisplayName("treino vinculado convertido em outro tipo mantém etapas e data, sem reenvio")
        void convertidoNaoVoltaAoEspelho() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Prova", Duration.ofHours(1));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva.minusDays(1), TreinoExecucaoStatus.PENDENTE);
            vinculado.setTipoTreino(TipoTreino.CONTINUO);
            vinculado.setEtapas(new ArrayList<>(List.of(new br.com.menthoros.backend.entity.EtapaTreino())));
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.APROVADO, vinculado);
            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));

            service.atualizarTreinoVinculado(prova);

            assertThat(vinculado.getDataTreino()).isEqualTo(dataProva.minusDays(1));
            assertThat(vinculado.getEtapas()).hasSize(1);
            org.mockito.Mockito.verifyNoInteractions(coordinator);
        }

        @Test
        @DisplayName("treino REALIZADO não é tocado")
        void naoTocaRealizado() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Novo Nome", Duration.ofHours(2));
            TreinoPlanejado vinculado = treinoVinculado(prova, dataProva, TreinoExecucaoStatus.REALIZADO);
            String descricaoOriginal = vinculado.getDescricao();
            PlanoSemanal plano = planoCom(atleta, PlanoReviewStatus.APROVADO, vinculado);

            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.of(plano));

            service.atualizarTreinoVinculado(prova);

            assertThat(vinculado.getDescricao()).isEqualTo(descricaoOriginal);
            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("sem semana aberta: no-op")
        void semSemanaNoOp() {
            Atleta atleta = atletaComAssessoria();
            LocalDate dataProva = LocalDate.now().plusDays(3);
            Prova prova = provaCom(atleta, dataProva, "Novo Nome", Duration.ofHours(2));

            when(planoSemanalRepository.findSemanaAbertaParaProva(atleta.getId(), tenantId, dataProva))
                    .thenReturn(Optional.empty());

            service.atualizarTreinoVinculado(prova);

            verify(planoSemanalRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("travarSemanasEmOrdem")
    class TravarSemanasEmOrdem {

        @Test
        @DisplayName("D7: trava as semanas em ordem crescente de data, qualquer que seja a ordem recebida")
        void travaEmOrdemCrescente() {
            Atleta atleta = atletaComAssessoria();
            LocalDate depois = LocalDate.now().plusDays(10);
            LocalDate antes = LocalDate.now().plusDays(2);
            Prova prova = provaCom(atleta, depois, "Prova", Duration.ofHours(1));

            service.travarSemanasEmOrdem(prova, depois, antes);

            org.mockito.InOrder ordem = org.mockito.Mockito.inOrder(planoSemanalRepository);
            ordem.verify(planoSemanalRepository).findSemanaAbertaParaProva(atleta.getId(), tenantId, antes);
            ordem.verify(planoSemanalRepository).findSemanaAbertaParaProva(atleta.getId(), tenantId, depois);
        }

        @Test
        @DisplayName("data nula (prova sem data anterior) é ignorada")
        void ignoraDataNula() {
            Atleta atleta = atletaComAssessoria();
            LocalDate data = LocalDate.now().plusDays(2);
            Prova prova = provaCom(atleta, data, "Prova", Duration.ofHours(1));

            service.travarSemanasEmOrdem(prova, null, data);

            verify(planoSemanalRepository).findSemanaAbertaParaProva(atleta.getId(), tenantId, data);
            org.mockito.Mockito.verifyNoMoreInteractions(planoSemanalRepository);
        }
    }

    // ---- helpers ----

    private Atleta atletaComAssessoria() {
        Assessoria assessoria = new Assessoria();
        assessoria.setId(tenantId);
        Atleta atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        atleta.setAssessoria(assessoria);
        return atleta;
    }

    private Prova provaCom(Atleta atleta, LocalDate dataProva, String nome, Duration tempoObjetivo) {
        Prova prova = Prova.builder()
                .id(UUID.randomUUID())
                .nomeProva(nome)
                .dataProva(dataProva)
                .distancia(DistanciaProva.KM_10)
                .distanciaKm(BigDecimal.valueOf(10.0))
                .tipoProva(TipoProva.CORRIDA_RUA)
                .statusProva(ProvaStatus.PLANEJADA)
                .tempoObjetivo(tempoObjetivo)
                .build();
        prova.setAtleta(atleta);
        prova.setAssessoria(atleta.getAssessoria());
        return prova;
    }

    private TreinoPlanejado treinoVinculado(Prova prova, LocalDate dataTreino, TreinoExecucaoStatus status) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setDataTreino(dataTreino);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setTipoTreino(TipoTreino.PROVA);
        treino.setStatusTreino(status);
        treino.setDuracaoMin(Duration.ofMinutes(50));
        treino.setDistanciaKm(BigDecimal.valueOf(10.0));
        treino.setDescricao("Nome antigo");
        treino.setProva(prova);
        return treino;
    }

    private PlanoSemanal planoCom(Atleta atleta, PlanoReviewStatus reviewStatus, TreinoPlanejado... treinos) {
        PlanoSemanal plano = new PlanoSemanal();
        plano.setId(UUID.randomUUID());
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(reviewStatus);
        plano.setSemanaInicio(LocalDate.now().minusDays(1));
        plano.setSemanaFim(LocalDate.now().plusDays(6));
        plano.setVolumePlanejadoKm(BigDecimal.valueOf(50));
        List<TreinoPlanejado> lista = new ArrayList<>(List.of(treinos));
        plano.setTreinosPlanejados(lista);
        return plano;
    }
}
