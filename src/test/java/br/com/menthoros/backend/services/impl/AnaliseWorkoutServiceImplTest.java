package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.AnaliseWorkoutOutputDto;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.config.core.WorkoutAnalysisProperties;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.AtletaDesfecho;
import br.com.menthoros.backend.services.AthleteMessageClassifier;
import br.com.menthoros.backend.services.WorkoutAnalysisEligibility;
import br.com.menthoros.backend.enums.PrimaryAnalysisCause;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnaliseWorkoutServiceImplTest {

    @Mock
    private AiWorkoutAnalysisRepository analiseRepository;

    @Mock
    private TreinoRealizadoRepository treinoRealizadoRepository;

    // Real, não mock: a janela (maxIdadeDias = 30) é a regra sob teste no "fora da janela".
    @Spy
    private WorkoutAnalysisEligibility eligibility = new WorkoutAnalysisEligibility(new WorkoutAnalysisProperties());

    @InjectMocks
    private AnaliseWorkoutServiceImpl service;

    private UUID treinoId;
    private UUID tenantId;
    private TreinoRealizado treino;
    private AnaliseWorkout analiseCompleted;

    @BeforeEach
    void setUp() {
        treinoId = UUID.randomUUID();
        tenantId = UUID.randomUUID();

        treino = new TreinoRealizado();
        treino.setTenantId(tenantId);

        analiseCompleted = new AnaliseWorkout();
        analiseCompleted.setId(UUID.randomUUID());
        analiseCompleted.setTreinoRealizadoId(treinoId);
        analiseCompleted.setTenantId(tenantId);
        analiseCompleted.setStatus(AnaliseStatus.COMPLETED);
        analiseCompleted.setSummaryPt("Execução dentro do esperado");
        analiseCompleted.setPrimaryCause(PrimaryAnalysisCause.NORMAL);
        analiseCompleted.setExecutionScore(8);
        analiseCompleted.setTags(List.of("GOOD_EXECUTION"));
        analiseCompleted.setAnalyzedAt(Instant.now());
    }

    @Test
    void returns_completed_analysis_for_valid_tenant() {
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analiseCompleted));

        Optional<AnaliseWorkoutOutputDto> result = service.buscarAnalise(treinoId, tenantId);

        assertThat(result).isPresent();
        assertThat(result.get().status()).isEqualTo(AnaliseStatus.COMPLETED);
        assertThat(result.get().executionScore()).isEqualTo(8);
        assertThat(result.get().primaryCause()).isEqualTo(PrimaryAnalysisCause.NORMAL);
    }

    @Test
    void returns_empty_when_analysis_is_pending() {
        AnaliseWorkout pending = new AnaliseWorkout();
        pending.setStatus(AnaliseStatus.PENDING);
        pending.setTenantId(tenantId);

        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(pending));

        Optional<AnaliseWorkoutOutputDto> result = service.buscarAnalise(treinoId, tenantId);

        assertThat(result).isEmpty();
    }

    @Test
    void returns_empty_when_no_analysis_exists_yet() {
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        Optional<AnaliseWorkoutOutputDto> result = service.buscarAnalise(treinoId, tenantId);

        assertThat(result).isEmpty();
    }

    @Test
    void throws_not_found_when_treino_belongs_to_different_tenant() {
        TreinoRealizado outroTreino = new TreinoRealizado();
        outroTreino.setTenantId(UUID.randomUUID()); // tenant diferente

        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(outroTreino));

        assertThatThrownBy(() -> service.buscarAnalise(treinoId, tenantId))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void throws_not_found_when_treino_does_not_exist() {
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.buscarAnalise(treinoId, tenantId))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void returns_failed_analysis_when_status_is_failed() {
        AnaliseWorkout failed = new AnaliseWorkout();
        failed.setId(UUID.randomUUID());
        failed.setTreinoRealizadoId(treinoId);
        failed.setTenantId(tenantId);
        failed.setStatus(AnaliseStatus.FAILED);
        failed.setErrorMessage("Timeout ao chamar Claude API");
        failed.setAnalyzedAt(Instant.now());

        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(failed));

        Optional<AnaliseWorkoutOutputDto> result = service.buscarAnalise(treinoId, tenantId);

        assertThat(result).isPresent();
        assertThat(result.get().status()).isEqualTo(AnaliseStatus.FAILED);
    }

    // ===== Desfecho para o treinador (fix-analysis-block-reason, 1.10, 1.11, 1.13, 2.3, 2.4, 2.8) =====

    private AnaliseWorkout comDesfecho(AnaliseStatus status, AtletaDesfecho desfecho, String motivo) {
        AnaliseWorkout a = new AnaliseWorkout();
        a.setId(UUID.randomUUID());
        a.setTreinoRealizadoId(treinoId);
        a.setTenantId(tenantId);
        a.setStatus(status);
        a.setAtletaDesfecho(desfecho);
        a.setAtletaBloqueadoMotivo(motivo);
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(a));
        return a;
    }

    @Test
    void distingue_falha_bloqueado_e_vazio_com_motivo_na_bloqueada() {
        comDesfecho(AnaliseStatus.FAILED, AtletaDesfecho.FALHA, null);
        assertThat(service.buscarAnalise(treinoId, tenantId).orElseThrow().atletaDesfecho()).isEqualTo(AtletaDesfecho.FALHA);

        comDesfecho(AnaliseStatus.COMPLETED, AtletaDesfecho.VAZIO, null);
        assertThat(service.buscarAnalise(treinoId, tenantId).orElseThrow().atletaDesfecho()).isEqualTo(AtletaDesfecho.VAZIO);

        comDesfecho(AnaliseStatus.COMPLETED, AtletaDesfecho.BLOQUEADO, "JARGAO_TECNICO");
        AnaliseWorkoutOutputDto bloqueada = service.buscarAnalise(treinoId, tenantId).orElseThrow();
        assertThat(bloqueada.atletaDesfecho()).isEqualTo(AtletaDesfecho.BLOQUEADO);
        assertThat(bloqueada.atletaBloqueadoMotivo()).isEqualTo("JARGAO_TECNICO");
        assertThat(bloqueada.atletaMensagemRetida()).isNull();
    }

    @Test
    void sinaliza_mensagem_retida_pelo_classificador_sem_texto() {
        comDesfecho(AnaliseStatus.COMPLETED, AtletaDesfecho.BLOQUEADO, AthleteMessageClassifier.MOTIVO_CLASSIFICADOR);

        AnaliseWorkoutOutputDto dto = service.buscarAnalise(treinoId, tenantId).orElseThrow();

        assertThat(dto.atletaMensagemRetida()).isTrue();
        assertThat(dto.atletaComoFoi()).isNull();
        assertThat(dto.atletaReconhecimento()).isNull();
    }

    @Test
    void analise_anterior_sem_desfecho_responde_como_hoje() {
        comDesfecho(AnaliseStatus.COMPLETED, null, null);

        AnaliseWorkoutOutputDto dto = service.buscarAnalise(treinoId, tenantId).orElseThrow();

        assertThat(dto.atletaDesfecho()).isNull();
        assertThat(dto.atletaMensagemRetida()).isNull();
        assertThat(dto.status()).isEqualTo(AnaliseStatus.COMPLETED);
    }

    @Test
    void fora_da_janela_com_rpe_sem_linha_devolve_desfecho_fora_da_janela() {
        treino.setPercepcaoEsforco(6);
        treino.setDataTreino(LocalDate.now().minusDays(31));
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.empty());

        AnaliseWorkoutOutputDto dto = service.buscarAnalise(treinoId, tenantId).orElseThrow();

        assertThat(dto.atletaDesfecho()).isEqualTo(AtletaDesfecho.FORA_DA_JANELA);
        assertThat(dto.status()).isNull();
        assertThat(dto.treinoRealizadoId()).isEqualTo(treinoId);
    }

    @Test
    void fora_da_janela_com_pending_presa_devolve_fora_da_janela() {
        treino.setPercepcaoEsforco(6);
        treino.setDataTreino(LocalDate.now().minusDays(31));
        comDesfecho(AnaliseStatus.PENDING, null, null);

        assertThat(service.buscarAnalise(treinoId, tenantId).orElseThrow().atletaDesfecho())
                .isEqualTo(AtletaDesfecho.FORA_DA_JANELA);
    }

    @Test
    void fora_da_janela_com_completed_devolve_a_analise_como_hoje() {
        treino.setPercepcaoEsforco(6);
        treino.setDataTreino(LocalDate.now().minusDays(31));
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(analiseCompleted));

        AnaliseWorkoutOutputDto dto = service.buscarAnalise(treinoId, tenantId).orElseThrow();

        assertThat(dto.status()).isEqualTo(AnaliseStatus.COMPLETED);
        assertThat(dto.atletaDesfecho()).isNull();
    }

    @Test
    void dentro_da_janela_sem_linha_segue_vazio() {
        treino.setPercepcaoEsforco(6);
        treino.setDataTreino(LocalDate.now().minusDays(29));
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.empty());

        assertThat(service.buscarAnalise(treinoId, tenantId)).isEmpty();
    }

    @Test
    void data_nula_sem_linha_segue_vazio() {
        treino.setPercepcaoEsforco(6);
        when(treinoRealizadoRepository.findById(treinoId)).thenReturn(Optional.of(treino));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.empty());

        assertThat(service.buscarAnalise(treinoId, tenantId)).isEmpty();
    }

    @Test
    void leituras_nao_dependem_de_llm() {
        // A12/Q8: nenhuma das duas leituras recebe ModelRouter nem ChatClient — não há como chamar LLM.
        for (Class<?> leitura : List.of(AnaliseWorkoutServiceImpl.class, AtletaWorkoutAnalysisServiceImpl.class)) {
            for (var ctor : leitura.getDeclaredConstructors()) {
                assertThat(ctor.getParameterTypes()).doesNotContain(
                        br.com.menthoros.backend.routing.ModelRouter.class,
                        org.springframework.ai.chat.client.ChatClient.class);
            }
        }
    }
}
