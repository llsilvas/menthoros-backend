package br.com.menthoros.backend.jobs;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.dto.output.RecommendationExplanation;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.SugestaoCoach;
import br.com.menthoros.backend.enums.ExplanationConfidence;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.StatusSugestao;
import br.com.menthoros.backend.enums.TipoSugestao;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.SugestaoCoachRepository;
import br.com.menthoros.backend.services.CoachAttentionQueueService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SugestaoCoachGeneratorJobTest {

    @Mock private AssessoriaRepository assessoriaRepository;
    @Mock private CoachAttentionQueueService coachAttentionQueueService;
    @Mock private SugestaoCoachRepository sugestaoCoachRepository;
    @Mock private AtletaRepository atletaRepository;
    @Mock private ObjectMapper objectMapper;

    @InjectMocks private SugestaoCoachGeneratorJob job;

    private UUID tenantId;
    private UUID atletaId;
    private Assessoria assessoria;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
        assessoria = Assessoria.builder().id(tenantId).nome("Assessoria Teste").build();
        atleta = Atleta.builder().id(atletaId).build();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("gerarSugestoes")
    class GerarSugestoes {

        @Test
        @DisplayName("cria sugestão para sinal CRITICA com confidence HIGH e tipo RECOVERY")
        void criaParaSinalCritica() throws JsonProcessingException {
            CoachAttentionItemOutputDto item = itemDto(Severidade.CRITICA, MotivoAtencao.FADIGA, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));

            job.gerarSugestoes();

            ArgumentCaptor<SugestaoCoach> captor = ArgumentCaptor.forClass(SugestaoCoach.class);
            verify(sugestaoCoachRepository).save(captor.capture());
            SugestaoCoach salva = captor.getValue();
            assertThat(salva.getTipo()).isEqualTo(TipoSugestao.RECOVERY);
            assertThat(salva.getStatus()).isEqualTo(StatusSugestao.PENDING);
            assertThat(salva.getConfidence()).isEqualTo("HIGH");
            assertThat(salva.getSummary()).isEqualTo(MotivoAtencao.FADIGA.getSuggestedAction());
            assertThat(salva.getTenantId()).isEqualTo(tenantId);
            assertThat(salva.getExpiresAt()).isAfter(Instant.now());
        }

        @Test
        @DisplayName("cria sugestão para sinal ALTA com confidence MEDIUM e tipo NEW_PLAN")
        void criaParaSinalAlta() throws JsonProcessingException {
            CoachAttentionItemOutputDto item = itemDto(Severidade.ALTA, MotivoAtencao.SEM_PLANO, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));

            job.gerarSugestoes();

            ArgumentCaptor<SugestaoCoach> captor = ArgumentCaptor.forClass(SugestaoCoach.class);
            verify(sugestaoCoachRepository).save(captor.capture());
            assertThat(captor.getValue().getConfidence()).isEqualTo("MEDIUM");
            assertThat(captor.getValue().getTipo()).isEqualTo(TipoSugestao.NEW_PLAN);
        }

        @Test
        @DisplayName("ignora sinal com severidade MEDIA — save nunca chamado")
        void ignoraSinalMedia() {
            CoachAttentionItemOutputDto item = itemDto(Severidade.MEDIA, MotivoAtencao.ADERENCIA, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));

            job.gerarSugestoes();

            verifyNoInteractions(sugestaoCoachRepository);
        }

        @Test
        @DisplayName("idempotência: DataIntegrityViolationException é capturada silenciosamente")
        void idempotenciaCapturaDuplicata() throws JsonProcessingException {
            CoachAttentionItemOutputDto item = itemDto(Severidade.CRITICA, MotivoAtencao.FADIGA, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));
            when(sugestaoCoachRepository.save(any())).thenThrow(new DataIntegrityViolationException("uk_sugestao_pending"));

            assertThatNoException().isThrownBy(() -> job.gerarSugestoes());
            verify(sugestaoCoachRepository).save(any());
        }

        @Test
        @DisplayName("já existe sugestão PENDING do mesmo tipo — não tenta o INSERT")
        void naoInsereQuandoJaExistePending() {
            CoachAttentionItemOutputDto item = itemDto(Severidade.ALTA, MotivoAtencao.SEM_PLANO, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));
            when(sugestaoCoachRepository.existsByAtletaIdAndTipoAndStatus(
                    atletaId, TipoSugestao.NEW_PLAN, StatusSugestao.PENDING)).thenReturn(true);

            job.gerarSugestoes();

            verify(sugestaoCoachRepository, never()).save(any());
        }

        @Test
        @DisplayName("sem PENDING para (atleta, tipo) — insere, checando exatamente esse par")
        void insereQuandoNaoExistePending() {
            CoachAttentionItemOutputDto item = itemDto(Severidade.ALTA, MotivoAtencao.SEM_PLANO, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));
            when(sugestaoCoachRepository.existsByAtletaIdAndTipoAndStatus(
                    atletaId, TipoSugestao.NEW_PLAN, StatusSugestao.PENDING)).thenReturn(false);

            job.gerarSugestoes();

            verify(sugestaoCoachRepository).save(any());
        }

        @Test
        @DisplayName("TenantContext limpo no finally mesmo quando getAttentionQueue lança exceção")
        void tenantContextLimpoNoFinally() {
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenThrow(new RuntimeException("falha simulada"));

            assertThatNoException().isThrownBy(() -> job.gerarSugestoes());
            assertThat(TenantContext.getTenantId()).isNull();
        }

        @Test
        @DisplayName("serializa RecommendationExplanation no reasoningJson quando explanation presente")
        void serializaReasoningQuandoPresente() throws JsonProcessingException {
            RecommendationExplanation explanation = new RecommendationExplanation(
                    "TSB muito negativo", List.of("RecoveryCargaSkill.FADIGA_EXTREMA"), ExplanationConfidence.HIGH);
            CoachAttentionItemOutputDto item = itemDto(Severidade.CRITICA, MotivoAtencao.FADIGA, explanation);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));
            when(objectMapper.writeValueAsString(explanation)).thenReturn("{\"rationale\":\"TSB muito negativo\"}");

            job.gerarSugestoes();

            ArgumentCaptor<SugestaoCoach> captor = ArgumentCaptor.forClass(SugestaoCoach.class);
            verify(sugestaoCoachRepository).save(captor.capture());
            assertThat(captor.getValue().getReasoningJson()).isEqualTo("{\"rationale\":\"TSB muito negativo\"}");
            verify(objectMapper).writeValueAsString(eq(explanation));
        }

        @Test
        @DisplayName("reasoningJson é null quando explanation é null — objectMapper não chamado")
        void reasoningNullQuandoSemExplanation() throws JsonProcessingException {
            CoachAttentionItemOutputDto item = itemDto(Severidade.ALTA, MotivoAtencao.ZONAS_VENCIDAS, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.of(atleta));

            job.gerarSugestoes();

            ArgumentCaptor<SugestaoCoach> captor = ArgumentCaptor.forClass(SugestaoCoach.class);
            verify(sugestaoCoachRepository).save(captor.capture());
            assertThat(captor.getValue().getReasoningJson()).isNull();
            verifyNoInteractions(objectMapper);
        }

        @Test
        @DisplayName("ignora atleta não encontrado no repositório — sem exceção")
        void ignoraAtletaNaoEncontrado() {
            CoachAttentionItemOutputDto item = itemDto(Severidade.CRITICA, MotivoAtencao.FADIGA, null);
            when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
            when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));
            when(atletaRepository.findById(atletaId)).thenReturn(Optional.empty());

            assertThatNoException().isThrownBy(() -> job.gerarSugestoes());
            verifyNoInteractions(sugestaoCoachRepository);
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("motivos ignorados")
    class MotivosIgnorados {

        /** DOR_RECORRENTE: com dor, conversa antes de carga — a sugestão com edição é a fatia 2. */
        @org.junit.jupiter.params.ParameterizedTest(name = "{0} não vira sugestão e não gera aviso no log")
        @org.junit.jupiter.params.provider.EnumSource(value = MotivoAtencao.class, names = {"PROVA_ATLETA", "DOR_RECORRENTE", "PULO_DOR"})
        void ignoraMotivoSemWarn(MotivoAtencao motivo) {
            ch.qos.logback.classic.Logger logger =
                    (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SugestaoCoachGeneratorJob.class);
            ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                    new ch.qos.logback.core.read.ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            try {
                CoachAttentionItemOutputDto item = itemDto(Severidade.CRITICA, motivo, null);
                when(assessoriaRepository.findByAtivoTrue()).thenReturn(List.of(assessoria));
                when(coachAttentionQueueService.getAttentionQueue()).thenReturn(List.of(item));

                job.gerarSugestoes();

                verify(sugestaoCoachRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
                verify(atletaRepository, org.mockito.Mockito.never()).findById(org.mockito.ArgumentMatchers.any());
                assertThat(appender.list)
                        .noneMatch(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN);
            } finally {
                logger.detachAppender(appender);
            }
        }
    }

    private CoachAttentionItemOutputDto itemDto(Severidade severidade, MotivoAtencao motivo,
                                                 RecommendationExplanation explanation) {
        return new CoachAttentionItemOutputDto(
                atletaId,
                "Atleta Teste",
                severidade,
                100,
                motivo,
                motivo.getSuggestedAction(),
                Instant.now(),
                List.of(),
                explanation
        );
    }
}
