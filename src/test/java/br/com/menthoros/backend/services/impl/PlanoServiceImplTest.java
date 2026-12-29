package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.domain.planner.AthleteBaseline;
import br.com.menthoros.backend.domain.planner.AthleteConstraints;
import br.com.menthoros.backend.domain.planner.ConstraintValidationResult;
import br.com.menthoros.backend.domain.planner.InjuryRiskAssessment;
import br.com.menthoros.backend.domain.planner.InjuryRiskLevel;
import br.com.menthoros.backend.domain.planner.OnboardingContext;
import br.com.menthoros.backend.domain.planner.PlanningPolicy;
import br.com.menthoros.backend.domain.planner.ReviewMode;
import br.com.menthoros.backend.domain.planner.TrainingPhase;
import br.com.menthoros.backend.domain.planner.WeekPlanSkeleton;
import br.com.menthoros.backend.domain.planner.WeeklyLoadTarget;
import br.com.menthoros.backend.dto.input.DadosPlanoDto;
import br.com.menthoros.backend.dto.llm.PlanoSemanalLlmDto;
import br.com.menthoros.backend.dto.llm.TreinoPlanejadoLlmDto;
import br.com.menthoros.backend.dto.output.MetricasSemanaisMedias;
import br.com.menthoros.backend.dto.output.PlanoSemanalOutputDto;
import br.com.menthoros.backend.dto.output.PadroesTreino;
import br.com.menthoros.backend.dto.output.ResultadoAnalise;
import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.RevisaoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.*;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.exception.LLMException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.mapper.AtletaMapper;
import br.com.menthoros.backend.mapper.PlanoSemanalMapper;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.IaService;
import br.com.menthoros.backend.services.ProgressaoTreinoService;
import br.com.menthoros.backend.services.helper.RedistribuicaoTreinoHelper;
import br.com.menthoros.backend.services.helper.RegraGeracaoTreino;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.multitenancy.TenantContext;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * This class tests the PlanoServiceImpl class using JUnit 5 and Mockito.
 * <p>
 * The @ExtendWith(MockitoExtension.class) annotation is used to enable
 * Mockito's annotations (@Mock, @InjectMocks, etc.) in JUnit 5 tests.
 */
@ExtendWith(MockitoExtension.class)
class PlanoServiceImplTest {

    /** Relógio do AtletaHojeResolver; hoje = 2026-11-05 por padrão, trocado pelos testes de 1.17/1.18. */
    private java.time.Clock relogioDoAtleta = java.time.Clock.fixed(java.time.Instant.parse("2026-11-05T15:00:00Z"), java.time.ZoneOffset.UTC);

    @Mock
    private IaService iaService;
    @Mock
    private br.com.menthoros.backend.services.helper.LlmCallLedger llmCallLedger;
    @Mock
    private ProgressaoTreinoService progressaoTreinoService;
    @Mock
    private AtletaRepository atletaRepository;
    @Mock
    private AtletaMapper atletaMapper;
    @Mock
    private TreinoMapper treinoMapper;
    @Mock
    private PlanoSemanalMapper planoSemanalMapper;
    @Mock
    private PlanoMetadadosRepository planoMetadadosRepository;
    @Mock
    private PlanoSemanalRepository planoSemanalRepository;
    @Mock
    private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock
    private RedistribuicaoTreinoHelper redistribuicaoHelper;
    @Mock
    private RegraGeracaoTreino regraGeracaoTreino;
    @Mock
    private br.com.menthoros.backend.services.PlanoMetadadosService planoMetadadosService;
    @Mock
    private MetricasAlertaService metricasAlertaService;
    @Mock
    private MetricasAgregadasServiceImpl metricasAgregadasService;
    @Mock
    private br.com.menthoros.backend.services.helper.PlannerShadowService plannerShadowService;
    @Mock
    private br.com.menthoros.backend.services.onboarding.OnboardingService onboardingService;
    @Mock
    private br.com.menthoros.backend.services.PlanoReviewService planoReviewService;
    @Mock
    private br.com.menthoros.backend.services.prompt.WeeklyReviewPromptProvider weeklyReviewPromptProvider;
    @Mock
    private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Mock
    private br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository aiWorkoutAnalysisRepository;
    // Real: o serviço lê getAthleteMessage().isEnabled() — mock devolveria null.
    @org.mockito.Spy
    private br.com.menthoros.backend.config.core.WorkoutAnalysisProperties workoutAnalysisProperties =
            new br.com.menthoros.backend.config.core.WorkoutAnalysisProperties();

    // Limiter real com spy (fair-llm-concurrency-per-tenant): pass-through de verdade, e o spy
    // permite afirmar que a fase 2 passa pela faixa interativa.
    private br.com.menthoros.backend.services.helper.LlmConcurrencyLimiter llmConcurrencyLimiter;

    // Loader e persister REAIS sobre os mesmos mocks (refactor-llm-call-outside-transaction): o
    // comportamento observavel do fluxo continua sendo testado pelo orquestrador, e as
    // asserções sobre repositorios/colaboradores seguem validas sem alteração.
    private br.com.menthoros.backend.services.helper.PlanGenerationContextLoader contextLoader;
    private br.com.menthoros.backend.services.helper.PlanGenerationPersister persister;
    @org.mockito.Mock
    private br.com.menthoros.backend.services.plano.ProvaNoPlanoService provaNoPlanoService;
    @Mock
    private br.com.menthoros.backend.repository.IntegracaoExternaRepository integracaoExternaRepository;
    private PlanoServiceImpl planoService;
    private io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry;

    private UUID tenantId;

    @BeforeEach
    void setUpTenant() {
        contextLoader = new br.com.menthoros.backend.services.helper.PlanGenerationContextLoader(
                org.mockito.Mockito.mock(br.com.menthoros.backend.services.helper.CadastroAtletaService.class), atletaRepository, planoMetadadosService, treinoRealizadoRepository, treinoMapper,
                planoSemanalRepository, planoSemanalMapper, progressaoTreinoService, weeklyReviewPromptProvider,
                onboardingService,
                new br.com.menthoros.backend.services.helper.SeasonWeekContextResolver(null, null, false));
        org.springframework.test.util.ReflectionTestUtils.setField(contextLoader, "migrateExistingEnabled", true);
        org.mockito.Mockito.lenient()
                .when(provaNoPlanoService.garantirProvasNaSemana(
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        meterRegistry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        persister = new br.com.menthoros.backend.services.helper.PlanGenerationPersister(
                planoSemanalRepository, planoMetadadosRepository, treinoMapper, planoSemanalMapper,
                redistribuicaoHelper, metricasAlertaService, metricasAgregadasService, plannerShadowService,
                onboardingService, planoReviewService, eventPublisher, provaNoPlanoService, meterRegistry,
                org.mockito.Mockito.mock(br.com.menthoros.backend.services.helper.CoberturaSemanalPolicy.class));
        org.springframework.test.util.ReflectionTestUtils.setField(persister, "autoApproveEnabled", true);
        llmConcurrencyLimiter = org.mockito.Mockito.spy(
                new br.com.menthoros.backend.services.helper.LlmConcurrencyLimiter(4, 2, 1));
        planoService = new PlanoServiceImpl(iaService, llmConcurrencyLimiter, contextLoader, persister, planoSemanalRepository,
                treinoRealizadoRepository, planoSemanalMapper, eventPublisher, aiWorkoutAnalysisRepository,
                workoutAnalysisProperties, plannerShadowService,
                meterRegistry, llmCallLedger,
                // Contexto real sobre o repositório mockado; hoje = 2026-11-05 em São Paulo
                new br.com.menthoros.backend.services.helper.ApprovedWorkoutEditContext(
                        new br.com.menthoros.backend.services.helper.AtletaHojeResolver(java.time.Clock.fixed(
                                java.time.Instant.parse("2026-11-05T15:00:00Z"), java.time.ZoneOffset.UTC)),
                        new br.com.menthoros.backend.services.helper.ApprovedWorkoutEditPolicy(),
                        integracaoExternaRepository),
                new br.com.menthoros.backend.services.helper.AtletaHojeResolver(new java.time.Clock() {
                    @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
                    @Override public java.time.Clock withZone(java.time.ZoneId zona) { return relogioDoAtleta.withZone(zona); }
                    @Override public java.time.Instant instant() { return relogioDoAtleta.instant(); }
                }));

        tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        lenient().when(onboardingService.possuiBaseline(any(), any())).thenReturn(true);
        lenient().when(onboardingService.montarContexto(any(), any())).thenReturn(
                new OnboardingContext(
                        new AthleteBaseline(null, null),
                        0.0,
                        new PlanningPolicy(ReviewMode.MANDATORY_BLOCKING, 0.0, true),
                        new AthleteConstraints(List.of(), null, null, List.of()), null));
    }

    @AfterEach
    void tearDownTenant() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("computarSkeletonSeHabilitado — matriz fail-open (planner-engine-enforcement §4, Decisao 3)")
    class ComputarSkeletonSeHabilitado {

        private br.com.menthoros.backend.services.helper.PlanGenerationContext ctx() {
            return ctx(Optional.empty());
        }

        private br.com.menthoros.backend.services.helper.PlanGenerationContext ctx(
                Optional<OnboardingContext> onboardingContext) {
            var atleta = criarAtletaMock(UUID.randomUUID());
            var dados = new br.com.menthoros.backend.dto.input.DadosPlanoDto(
                    atleta, LocalDate.now(), null, Collections.emptyList(), criarPlanoMetaDadosMock());
            return new br.com.menthoros.backend.services.helper.PlanGenerationContext(
                    dados, null, null, LocalDate.of(2026, 9, 7), null, null, onboardingContext, java.util.UUID.randomUUID());
        }

        private br.com.menthoros.backend.services.helper.SkeletonPrePrompt invoke() throws Exception {
            return invoke(ctx());
        }

        private br.com.menthoros.backend.services.helper.SkeletonPrePrompt invoke(
                br.com.menthoros.backend.services.helper.PlanGenerationContext ctx) throws Exception {
            var m = PlanoServiceImpl.class.getDeclaredMethod("computarSkeletonSeHabilitado",
                    br.com.menthoros.backend.services.helper.PlanGenerationContext.class);
            m.setAccessible(true);
            try {
                return (br.com.menthoros.backend.services.helper.SkeletonPrePrompt) m.invoke(planoService, ctx);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw e;
            }
        }

        private double fallbackCount() {
            var c = meterRegistry.find("planner.fallback_legacy.count").counter();
            return c == null ? 0.0 : c.count();
        }

        @Test
        @DisplayName("flag off: skeleton null, sem fallback, planner nem é chamado, sem métrica de fallback")
        void flagOff() throws Exception {
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerEnabled", false);

            var resultado = invoke();

            assertThat(resultado.skeleton()).isNull();
            assertThat(resultado.fallback()).isFalse();
            verify(plannerShadowService, never()).computarSkeleton(any(), any(), any(), any(), any(), any());
            assertThat(fallbackCount()).isZero();
        }

        @Test
        @DisplayName("planner falha ANTES do LLM + fail-open=true: skeleton null + fallback=true (pipeline legado) + planner.fallback_legacy.count")
        void falhaComFailOpen() throws Exception {
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerEnabled", true);
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerFailOpen", true);
            when(plannerShadowService.computarSkeleton(any(), any(), any(), any(), any(), any()))
                    .thenThrow(new IllegalStateException("planner indisponível"));

            var resultado = invoke();

            assertThat(resultado.skeleton()).isNull();
            assertThat(resultado.fallback()).isTrue();
            assertThat(fallbackCount()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("planner falha ANTES do LLM + fail-open=false: erro de domínio, nada gerado, sem fallback")
        void falhaComFailClosed() {
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerEnabled", true);
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerFailOpen", false);
            when(plannerShadowService.computarSkeleton(any(), any(), any(), any(), any(), any()))
                    .thenThrow(new IllegalStateException("planner indisponível"));

            assertThatThrownBy(this::invoke)
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class);
            assertThat(fallbackCount()).isZero();
        }

        @Test
        @DisplayName("fix-cold-start-load-model: o OnboardingContext do ctx chega ao skeleton pré-prompt "
                + "(antes ia Optional.empty() hardcoded, e o regime cold-start nunca guiava a IA)")
        void onboardingContextDoCtxChegaAoSkeletonPrePrompt() throws Exception {
            org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerEnabled", true);
            var calibrationStage = br.com.menthoros.backend.domain.planner.CalibrationStage.OBSERVATION;
            var onboardingContext = new OnboardingContext(
                    new AthleteBaseline(20.0, LocalDate.now()),
                    0.5,
                    new PlanningPolicy(ReviewMode.MANDATORY_BLOCKING, 0.0, true),
                    new AthleteConstraints(List.of(), null, null, List.of()),
                    calibrationStage);
            var skeletonEsperado = new br.com.menthoros.backend.domain.planner.WeekPlanSkeleton(
                    br.com.menthoros.backend.domain.planner.TrainingPhase.BASE,
                    new br.com.menthoros.backend.domain.planner.WeeklyLoadTarget(120.0, 90.0, 150.0, "teste"),
                    List.of(),
                    new br.com.menthoros.backend.domain.planner.InjuryRiskAssessment(
                            br.com.menthoros.backend.domain.planner.InjuryRiskLevel.SAFE, false, null),
                    new br.com.menthoros.backend.domain.planner.ConstraintValidationResult(true, List.of()),
                    false, null, LocalDate.now(), "escopo-teste", Optional.empty());
            when(plannerShadowService.computarSkeleton(any(), any(), any(), any(), eq(Optional.of(onboardingContext)), any()))
                    .thenReturn(skeletonEsperado);

            var resultado = invoke(ctx(Optional.of(onboardingContext)));

            assertThat(resultado.skeleton()).isSameAs(skeletonEsperado);
            assertThat(resultado.fallback()).isFalse();
            verify(plannerShadowService).computarSkeleton(any(), any(), any(), any(), eq(Optional.of(onboardingContext)), any());
        }
    }

    private void mockMetricasAgregadasEAlertas(PlanoMetaDados metaDados) {
        when(metricasAgregadasService.calcularMetricasSemanais(any(), anyInt()))
                .thenReturn(new MetricasSemanaisMedias(BigDecimal.valueOf(30.0), 300, 4.0));
        when(metricasAgregadasService.calcularPadroesTreino(any()))
                .thenReturn(new PadroesTreino(0, 0));

        when(metricasAlertaService.analisarMetricas(any()))
                .thenReturn(new ResultadoAnalise(
                        "NORMAL",
                        "Continuar treinamento normalmente, respeitando os princípios de progressão.",
                        null,
                        false, false, false, false,
                        Collections.emptyList()
                ));
    }

    @Test
    @DisplayName("Deve gerar plano com atleta válido e modo de geração válido")
    void deveGerarPlanoComAtletaValidoEModoGeracaoValido() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        DadosPlanoDto dadosPlano = new DadosPlanoDto(atleta, LocalDate.now(), null, Collections.emptyList(), metaDados);

        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        List<TreinoPlanejadoLlmDto> treinos = criarTreinosCompletos();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        mockMetricasAgregadasEAlertas(metaDados);

        // Mock dependencies
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));

        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then
            assertNotNull(resultado);
            assertEquals(planoSalvo, resultado);

            verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
            verify(planoSemanalRepository).save(any(PlanoSemanal.class));
            verify(planoMetadadosRepository, times(1)).save(any(PlanoMetaDados.class));
        }
    }

    @Test
    @DisplayName("fix-cold-start-load-model: falha do LLM depois do loader NAO impede que o "
            + "OnboardingContext ja tenha sido resolvido/persistido na Fase 1 (efeito documentado em "
            + "PlanGenerationContextLoader.load — resolverOnboardingContext roda em toda tentativa)")
    void llmFalhaDepoisDoLoaderMasOnboardingContextJaFoiResolvido() {
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("timeout do LLM"));

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            assertThrows(LLMException.class, () -> planoService.gerarPlanoTreino(atletaId, modoGeracao));

            // A geração falhou (nenhum plano persistido), mas o loader (Fase 1) ja resolveu o
            // OnboardingContext antes de chamar o LLM — comportamento intencional documentado em
            // PlanGenerationContextLoader.load: montarContexto roda em toda tentativa, nao so nas
            // que persistem um plano.
            verify(onboardingService).montarContexto(atletaId, tenantId);
            verify(planoSemanalRepository, never()).save(any(PlanoSemanal.class));
        }
    }

    @Test
    @DisplayName("planner-engine-enforcement 8.5.h: fail-open=false propaga DomainRuleViolationException "
            + "(422) pelo fluxo publico gerarPlanoTreino — antes do refactor, a falha pre-prompt caia no "
            + "catch generico de gerarPlanoSemanal e virava LLMException (503), status errado para o "
            + "'erro de dominio, nada gerado' que a Decisao 3 do design documenta")
    void falhaComFailOpenFalsoPropagaDomainRuleViolationPeloFluxoPublico() {
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
        org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerEnabled", true);
        org.springframework.test.util.ReflectionTestUtils.setField(planoService, "plannerFailOpen", false);

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(plannerShadowService.computarSkeleton(any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("planner indisponível"));

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            assertThatThrownBy(() -> planoService.gerarPlanoTreino(atletaId, modoGeracao))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                    .isNotInstanceOf(LLMException.class);

            verify(iaService, never())
                    .geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("IA-06 (review.md 2026-09-05): DomainRuleViolationException lançada por "
            + "iaService.geraPlanoSemanalAvancado (ex.: PlanoResilienceService esgotando o orçamento "
            + "de retries em validarEstrutura3Etapas/IA-04) chega ao chamador de gerarPlanoTreino como "
            + "DomainRuleViolationException (422) — antes do fix caía no catch (Exception) genérico "
            + "de gerarPlanoSemanal e virava LLMException (503)")
    void domainRuleViolationDoIaServicePropagaSemVirarLlmException() {
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenThrow(new DomainRuleViolationException(
                        "Não foi possível gerar o plano desta semana. Tente novamente ou ajuste os parâmetros do atleta."));

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            assertThatThrownBy(() -> planoService.gerarPlanoTreino(atletaId, modoGeracao))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .isNotInstanceOf(LLMException.class);

            verify(planoSemanalRepository, never()).save(any(PlanoSemanal.class));
        }
    }

    @Test
    @DisplayName("Deve lançar exceção quando LLM retorna plano nulo")
    void deveLancarExcecaoQuandoLlmRetornaPlanoNulo() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(null);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When & Then
            assertThrows(LLMException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, modoGeracao));

            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
            verify(redistribuicaoHelper, never()).redistribuirTreinos(any(), any(), any(), any(), any(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("A chamada ao LLM da geração interativa passa pela faixa interativa do limiter")
    void geracaoInterativaPassaPeloLimiter() throws InterruptedException {
        UUID atletaId = UUID.randomUUID();
        stubsDeGeracaoCompleta(atletaId);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(criarPlanoSemanalMock());

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA);

            verify(llmConcurrencyLimiter).executarInterativo(any());
        }
    }

    @Test
    @DisplayName("Plano ativo na semana aborta ANTES de chamar o LLM (checagem cedo, design D3)")
    void planoAtivoNaSemanaAbortaAntesDoLlm() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(planoSemanalRepository.existePlanoAtivoNaSemana(eq(atletaId), any(LocalDate.class), eq(tenantId)))
                .thenReturn(true);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When & Then
            assertThrows(br.com.menthoros.backend.exception.PlanoJaExistenteException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, modoGeracao));

            verifyNoInteractions(iaService);
            verify(planoSemanalRepository, never()).save(any(PlanoSemanal.class));
        }
    }

    @Test
    @DisplayName("Violação do índice de plano ativo no commit vira PlanoJaExistenteException (design D3)")
    void violacaoDoIndiceDePlanoAtivoViraPlanoJaExistente() {
        UUID atletaId = UUID.randomUUID();
        stubsDeGeracaoCompleta(atletaId);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenThrow(
                new org.springframework.dao.DataIntegrityViolationException("could not execute statement",
                        new RuntimeException("ERROR: duplicate key value violates unique constraint \""
                                + br.com.menthoros.backend.exception.PlanoJaExistenteException.INDICE_PLANO_ATIVO + "\"")));

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            assertThrows(br.com.menthoros.backend.exception.PlanoJaExistenteException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
        }
    }

    @Test
    @DisplayName("Violação de OUTRA constraint no commit NÃO vira PlanoJaExistenteException (segue 409)")
    void violacaoDeOutraConstraintNaoEMascarada() {
        UUID atletaId = UUID.randomUUID();
        stubsDeGeracaoCompleta(atletaId);
        org.springframework.dao.DataIntegrityViolationException outra =
                new org.springframework.dao.DataIntegrityViolationException("could not execute statement",
                        new RuntimeException("ERROR: duplicate key value violates unique constraint \"uk_outra_tabela\""));
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenThrow(outra);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            org.springframework.dao.DataIntegrityViolationException lancada = assertThrows(
                    org.springframework.dao.DataIntegrityViolationException.class,
                    () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            assertSame(outra, lancada);
        }
    }

    /** Stubs do caminho feliz até o save do plano — compartilhados pelos testes de conflito. */
    @Nested
    @DisplayName("desfecho da requisição no ledger (add-plan-generation-ledger, D6)")
    // Lenient: o helper stubsDeGeracaoCompleta cobre o caminho inteiro e vários cenários abortam cedo.
    @org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
    class DesfechoNoLedger {

        private void stubsAteAPersistencia(UUID atletaId) {
            stubsDeGeracaoCompleta(atletaId);
            when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenAnswer(inv -> inv.getArgument(0));
        }

        private org.springframework.dao.DataIntegrityViolationException violacaoDoIndice() {
            return new org.springframework.dao.DataIntegrityViolationException("could not execute statement",
                    new RuntimeException("ERROR: duplicate key value violates unique constraint \""
                            + br.com.menthoros.backend.exception.PlanoJaExistenteException.INDICE_PLANO_ATIVO + "\""));
        }

        @Test
        @DisplayName("plano persistido → PERSISTED com o id da requisição que foi ao plano")
        void persistido() {
            UUID atletaId = UUID.randomUUID();
            stubsAteAPersistencia(atletaId);
            org.mockito.ArgumentCaptor<PlanoSemanal> salvo = org.mockito.ArgumentCaptor.forClass(PlanoSemanal.class);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA);
            }

            verify(planoSemanalRepository).save(salvo.capture());
            org.mockito.ArgumentCaptor<UUID> req = org.mockito.ArgumentCaptor.forClass(UUID.class);
            verify(llmCallLedger).registrarDesfecho(req.capture(),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.PERSISTED));
            assertNotNull(req.getValue());
            assertEquals(req.getValue(), salvo.getValue().getGenerationRequestId());
        }

        @Test
        @DisplayName("corrida perdida no índice da V52 depois do LLM → CONFLICT")
        void conflitoNoIndice() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenThrow(violacaoDoIndice());

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(br.com.menthoros.backend.exception.PlanoJaExistenteException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger).registrarDesfecho(any(UUID.class),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.CONFLICT));
        }

        @Test
        @DisplayName("re-checagem do persister acha plano ativo depois do LLM → CONFLICT")
        void conflitoNaRechecagem() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            // fast-path (antes do LLM) diz que não existe; a re-checagem na transação de escrita diz que existe
            when(planoSemanalRepository.existePlanoAtivoNaSemana(eq(atletaId), any(), any()))
                    .thenReturn(false).thenReturn(true);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(br.com.menthoros.backend.exception.PlanoJaExistenteException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(iaService).geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any());
            verify(llmCallLedger).registrarDesfecho(any(UUID.class),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.CONFLICT));
        }

        @Test
        @DisplayName("regra de domínio violada na persistência (pós-LLM) → REJECTED_POST_LLM")
        void rejeitadoPosLlm() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            // A garantia da prova devolve lista vazia → validarTreinosGerados lança regra de domínio
            // depois de o LLM ter sido aceito (mesma classe de erro do estágio 2 fail-closed).
            when(provaNoPlanoService.garantirProvasNaSemana(any(), any(), any(), any())).thenReturn(java.util.List.of());

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(DomainRuleViolationException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger).registrarDesfecho(any(UUID.class),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.REJECTED_POST_LLM));
        }

        @Test
        @DisplayName("erro inesperado na persistência → PERSIST_ERROR, e a exceção segue como 503")
        void erroDePersistencia() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenThrow(new RuntimeException("banco fora"));

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(LLMException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger).registrarDesfecho(any(UUID.class),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.PERSIST_ERROR));
        }

        @Test
        @DisplayName("outra constraint violada na persistência → PERSIST_ERROR (não é conflito de plano)")
        void outraConstraint() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenThrow(
                    new org.springframework.dao.DataIntegrityViolationException("x",
                            new RuntimeException("violates unique constraint \"uk_outra\"")));

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger).registrarDesfecho(any(UUID.class),
                    eq(br.com.menthoros.backend.ai.ledger.GenerationOutcome.PERSIST_ERROR));
        }

        @Test
        @DisplayName("LLM falha antes de aceitar → nenhum desfecho (a linha da chamada já diz tudo)")
        void semDesfechoQuandoLlmFalha() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(iaService.geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenThrow(new LLMException("503"));

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(LLMException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger, never()).registrarDesfecho(any(), any());
        }

        @Test
        @DisplayName("LLM devolve nulo → nenhum desfecho")
        void semDesfechoQuandoLlmDevolveNulo() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(iaService.geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(null);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(LLMException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verify(llmCallLedger, never()).registrarDesfecho(any(), any());
        }

        @Test
        @DisplayName("plano ativo detectado antes do LLM → nenhum desfecho e nenhuma chamada")
        void semDesfechoQuandoAbortaAntesDoLlm() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(planoSemanalRepository.existePlanoAtivoNaSemana(eq(atletaId), any(), any())).thenReturn(true);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(br.com.menthoros.backend.exception.PlanoJaExistenteException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            verifyNoInteractions(iaService);
            verify(llmCallLedger, never()).registrarDesfecho(any(), any());
        }

        @Test
        @DisplayName("loader falha (atleta inexistente) → nenhum desfecho")
        void semDesfechoQuandoLoaderFalha() {
            UUID atletaId = UUID.randomUUID();
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThrows(br.com.menthoros.backend.exception.DomainNotFoundException.class,
                    () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));

            verify(llmCallLedger, never()).registrarDesfecho(any(), any());
        }

        @Test
        @DisplayName("escopo da requisição fica aberto durante o IaService, com o id do contexto e o nome do atleta, e fecha depois")
        void escopoDaRequisicaoEmVoltaDoIaService() {
            UUID atletaId = UUID.randomUUID();
            stubsAteAPersistencia(atletaId);
            java.util.concurrent.atomic.AtomicReference<java.util.Optional<UUID>> vistoDentro = new java.util.concurrent.atomic.AtomicReference<>();
            when(iaService.geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenAnswer(inv -> {
                        vistoDentro.set(br.com.menthoros.backend.ai.ledger.LlmCallScope.currentGenerationRequestId());
                        return criarPlanoSemanalLlmDto();
                    });

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                PlanoSemanal salvo = planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA);
                assertEquals(vistoDentro.get().orElseThrow(), salvo.getGenerationRequestId());
            }

            assertTrue(br.com.menthoros.backend.ai.ledger.LlmCallScope.currentGenerationRequestId().isEmpty(),
                    "o escopo tem de fechar ao sair do IaService");
        }

        @Test
        @DisplayName("escopo da requisição fecha mesmo quando o IaService lança")
        void escopoFechaNaFalha() {
            UUID atletaId = UUID.randomUUID();
            stubsDeGeracaoCompleta(atletaId);
            when(iaService.geraPlanoSemanalAvancado(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenThrow(new LLMException("503"));

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                assertThrows(LLMException.class,
                        () -> planoService.gerarPlanoTreino(atletaId, ModoGeracaoPlano.PROXIMA_SEMANA));
            }

            assertTrue(br.com.menthoros.backend.ai.ledger.LlmCallScope.currentGenerationRequestId().isEmpty());
        }
    }

    private void stubsDeGeracaoCompleta(UUID atletaId) {
        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoEntity = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        mockMetricasAgregadasEAlertas(metaDados);
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), any(), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));
        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoEntity);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);
    }

    @Test
    @DisplayName("Deve lançar exceção quando não há treinos redistribuídos após redistribuição")
    void deveLancarExcecaoQuandoNaoHaTreinosRedistribuidosAposRedistribuicao() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.SEMANA_ATUAL;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(redistribuicaoHelper.redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), any(), any()))
                .thenReturn(Collections.emptyList());

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When & Then
            DomainRuleViolationException exception = assertThrows(DomainRuleViolationException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, modoGeracao));

            assertTrue(exception.getMessage().contains("Não foi possível gerar treinos"));

            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
            verify(redistribuicaoHelper).redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), any(), any());
        }
    }

    @Test
    @DisplayName("Deve lançar exceção com ID de atleta inválido")
    void deveLancarExcecaoComIdAtletaInvalido() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

        // When & Then
        assertThrows(RuntimeException.class, () ->
                planoService.gerarPlanoTreino(atletaId, modoGeracao));

        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(iaService, never()).geraPlanoSemanalAvancado(any(), any(), any(), eq(modoGeracao), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Deve lançar exceção quando LLM lança exceção durante geração")
    void deveLancarExcecaoQuandoLlmLancaExcecaoDuranteGeracao() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenThrow(new LLMException("Erro na IA"));

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When & Then - should throw LLMException when LLM fails
            LLMException exception = assertThrows(LLMException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, modoGeracao));

            assertEquals("Erro na IA", exception.getMessage());

            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
            verify(redistribuicaoHelper, never()).redistribuirTreinos(any(), any(), any(), any(), any(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("Deve funcionar com diferentes modos de geração")
    void deveFuncionarComDiferentesModosGeracao() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.SEMANA_ATUAL;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        List<TreinoPlanejadoLlmDto> treinosRedistribuidos = criarTreinosRedistribuidosMock();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(redistribuicaoHelper.redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), any(), any()))
                .thenReturn(treinosRedistribuidos);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));

        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then
            assertNotNull(resultado);
            assertEquals(planoSalvo, resultado);

            verify(redistribuicaoHelper).redistribuirTreinos(any(), any(), any(), any(), any(), eq(ModoGeracaoPlano.SEMANA_ATUAL), any(), any());
        }
    }

    @Test
    @DisplayName("Deve priorizar LONGO com base no histórico recente do atleta")
    void deveUsarHistoricoParaDefinirDiaDoLongo() {
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.SEMANA_ATUAL;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setDiaPreferidoLongo(DiaSemana.SABADO);
        atleta.setDiasDisponiveis(List.of(DiaSemana.QUARTA, DiaSemana.DOMINGO));

        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        List<TreinoPlanejadoLlmDto> treinosRedistribuidos = criarTreinosRedistribuidosMock();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        TreinoRealizado longo1 = new TreinoRealizado();
        longo1.setDataTreino(LocalDate.of(2026, 4, 13));
        longo1.setDiaSemana(DiaSemana.DOMINGO);
        longo1.setTipoTreino(TipoTreino.LONGO);

        TreinoRealizado longo2 = new TreinoRealizado();
        longo2.setDataTreino(LocalDate.of(2026, 4, 6));
        longo2.setDiaSemana(DiaSemana.DOMINGO);
        longo2.setTipoTreino(TipoTreino.LONGO);

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(List.of(longo1, longo2));
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(treinoMapper.toOutputDto(longo1)).thenReturn(treinoRealizadoOutput(longo1));
        when(treinoMapper.toOutputDto(longo2)).thenReturn(treinoRealizadoOutput(longo2));
        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(redistribuicaoHelper.redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), eq(DiaSemana.DOMINGO), any()))
                .thenReturn(treinosRedistribuidos);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));

        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            assertNotNull(resultado);
            verify(redistribuicaoHelper).redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), eq(DiaSemana.DOMINGO), any());
        }
    }

    @Test
    @DisplayName("D8: cancelado não conta em ultimosTreinos, NULL conta [task 7.7]")
    void deveExcluirCanceladoDeUltimosTreinos() {
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.SEMANA_ATUAL;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setDiaPreferidoLongo(DiaSemana.SABADO);
        atleta.setDiasDisponiveis(List.of(DiaSemana.QUARTA, DiaSemana.DOMINGO));

        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        List<TreinoPlanejadoLlmDto> treinosRedistribuidos = criarTreinosRedistribuidosMock();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        TreinoRealizado cancelado = new TreinoRealizado();
        cancelado.setDataTreino(LocalDate.of(2026, 4, 13));
        cancelado.setDiaSemana(DiaSemana.DOMINGO);
        cancelado.setTipoTreino(TipoTreino.LONGO);
        cancelado.setStatusSincronizacao(StatusSincronizacao.CANCELADO);

        TreinoRealizado semStatus = new TreinoRealizado();
        semStatus.setDataTreino(LocalDate.of(2026, 4, 6));
        semStatus.setDiaSemana(DiaSemana.DOMINGO);
        semStatus.setTipoTreino(TipoTreino.LONGO);
        semStatus.setStatusSincronizacao(null);

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of(cancelado, semStatus));
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(treinoMapper.toOutputDto(semStatus)).thenReturn(treinoRealizadoOutput(semStatus));
        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(redistribuicaoHelper.redistribuirTreinos(any(), any(), any(), any(), any(), eq(modoGeracao), any(), any()))
                .thenReturn(treinosRedistribuidos);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));

        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            assertNotNull(resultado);
            verify(treinoMapper, never()).toOutputDto(cancelado);
            verify(treinoMapper).toOutputDto(semStatus);
        }
    }

    @Test
    @DisplayName("Deve lançar exceção quando lista de treinos da LLM está vazia")
    void deveLancarExcecaoQuandoListaTreinosLlmEstaVazia() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = new PlanoSemanalLlmDto(
                22, 22, 50.0, 60.0, PlanoStatus.PLANEJADO.getValue(), "Teste Plano", Collections.emptyList()
        , List.of());

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When & Then
            assertThrows(LLMException.class, () ->
                    planoService.gerarPlanoTreino(atletaId, modoGeracao));

            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
            verify(redistribuicaoHelper, never()).redistribuirTreinos(any(), any(), any(), any(), any(), any(), any(), any());
        }
    }

    @Test
    @DisplayName("Deve lançar exceção quando atleta não tem dias disponíveis")
    void deveLancarExcecaoQuandoAtletaNaoTemDiasDisponiveis() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.SEMANA_ATUAL;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setDiasDisponiveis(Collections.emptyList()); // Sem dias disponíveis

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        // When & Then
        DomainRuleViolationException exception = assertThrows(DomainRuleViolationException.class, () ->
                planoService.gerarPlanoTreino(atletaId, modoGeracao));

        // Verifica que a mensagem de erro é sobre dias disponíveis
        assertTrue(exception.getMessage().contains("sem dias disponíveis"));

        // Verifica que a validação falhou antes de chamar serviços de IA ou redistribuição
        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(iaService, never()).geraPlanoSemanalAvancado(any(), any(), any(), eq(modoGeracao), any(), any(), any(), any(), any());
        verify(redistribuicaoHelper, never()).redistribuirTreinos(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Deve lançar exceção quando atleta está inativo")
    void deveLancarExcecaoQuandoAtletaEstaInativo() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setAtivo(AtletaStatus.INATIVO); // Atleta inativo

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        // When & Then
        DomainRuleViolationException exception = assertThrows(DomainRuleViolationException.class, () ->
                planoService.gerarPlanoTreino(atletaId, modoGeracao));

        // Verifica que a mensagem de erro é sobre atleta inativo
        assertTrue(exception.getMessage().contains("atleta inativo"));

        // Verifica que a validação falhou antes de chamar serviços de IA
        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(iaService, never()).geraPlanoSemanalAvancado(any(), any(), any(), eq(modoGeracao), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Deve lançar exceção quando atleta não tem objetivo definido")
    void deveLancarExcecaoQuandoAtletaNaoTemObjetivo() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setObjetivo(null); // Sem objetivo

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        // When & Then
        DomainRuleViolationException exception = assertThrows(DomainRuleViolationException.class, () ->
                planoService.gerarPlanoTreino(atletaId, modoGeracao));

        // Verifica que a mensagem de erro é sobre objetivo
        assertTrue(exception.getMessage().contains("sem objetivo definido"));

        // Verifica que a validação falhou antes de chamar serviços de IA
        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(iaService, never()).geraPlanoSemanalAvancado(any(), any(), any(), eq(modoGeracao), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Deve lançar exceção quando atleta não tem nível de experiência definido")
    void deveLancarExcecaoQuandoAtletaNaoTemNivelExperiencia() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        atleta.setNivelExperiencia(null); // Sem nível de experiência

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        // When & Then
        DomainRuleViolationException exception = assertThrows(DomainRuleViolationException.class, () ->
                planoService.gerarPlanoTreino(atletaId, modoGeracao));

        // Verifica que a mensagem de erro é sobre nível de experiência
        assertTrue(exception.getMessage().contains("sem nível de experiência"));

        // Verifica que a validação falhou antes de chamar serviços de IA
        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(iaService, never()).geraPlanoSemanalAvancado(any(), any(), any(), eq(modoGeracao), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("falha no ProgressaoTreinoService não impede geração do plano")
    void falhaNoProgressaoServiceNaoImpedeGeracao() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        doThrow(new RuntimeException("falha simulada no serviço de progressão"))
                .when(progressaoTreinoService).calcularHistorico(atletaId);

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));
        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then — plano gerado normalmente mesmo sem contexto de progressão
            assertNotNull(resultado);
            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("aplicarAutoApproveSeElegivel (CA5, athlete-onboarding-baseline)")
    class AutoApproveCenarioA {

        @BeforeEach
        void habilitarAutoApprove() {
            org.springframework.test.util.ReflectionTestUtils.setField(persister, "autoApproveEnabled", true);
        }

        @Test
        @DisplayName("EXCEPTION_ONLY + skeleton sem risco -> auto-aprova o plano")
        void autoAprovaComExceptionOnlyESemRisco() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.EXCEPTION_ONLY);
            stubShadow(criarSkeleton(false, InjuryRiskLevel.SAFE));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService).aprovarTransicao(any(PlanoSemanal.class), eq(tenantId), eq(OrigemAprovacao.AUTO_CONFIANCA_ALTA));
        }

        @Test
        @DisplayName("MANDATORY_NON_BLOCKING (Cenario B) -> mantem AGUARDANDO_REVISAO")
        void naoAutoAprovaComMandatoryNonBlocking() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.MANDATORY_NON_BLOCKING);
            stubShadow(criarSkeleton(false, InjuryRiskLevel.SAFE));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("MANDATORY_BLOCKING (Cenario C) -> mantem AGUARDANDO_REVISAO")
        void naoAutoAprovaComMandatoryBlocking() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.MANDATORY_BLOCKING);
            stubShadow(criarSkeleton(false, InjuryRiskLevel.SAFE));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("EXCEPTION_ONLY mas requiresCoachReview=true -> nao auto-aprova (score alto nao basta)")
        void naoAutoAprovaQuandoRequerRevisaoDoCoach() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.EXCEPTION_ONLY);
            stubShadow(criarSkeleton(true, InjuryRiskLevel.SAFE));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("EXCEPTION_ONLY mas injuryRisk=HIGH_RISK -> nao auto-aprova (defesa em profundidade)")
        void naoAutoAprovaQuandoRiscoAlto() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.EXCEPTION_ONLY);
            stubShadow(criarSkeleton(false, InjuryRiskLevel.HIGH_RISK));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("flag onboarding.auto-approve.enabled=false -> nunca auto-aprova mesmo elegivel")
        void naoAutoAprovaQuandoFlagDesabilitada() {
            org.springframework.test.util.ReflectionTestUtils.setField(persister, "autoApproveEnabled", false);
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.EXCEPTION_ONLY);
            stubShadow(criarSkeleton(false, InjuryRiskLevel.SAFE));

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("shadow sem resultado (Optional vazio) -> nao auto-aprova mesmo com EXCEPTION_ONLY")
        void naoAutoAprovaQuandoShadowVazio() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            stubOnboardingContext(ReviewMode.EXCEPTION_ONLY);
            when(plannerShadowService.aplicarShadow(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any()))
                    .thenReturn(Optional.empty());

            executarGeracaoDePlano(atletaId, modoGeracao);

            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        private void stubOnboardingContext(ReviewMode reviewMode) {
            when(onboardingService.montarContexto(any(), any())).thenReturn(
                    new OnboardingContext(
                            new AthleteBaseline(50.0, LocalDate.now()),
                            0.8,
                            new PlanningPolicy(reviewMode, 1.0, false),
                            new AthleteConstraints(List.of(), null, null, List.of()), null));
        }

        private void stubShadow(WeekPlanSkeleton skeleton) {
            when(plannerShadowService.aplicarShadow(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any()))
                    .thenReturn(Optional.of(skeleton));
        }

        private WeekPlanSkeleton criarSkeleton(boolean requiresCoachReview, InjuryRiskLevel risco) {
            return new WeekPlanSkeleton(
                    TrainingPhase.BUILD,
                    new WeeklyLoadTarget(300.0, 270.0, 330.0, "teste"),
                    List.of(),
                    new InjuryRiskAssessment(risco, risco == InjuryRiskLevel.HIGH_RISK, "motivo teste"),
                    new ConstraintValidationResult(true, List.of()),
                    requiresCoachReview,
                    requiresCoachReview ? "requer revisao do coach" : null,
                    LocalDate.now(),
                    "escopo-teste",
                    Optional.empty());
        }

        private void executarGeracaoDePlano(UUID atletaId, ModoGeracaoPlano modoGeracao) {
            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, modoGeracao);
            }
        }
    }

    @Nested
    @DisplayName("resolverOnboardingContext (migracao de atletas legados, Seção 5.7)")
    class MigrateExisting {

        @Test
        @DisplayName("atleta legado + flag desabilitada -> nao calcula OnboardingContext")
        void naoCalculaContextoParaAtletaLegadoComFlagDesabilitada() {
            org.springframework.test.util.ReflectionTestUtils.setField(contextLoader, "migrateExistingEnabled", false);
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            when(onboardingService.possuiBaseline(atletaId, tenantId)).thenReturn(false);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, modoGeracao);
            }

            verify(onboardingService, never()).montarContexto(any(), any());
            verify(planoReviewService, never()).aprovarTransicao(any(), any(), any());
        }

        @Test
        @DisplayName("atleta legado + flag habilitada -> calcula OnboardingContext normalmente")
        void calculaContextoParaAtletaLegadoComFlagHabilitada() {
            org.springframework.test.util.ReflectionTestUtils.setField(contextLoader, "migrateExistingEnabled", true);
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            when(onboardingService.possuiBaseline(atletaId, tenantId)).thenReturn(false);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, modoGeracao);
            }

            verify(onboardingService).montarContexto(atletaId, tenantId);
        }

        @Test
        @DisplayName("atleta ja migrado (possui baseline) + flag desabilitada -> recalcula mesmo assim (CA3)")
        void recalculaParaAtletaJaMigradoMesmoComFlagDesabilitada() {
            org.springframework.test.util.ReflectionTestUtils.setField(contextLoader, "migrateExistingEnabled", false);
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            when(onboardingService.possuiBaseline(atletaId, tenantId)).thenReturn(true);

            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, modoGeracao);
            }

            verify(onboardingService).montarContexto(atletaId, tenantId);
        }
    }

    @Nested
    @DisplayName("avaliarCalibracaoSeAplicavel (retrofit 10.4, athlete-onboarding-baseline)")
    class AvaliarCalibracaoNaGeracaoDePlano {

        @Test
        @DisplayName("skeleton presente -> chama avaliarCalibracaoSeAplicavel com o injuryRisk do shadow")
        void chamaAvaliarCalibracaoQuandoSkeletonPresente() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            WeekPlanSkeleton skeleton = criarSkeletonCalibracao(InjuryRiskLevel.WARNING);
            when(plannerShadowService.aplicarShadow(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any()))
                    .thenReturn(Optional.of(skeleton));

            executarGeracaoDePlanoCalibracao(atletaId, modoGeracao);

            verify(onboardingService).avaliarCalibracaoSeAplicavel(
                    eq(atletaId), eq(tenantId), any(LocalDate.class), eq(InjuryRiskLevel.WARNING));
        }

        @Test
        @DisplayName("shadow vazio (Optional.empty) -> nao chama avaliarCalibracaoSeAplicavel")
        void naoChamaAvaliarCalibracaoQuandoShadowVazio() {
            UUID atletaId = UUID.randomUUID();
            ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;
            configurarCenarioFelizDeGeracao(atletaId, modoGeracao);
            when(plannerShadowService.aplicarShadow(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any()))
                    .thenReturn(Optional.empty());

            executarGeracaoDePlanoCalibracao(atletaId, modoGeracao);

            verify(onboardingService, never()).avaliarCalibracaoSeAplicavel(any(), any(), any(), any());
        }

        private WeekPlanSkeleton criarSkeletonCalibracao(InjuryRiskLevel risco) {
            return new WeekPlanSkeleton(
                    TrainingPhase.CALIBRATION,
                    new WeeklyLoadTarget(300.0, 270.0, 330.0, "teste"),
                    List.of(),
                    new InjuryRiskAssessment(risco, risco == InjuryRiskLevel.HIGH_RISK, "motivo teste"),
                    new ConstraintValidationResult(true, List.of()),
                    false,
                    null,
                    LocalDate.now(),
                    "escopo-teste",
                    Optional.empty());
        }

        private void executarGeracaoDePlanoCalibracao(UUID atletaId, ModoGeracaoPlano modoGeracao) {
            try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
                hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);
                planoService.gerarPlanoTreino(atletaId, modoGeracao);
            }
        }
    }

    private void configurarCenarioFelizDeGeracao(UUID atletaId, ModoGeracaoPlano modoGeracao) {
        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any())).thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));

        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);
    }

    // Helper methods to create mock objects
    private Atleta criarAtletaMock(UUID atletaId) {
        Assessoria assessoria = new Assessoria();
        assessoria.setId(tenantId);

        Atleta atleta = new Atleta();
        atleta.setId(atletaId);
        atleta.setNome("João Silva");
        atleta.setEmail("joao@teste.com");
        atleta.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SEXTA));
        atleta.setProvas(new ArrayList<>());
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setObjetivo("Teste objetivo");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAssessoria(assessoria);
        return atleta;
    }

    private PlanoMetaDados criarPlanoMetaDadosMock() {
        return PlanoMetaDados.builder()
                .id(UUID.randomUUID())
                .dataCriacao(LocalDateTime.now())
                .volumeSemanalMedio(BigDecimal.valueOf(50.0))
                .build();
    }

    private PlanoSemanalLlmDto criarPlanoSemanalLlmDto() {
        List<TreinoPlanejadoLlmDto> treinos = List.of(
                new TreinoPlanejadoLlmDto("SEGUNDA", "CONTINUO", "140-160% FCmáx", 100, 1.0, 7,
                        "Treino contínuo", "60", 10.0, "5:00-5:30/km", null),
                new TreinoPlanejadoLlmDto("TERCA", "INTERVALADO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 12.0, "4:30-5:00/km", null),
                new TreinoPlanejadoLlmDto("QUINTA", "CONTINUO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 12.0, "4:30-5:00/km", null),
                new TreinoPlanejadoLlmDto("SABADO", "LONGO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 18.0, "4:30-5:00/km", null)
        );

        return new PlanoSemanalLlmDto(
                22, 22, 50.0, 60.0, PlanoStatus.PLANEJADO.getValue(), "Teste Plano", treinos
        , List.of());
    }

    private List<TreinoPlanejadoLlmDto> criarTreinosCompletos() {
        return List.of(
                new TreinoPlanejadoLlmDto("SEGUNDA", "CONTINUO", "140-160% FCmáx", 100, 1.0, 7,
                        "Treino contínuo", "60", 10.0, "5:00-5:30/km", null),
                new TreinoPlanejadoLlmDto("TERCA", "INTERVALADO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 12.0, "4:30-5:00/km", null),
                new TreinoPlanejadoLlmDto("QUINTA", "CONTINUO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 12.0, "4:30-5:00/km", null),
                new TreinoPlanejadoLlmDto("SABADO", "LONGO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 18.0, "4:30-5:00/km", null)
        );
    }


    private List<TreinoPlanejadoLlmDto> criarTreinosRedistribuidosMock() {
        return List.of(
                new TreinoPlanejadoLlmDto("SEGUNDA", "CONTINUO", "140-160% FCmáx", 100, 1.0, 7,
                        "Treino contínuo", "60", 10.0, "5:00-5:30/km", null),
                new TreinoPlanejadoLlmDto("QUARTA", "INTERVALADO", "170-180% FCmáx", 120, 1.2, 8,
                        "Treino intervalado", "45", 12.0, "4:30-5:00/km", null)
        );
    }

    @Test
    @DisplayName("revisão injetada no prompt é a mesma gravada como consumida no plano")
    void revisaoDoPromptEhAMesmaGravadaNoPlano() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        RevisaoSemanal revisao = new RevisaoSemanal();
        revisao.setId(UUID.randomUUID());

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(weeklyReviewPromptProvider.resolverParaGeracao(eq(atletaId), eq(tenantId), any(LocalDate.class)))
                .thenReturn(Optional.of(revisao));

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));
        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then — a resolução acontece UMA vez e o mesmo objeto alimenta prompt e vínculo
            verify(weeklyReviewPromptProvider, times(1))
                    .resolverParaGeracao(eq(atletaId), eq(tenantId), any(LocalDate.class));

            ArgumentCaptor<RevisaoSemanal> capturada = ArgumentCaptor.forClass(RevisaoSemanal.class);
            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(),
                    capturada.capture(), any(), any(), any());

            assertSame(revisao, capturada.getValue());
            assertSame(revisao, resultado.getConsumedReview());
            assertEquals(ConsumedReviewOutcome.PENDING, resultado.getConsumedReviewOutcome());
        }
    }

    @Test
    @DisplayName("prompt é montado para a mesma semana em que o plano é persistido")
    void semanaDoPromptEhAMesmaDoPlanoPersistido() {
        // Given — atleta já tem plano 3 semanas à frente, então a próxima semana NÃO é a de
        // LocalDate.now().plusWeeks(1): é a do último plano + 1.
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        LocalDate semanaUltimoPlano = LocalDate.now()
                .with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))
                .plusWeeks(3);
        PlanoSemanal ultimoPlano = criarPlanoSemanalMock();
        ultimoPlano.setSemanaInicio(semanaUltimoPlano);
        LocalDate semanaEsperada = semanaUltimoPlano.plusWeeks(1);

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId))
                .thenReturn(Optional.of(ultimoPlano));
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));
        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then — a semana enviada ao prompt é a mesma persistida e a mesma usada na janela D11
            ArgumentCaptor<LocalDate> semanaPrompt = ArgumentCaptor.forClass(LocalDate.class);
            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(),
                    any(), semanaPrompt.capture(), any(), any());
            verify(weeklyReviewPromptProvider).resolverParaGeracao(atletaId, tenantId, semanaEsperada);

            assertEquals(semanaEsperada, semanaPrompt.getValue());
            assertEquals(semanaEsperada, resultado.getSemanaInicio());
        }
    }

    @Test
    @DisplayName("sem revisão consumível o prompt recebe null e o plano nasce NOT_CONSUMED")
    void semRevisaoConsumivelPromptRecebeNull() {
        // Given
        UUID atletaId = UUID.randomUUID();
        ModoGeracaoPlano modoGeracao = ModoGeracaoPlano.PROXIMA_SEMANA;

        Atleta atleta = criarAtletaMock(atletaId);
        PlanoMetaDados metaDados = criarPlanoMetaDadosMock();
        PlanoSemanalLlmDto planoDto = criarPlanoSemanalLlmDto();
        PlanoSemanal planoSalvo = criarPlanoSemanalMock();
        TreinoPlanejado treinoPlanejado = criarTreinoPlanejadoMock();

        mockMetricasAgregadasEAlertas(metaDados);

        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(planoMetadadosService.buscarOuCriarMetadados(atleta)).thenReturn(metaDados);
        when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(LocalDate.class), any(LocalDate.class))).thenReturn(Collections.emptyList());
        when(planoSemanalRepository.findTopByAtletaIdOrderBySemanaInicioDesc(atletaId)).thenReturn(Optional.empty());
        when(planoSemanalRepository.findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
                any(), any(), any())).thenReturn(Optional.empty());
        when(weeklyReviewPromptProvider.resolverParaGeracao(eq(atletaId), eq(tenantId), any(LocalDate.class)))
                .thenReturn(Optional.empty());

        when(iaService.geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(), any(), any(), any(), any()))
                .thenReturn(planoDto);
        when(planoMetadadosRepository.findByIdAndTenantId(any(), any())).thenReturn(Optional.of(metaDados));
        when(planoSemanalMapper.toEntity(planoDto)).thenReturn(planoSalvo);
        when(treinoMapper.toEntity(any(TreinoPlanejadoLlmDto.class))).thenReturn(treinoPlanejado);
        when(planoSemanalRepository.save(any(PlanoSemanal.class))).thenReturn(planoSalvo);
        when(planoMetadadosRepository.save(any(PlanoMetaDados.class))).thenReturn(metaDados);

        try (MockedStatic<Hibernate> hibernateMock = mockStatic(Hibernate.class)) {
            hibernateMock.when(() -> Hibernate.initialize(any())).thenAnswer(invocation -> null);

            // When
            PlanoSemanal resultado = planoService.gerarPlanoTreino(atletaId, modoGeracao);

            // Then
            verify(iaService).geraPlanoSemanalAvancado(eq(atleta), eq(metaDados), any(), eq(modoGeracao), any(),
                    isNull(), any(), any(), any());
            assertNull(resultado.getConsumedReview());
            assertEquals(ConsumedReviewOutcome.NOT_CONSUMED, resultado.getConsumedReviewOutcome());
            verifyNoInteractions(eventPublisher);
        }
    }

    private PlanoSemanal criarPlanoSemanalMock() {
        PlanoSemanal plano = new PlanoSemanal();
        plano.setId(UUID.randomUUID());
        plano.setSemanaInicio(LocalDate.now().plusDays(1));
        plano.setSemanaFim(LocalDate.now().plusDays(7));
        plano.setStatus(PlanoStatus.ATIVO);
        plano.setTreinosPlanejados(new ArrayList<>());
        plano.setVolumePlanejadoKm(BigDecimal.valueOf(50.0));
        plano.setVolumeAlvoKm(BigDecimal.valueOf(50.0));
        return plano;
    }

    private TreinoRealizadoOutputDto treinoRealizadoOutput(TreinoRealizado treino) {
        return new TreinoRealizadoOutputDto(
                UUID.randomUUID(),
                treino.getDataTreino(),
                treino.getDiaSemana(),
                treino.getTipoTreino(),
                null, // 5 descricao
                null, // 6 zonaAlvo
                null, // 7 duracaoMin
                null, // 8 distanciaKm
                null, // 9 ritmoAlvo
                null, // 10 paceMedia
                null, // 11 elevacaoGanhoMetros
                null, // 12 elevacaoPerdaMetros
                null, // 13 observacao
                null, // 14 fcMedia
                null, // 15 fcMax
                null, // 16 cadenciaMedia
                null, // 17 potenciaMedia
                null, // 18 velocidadeMedia
                null, // 19 percepcaoEsforco
                null, // 20 tssCalculado
                null, // 21 metodoCalculoTss
                null, // 22 intensidadeReal
                null, // 23 runningDynamics
                null, // 24 decouplingPercentual
                null, // 25 decoupling
                null, // 26 serieEficiencia
                null, // 27 feedbackAtleta
                null, // 28 qualidadeSonoNoiteAnterior
                null, // 29 nivelEstresse
                null, // 30 nivelDor
                null, // 31 nivelFadiga
                null, // 32 nivelRecuperacao
                null, // 33 fonteDados
                null, // deviceName
                null, // 34 status
                null, // 35 externalId
                null, // 36 etapasRealizadas
                null, null, null, // 37 sugestaoReclassificacao + sensacoes, feedbackRegistradoEm
                null, null, null, null, null // execução (coach-ver-treino-realizado)
        );
    }

    private TreinoPlanejado criarTreinoPlanejadoMock() {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setId(UUID.randomUUID());
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("Treino contínuo mock");
        treino.setDistanciaKm(BigDecimal.valueOf(10.0));
        treino.setDataTreino(LocalDate.now().plusDays(1));
        return treino;
    }

    private TreinoRealizado criarTreinoRealizadoComDistancia(BigDecimal distanciaKm) {
        TreinoRealizado treino = new TreinoRealizado();
        treino.setDistanciaKm(distanciaKm);
        return treino;
    }

    private PlanoSemanalOutputDto planoSemanalOutputDtoStub(double volumeRealizadoKm) {
        return PlanoSemanalOutputDto.builder()
                .id(UUID.randomUUID().toString())
                .volumeRealizadoKm(volumeRealizadoKm)
                .build();
    }

    @Nested
    @DisplayName("listarSemanasDoAtleta")
    class ListarSemanasDoAtleta {

        @Test
        @DisplayName("devolve os em andamento e depois as concluídas, pedindo só as 4 últimas concluídas")
        void devolveAndamentoMaisUltimasConcluidas() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal aberto = criarPlanoSemanalMock();
            PlanoSemanal concluido1 = criarPlanoSemanalMock();
            PlanoSemanal concluido2 = criarPlanoSemanalMock();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(aberto));
            when(planoSemanalRepository.findConcluidosPorAtleta(
                    atletaId, tenantId, org.springframework.data.domain.PageRequest.of(0, 4)))
                    .thenReturn(List.of(concluido1, concluido2));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(any(PlanoSemanal.class))).thenReturn(planoSemanalOutputDtoStub(0.0));

            List<PlanoSemanalOutputDto> resultado = planoService.listarSemanasDoAtleta(atletaId);

            assertThat(resultado).hasSize(3);
            verify(planoSemanalRepository).findConcluidosPorAtleta(
                    atletaId, tenantId, org.springframework.data.domain.PageRequest.of(0, 4));
        }

        @Test
        @DisplayName("atleta sem plano: lista vazia, sem lançar e sem mapear nada")
        void atletaSemPlanoDevolveListaVazia() {
            UUID atletaId = UUID.randomUUID();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of());
            when(planoSemanalRepository.findConcluidosPorAtleta(
                    atletaId, tenantId, org.springframework.data.domain.PageRequest.of(0, 4)))
                    .thenReturn(List.of());

            assertThat(planoService.listarSemanasDoAtleta(atletaId)).isEmpty();
            verifyNoInteractions(planoSemanalMapper);
        }

        // ===== Edição de treino aprovado (editar-treino-aprovado-planos-dialog, D2/D3) =====

        private final LocalDate hoje = LocalDate.of(2026, 11, 5);
        private final List<br.com.menthoros.backend.enums.FonteDados> canais = List.of(
                br.com.menthoros.backend.enums.FonteDados.INTERVALS_ICU, br.com.menthoros.backend.enums.FonteDados.GARMIN);

        private TreinoPlanejado treino(TreinoExecucaoStatus status, LocalDate data) {
            TreinoPlanejado t = new TreinoPlanejado();
            t.setId(UUID.randomUUID());
            t.setStatusTreino(status);
            t.setDataTreino(data);
            return t;
        }

        private PlanoSemanal plano(Atleta atleta, PlanoReviewStatus review, PlanoStatus status, TreinoPlanejado... treinos) {
            PlanoSemanal p = criarPlanoSemanalMock();
            p.setAtleta(atleta);
            p.setReviewStatus(review);
            p.setStatus(status);
            p.setTreinosPlanejados(List.of(treinos));
            when(planoSemanalMapper.toOutputDto(p)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .reviewStatus(review)
                    .treinosPlanejados(java.util.Arrays.stream(treinos)
                            .map(t -> br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto.builder()
                                    .id(t.getId()).build())
                            .toList())
                    .build());
            return p;
        }

        private Atleta atleta() {
            Atleta a = new Atleta();
            a.setId(UUID.randomUUID());
            return a;
        }

        private void semanas(Atleta atleta, List<PlanoSemanal> ativos, List<PlanoSemanal> concluidos) {
            when(planoSemanalRepository.findAtivosPorAtleta(atleta.getId(), tenantId)).thenReturn(ativos);
            when(planoSemanalRepository.findConcluidosPorAtleta(
                    atleta.getId(), tenantId, org.springframework.data.domain.PageRequest.of(0, 4)))
                    .thenReturn(concluidos);
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
        }

        private void canal(Atleta atleta, br.com.menthoros.backend.entity.IntegracaoExterna integracao) {
            when(integracaoExternaRepository.findFirstByAtletaIdAndPlataformaInAndTenantIdOrderByAtivoDescAtualizadoEmDesc(
                    atleta.getId(), canais, tenantId)).thenReturn(Optional.ofNullable(integracao));
        }

        private br.com.menthoros.backend.entity.IntegracaoExterna garmin(boolean ativo) {
            var i = new br.com.menthoros.backend.entity.IntegracaoExterna();
            i.setPlataforma(br.com.menthoros.backend.enums.FonteDados.GARMIN);
            i.setAtivo(ativo);
            i.setScopes(ativo ? "WORKOUT_IMPORT,ACTIVITY_EXPORT" : null);
            return i;
        }

        @Test
        @DisplayName("plano APROVADO em andamento: editable e editRejection por treino, editedAfterApprovalAt do treino editado")
        void aprovadoEmAndamento() {
            Atleta atleta = atleta();
            TreinoPlanejado amanha = treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(1));
            TreinoPlanejado ontem = treino(TreinoExecucaoStatus.PENDENTE, hoje.minusDays(1));
            TreinoPlanejado realizado = treino(TreinoExecucaoStatus.REALIZADO, hoje.plusDays(2));
            java.time.Instant editadoEm = java.time.Instant.parse("2026-11-04T10:00:00Z");
            amanha.setEditedAfterApprovalAt(editadoEm);
            semanas(atleta, List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                    amanha, ontem, realizado)), List.of());
            canal(atleta, null);

            var treinos = planoService.listarSemanasDoAtleta(atleta.getId()).get(0).treinosPlanejados();

            assertThat(treinos.get(0).editable()).isTrue();
            assertThat(treinos.get(0).editRejection()).isNull();
            assertThat(treinos.get(0).editedAfterApprovalAt()).isEqualTo(editadoEm);
            assertThat(treinos.get(1).editable()).isFalse();
            assertThat(treinos.get(1).editRejection()).isEqualTo("PAST_DAY");
            assertThat(treinos.get(1).editedAfterApprovalAt()).isNull();
            assertThat(treinos.get(2).editable()).isFalse();
            assertThat(treinos.get(2).editRejection()).isEqualTo("NOT_PENDING");
        }

        @Test
        @DisplayName("plano APROVADO e CONCLUIDO: sem editable/editRejection, mas com editedAfterApprovalAt")
        void aprovadoConcluido() {
            Atleta atleta = atleta();
            TreinoPlanejado editado = treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(1));
            java.time.Instant editadoEm = java.time.Instant.parse("2026-11-04T10:00:00Z");
            editado.setEditedAfterApprovalAt(editadoEm);
            semanas(atleta, List.of(), List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.CONCLUIDO, editado)));
            canal(atleta, null);

            var t = planoService.listarSemanasDoAtleta(atleta.getId()).get(0).treinosPlanejados().get(0);

            assertThat(t.editable()).isNull();
            assertThat(t.editRejection()).isNull();
            assertThat(t.editedAfterApprovalAt()).isEqualTo(editadoEm);
        }

        @Test
        @DisplayName("plano AGUARDANDO_REVISAO: nenhum campo novo no JSON do treino (omitidos, não false)")
        void emRevisaoOmiteCampos() throws Exception {
            Atleta atleta = atleta();
            TreinoPlanejado t = treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(1));
            t.setEditedAfterApprovalAt(java.time.Instant.parse("2026-11-04T10:00:00Z"));
            semanas(atleta, List.of(plano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, PlanoStatus.EM_ANDAMENTO, t)),
                    List.of());
            canal(atleta, null);

            var treino = planoService.listarSemanasDoAtleta(atleta.getId()).get(0).treinosPlanejados().get(0);
            String json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
                    .writeValueAsString(treino);

            assertThat(json).doesNotContain("editable", "editRejection", "editedAfterApprovalAt");
        }

        @Test
        @DisplayName("conexaoCanal Garmin ativa em cada plano, igual à do perfil")
        void conexaoCanalAtiva() {
            Atleta atleta = atleta();
            semanas(atleta, List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO)),
                    List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.CONCLUIDO)));
            canal(atleta, garmin(true));

            var resultado = planoService.listarSemanasDoAtleta(atleta.getId());

            assertThat(resultado).allSatisfy(p -> assertThat(p.conexaoCanal()).isEqualTo(
                    new br.com.menthoros.backend.dto.output.AtletaPerfilCoachOutputDto.ConexaoCanalDto(
                            br.com.menthoros.backend.enums.FonteDados.GARMIN, true, true, true, null, null)));
        }

        @Test
        @DisplayName("conexão revogada: conexaoCanal ativo=false e treino de hoje TODAY_ON_WATCH")
        void conexaoRevogadaComTreinoDeHoje() {
            Atleta atleta = atleta();
            semanas(atleta, List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                    treino(TreinoExecucaoStatus.PENDENTE, hoje))), List.of());
            canal(atleta, garmin(false));

            var plano = planoService.listarSemanasDoAtleta(atleta.getId()).get(0);

            assertThat(plano.conexaoCanal().ativo()).isFalse();
            assertThat(plano.treinosPlanejados().get(0).editable()).isFalse();
            assertThat(plano.treinosPlanejados().get(0).editRejection()).isEqualTo("TODAY_ON_WATCH");
        }

        @Test
        @DisplayName("sem conexão: conexaoCanal omitido e treino de hoje editável")
        void semConexao() {
            Atleta atleta = atleta();
            semanas(atleta, List.of(plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                    treino(TreinoExecucaoStatus.PENDENTE, hoje))), List.of());
            canal(atleta, null);

            var plano = planoService.listarSemanasDoAtleta(atleta.getId()).get(0);

            assertThat(plano.conexaoCanal()).isNull();
            assertThat(plano.treinosPlanejados().get(0).editable()).isTrue();
        }

        @Test
        @DisplayName("uma consulta de integração por requisição, para três semanas com quantidades diferentes de treinos")
        void umaConsultaDeIntegracaoPorRequisicao() {
            Atleta atleta = atleta();
            semanas(atleta, List.of(
                    plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(1))),
                    plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(2)),
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(3))),
                    plano(atleta, PlanoReviewStatus.APROVADO, PlanoStatus.EM_ANDAMENTO,
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(4)),
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(5)),
                            treino(TreinoExecucaoStatus.PENDENTE, hoje.plusDays(6)))), List.of());
            canal(atleta, garmin(true));

            planoService.listarSemanasDoAtleta(atleta.getId());

            verify(integracaoExternaRepository, times(1))
                    .findFirstByAtletaIdAndPlataformaInAndTenantIdOrderByAtivoDescAtualizadoEmDesc(any(), any(), any());
        }

        @Test
        @DisplayName("atleta sem plano: nenhuma consulta de integração")
        void semPlanoSemConsultaDeIntegracao() {
            Atleta atleta = atleta();
            when(planoSemanalRepository.findAtivosPorAtleta(atleta.getId(), tenantId)).thenReturn(List.of());
            when(planoSemanalRepository.findConcluidosPorAtleta(
                    atleta.getId(), tenantId, org.springframework.data.domain.PageRequest.of(0, 4)))
                    .thenReturn(List.of());

            planoService.listarSemanasDoAtleta(atleta.getId());

            verifyNoInteractions(integracaoExternaRepository);
        }
    }

    @Nested
    @DisplayName("buscarPlanoPorAtleta")
    class BuscarPlanoPorAtleta {

        @Test
        @DisplayName("1.17 — atleta recebe hoje no fuso dele: segunda 01:00 UTC em São Paulo ainda é domingo")
        void hojeNoFusoDoAtleta() {
            relogioDoAtleta = java.time.Clock.fixed(java.time.Instant.parse("2026-12-21T01:00:00Z"), java.time.ZoneOffset.UTC);
            Atleta dono = new Atleta();
            dono.setTimezone("America/Sao_Paulo");
            PlanoSemanal plano = semana(dono, java.time.LocalDate.of(2026, 12, 14));

            PlanoSemanalOutputDto resultado = atletaVe(UUID.randomUUID(), plano);

            assertThat(resultado.hoje()).isEqualTo(java.time.LocalDate.of(2026, 12, 20));
        }

        @Test
        @DisplayName("1.17 — leitura do treinador não ganha hoje")
        void treinadorSemHoje() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();
            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));
            stubSaida(plano);

            assertThat(planoService.buscarPlanoPorAtleta(atletaId, false).hoje()).isNull();
        }

        @Test
        @DisplayName("1.18 — sábado com a semana seguinte já aprovada: atleta continua na corrente")
        void sabadoFicaNaSemanaCorrente() {
            relogioDoAtleta = java.time.Clock.fixed(java.time.Instant.parse("2026-12-19T15:00:00Z"), java.time.ZoneOffset.UTC);
            Atleta dono = new Atleta();
            PlanoSemanal seguinte = semana(dono, java.time.LocalDate.of(2026, 12, 21));
            PlanoSemanal corrente = semana(dono, java.time.LocalDate.of(2026, 12, 14));
            UUID atletaId = UUID.randomUUID();
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(seguinte, corrente));
            stubSaida(corrente);

            assertThat(planoService.buscarPlanoPorAtleta(atletaId, true).id()).isEqualTo(corrente.getId().toString());
        }

        @Test
        @DisplayName("1.18 — segunda: atleta vai para a semana nova")
        void segundaVaiParaASemanaNova() {
            relogioDoAtleta = java.time.Clock.fixed(java.time.Instant.parse("2026-12-21T15:00:00Z"), java.time.ZoneOffset.UTC);
            Atleta dono = new Atleta();
            PlanoSemanal seguinte = semana(dono, java.time.LocalDate.of(2026, 12, 21));
            PlanoSemanal corrente = semana(dono, java.time.LocalDate.of(2026, 12, 14));
            UUID atletaId = UUID.randomUUID();
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(seguinte, corrente));
            stubSaida(seguinte);

            assertThat(planoService.buscarPlanoPorAtleta(atletaId, true).id()).isEqualTo(seguinte.getId().toString());
        }

        @Test
        @DisplayName("1.18 — nenhum visível contém o hoje: devolve o mais recente, como antes")
        void semSemanaDoHojeCaiNoMaisRecente() {
            relogioDoAtleta = java.time.Clock.fixed(java.time.Instant.parse("2027-01-10T15:00:00Z"), java.time.ZoneOffset.UTC);
            Atleta dono = new Atleta();
            PlanoSemanal recente = semana(dono, java.time.LocalDate.of(2026, 12, 21));
            PlanoSemanal antiga = semana(dono, java.time.LocalDate.of(2026, 12, 14));
            UUID atletaId = UUID.randomUUID();
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(recente, antiga));
            stubSaida(recente);

            assertThat(planoService.buscarPlanoPorAtleta(atletaId, true).id()).isEqualTo(recente.getId().toString());
        }

        private PlanoSemanal semana(Atleta dono, java.time.LocalDate segunda) {
            PlanoSemanal plano = criarPlanoSemanalMock();
            plano.setAtleta(dono);
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            plano.setSemanaInicio(segunda);
            plano.setSemanaFim(segunda.plusDays(6));
            return plano;
        }

        private PlanoSemanalOutputDto atletaVe(UUID atletaId, PlanoSemanal plano) {
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            stubSaida(plano);
            return planoService.buscarPlanoPorAtleta(atletaId, true);
        }

        private void stubSaida(PlanoSemanal plano) {
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .id(plano.getId().toString()).treinosPlanejados(List.of()).build());
        }

        private br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto treinoDto(UUID realizadoId) {
            return br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto.builder()
                    .id(UUID.randomUUID())
                    .treinoRealizadoId(realizadoId)
                    .build();
        }

        private br.com.menthoros.backend.entity.AnaliseWorkout analiseComBloco(UUID realizadoId) {
            var a = new br.com.menthoros.backend.entity.AnaliseWorkout();
            a.setTreinoRealizadoId(realizadoId);
            a.setStatus(br.com.menthoros.backend.enums.AnaliseStatus.COMPLETED);
            a.setAtletaComoFoi("Saiu como planejado.");
            return a;
        }

        @Test
        @DisplayName("marca analiseAtletaDisponivel só no treino com bloco do atleta pronto")
        void marcaFlagSoNoTreinoAnalisado() {
            UUID atletaId = UUID.randomUUID();
            UUID realizadoAnalisado = UUID.randomUUID();
            UUID realizadoSemAnalise = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .treinosPlanejados(List.of(
                            treinoDto(realizadoAnalisado), treinoDto(realizadoSemAnalise), treinoDto(null)))
                    .build());
            when(aiWorkoutAnalysisRepository.findByTreinoRealizadoIdInAndTenantId(
                    List.of(realizadoAnalisado, realizadoSemAnalise), tenantId))
                    .thenReturn(List.of(analiseComBloco(realizadoAnalisado)));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(true, resultado.treinosPlanejados().get(0).analiseAtletaDisponivel());
            assertEquals(false, resultado.treinosPlanejados().get(1).analiseAtletaDisponivel());
            assertEquals(false, resultado.treinosPlanejados().get(2).analiseAtletaDisponivel());
        }

        @Test
        @DisplayName("caminho do atleta não usa o contexto de edição nem expõe os campos novos")
        void naoEnriqueceComEdicao() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .treinosPlanejados(List.of(treinoDto(null)))
                    .build());

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, true);

            assertThat(resultado.conexaoCanal()).isNull();
            assertThat(resultado.treinosPlanejados().get(0).editable()).isNull();
            verifyNoInteractions(integracaoExternaRepository);
        }

        /** Plano reaberto com dois treinos: um em revisão (sexta), outro intacto. */
        private PlanoSemanal planoReabertoComTreinoEmRevisao(TreinoPlanejado emRevisao, TreinoPlanejado intacto) {
            PlanoSemanal plano = criarPlanoSemanalMock();
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
            emRevisao.setId(UUID.randomUUID());
            emRevisao.setDataTreino(java.time.LocalDate.of(2026, 7, 3));
            emRevisao.setRevisaoPendente(true);
            intacto.setId(UUID.randomUUID());
            intacto.setDataTreino(java.time.LocalDate.of(2026, 7, 1));
            plano.setTreinosPlanejados(new java.util.ArrayList<>(List.of(emRevisao, intacto)));
            return plano;
        }

        private void stubPlano(PlanoSemanal plano, TreinoPlanejado... treinos) {
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .treinosPlanejados(java.util.Arrays.stream(treinos)
                            .map(t -> br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto.builder()
                                    .id(t.getId()).build())
                            .toList())
                    .build());
        }

        @Test
        @DisplayName("D5: atleta não recebe o treino em revisão e vê o plano e o dia marcados")
        void atletaNaoRecebeTreinoEmRevisao() {
            UUID atletaId = UUID.randomUUID();
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            stubPlano(plano, emRevisao, intacto);

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, true);

            assertThat(resultado.treinosPlanejados())
                    .extracting(br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto::id)
                    .containsExactly(intacto.getId());
            assertThat(resultado.emRevisao()).isTrue();
            assertThat(resultado.diasEmRevisao()).containsExactly(java.time.LocalDate.of(2026, 7, 3));
        }

        private void stubPlanoComVolume(PlanoSemanal plano, double volume, TreinoPlanejado... treinos) {
            plano.setVolumePlanejadoKm(java.math.BigDecimal.valueOf(volume));
            plano.setVolumeAlvoKm(java.math.BigDecimal.valueOf(volume));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .volumePlanejadoKm(volume)
                    .volumeAlvoKm(volume)
                    .treinosPlanejados(java.util.Arrays.stream(treinos)
                            .map(t -> br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto.builder()
                                    .id(t.getId()).build())
                            .toList())
                    .build());
        }

        private PlanoSemanalOutputDto atletaVeOPlano(PlanoSemanal plano) {
            UUID atletaId = UUID.randomUUID();
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            return planoService.buscarPlanoPorAtleta(atletaId, true);
        }

        @Test
        @DisplayName("N7m: edição oculta de distância não aparece — o atleta vê o volume aprovado, planejado e alvo")
        void volumeDoAtletaDescontaEdicaoOculta() {
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            emRevisao.setDistanciaKm(java.math.BigDecimal.valueOf(20));
            emRevisao.setDataOrigemRevisao(java.time.LocalDate.of(2026, 7, 3));
            emRevisao.setDistanciaAprovadaKm(java.math.BigDecimal.valueOf(10));
            stubPlanoComVolume(plano, 30, emRevisao, intacto);

            PlanoSemanalOutputDto resultado = atletaVeOPlano(plano);

            assertThat(resultado.volumePlanejadoKm()).isEqualTo(20.0);
            assertThat(resultado.volumeAlvoKm()).isEqualTo(20.0);
        }

        @Test
        @DisplayName("N7c3: treino criado na reabertura (sem captura) sai inteiro do volume do atleta")
        void treinoCriadoNaRevisaoSaiDoVolume() {
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            emRevisao.setDistanciaKm(java.math.BigDecimal.valueOf(12));
            stubPlanoComVolume(plano, 30, emRevisao, intacto);

            assertThat(atletaVeOPlano(plano).volumePlanejadoKm()).isEqualTo(18.0);
        }

        @Test
        @DisplayName("N7m'': sem treino em revisão (prova substituiu o editado), o atleta vê o total atual")
        void semTreinoEmRevisaoVeOTotalAtual() {
            TreinoPlanejado intacto = new TreinoPlanejado();
            intacto.setId(UUID.randomUUID());
            PlanoSemanal plano = criarPlanoSemanalMock();
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
            plano.setTreinosPlanejados(new java.util.ArrayList<>(List.of(intacto)));
            stubPlanoComVolume(plano, 5, intacto);

            PlanoSemanalOutputDto resultado = atletaVeOPlano(plano);

            assertThat(resultado.volumePlanejadoKm()).isEqualTo(5.0);
            assertThat(resultado.volumeAlvoKm()).isEqualTo(5.0);
        }

        @Test
        @DisplayName("D2: o volume do atleta nunca fica negativo")
        void volumeDoAtletaNaoFicaNegativo() {
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            emRevisao.setDistanciaKm(java.math.BigDecimal.valueOf(40));
            stubPlanoComVolume(plano, 30, emRevisao, intacto);

            assertThat(atletaVeOPlano(plano).volumePlanejadoKm()).isEqualTo(0.0);
        }

        @Test
        @DisplayName("D2: o treinador vê os volumes atuais, sem o desconto")
        void treinadorVeOsVolumesAtuais() {
            UUID atletaId = UUID.randomUUID();
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            emRevisao.setDistanciaKm(java.math.BigDecimal.valueOf(20));
            stubPlanoComVolume(plano, 30, emRevisao, intacto);
            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertThat(resultado.volumePlanejadoKm()).isEqualTo(30.0);
        }

        @Test
        @DisplayName("D1: diasEmRevisao une o dia dos treinos omitidos e as origens guardadas no plano, sem repetir")
        void diasEmRevisaoIncluiOrigens() {
            UUID atletaId = UUID.randomUUID();
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            plano.setDiasOrigemRevisao("2026-07-01,2026-07-03");
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            stubPlano(plano, emRevisao, intacto);

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, true);

            assertThat(resultado.diasEmRevisao()).containsExactly(
                    java.time.LocalDate.of(2026, 7, 1), java.time.LocalDate.of(2026, 7, 3));
        }

        @Test
        @DisplayName("D5: plano aprovado chega ao atleta sem selo de revisão")
        void planoAprovadoSemSelo() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            TreinoPlanejado treino = new TreinoPlanejado();
            treino.setId(UUID.randomUUID());
            plano.setTreinosPlanejados(new java.util.ArrayList<>(List.of(treino)));
            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            stubPlano(plano, treino);

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, true);

            assertThat(resultado.emRevisao()).isFalse();
            assertThat(resultado.diasEmRevisao()).isEmpty();
            assertThat(resultado.treinosPlanejados()).hasSize(1);
        }

        @Test
        @DisplayName("D5: o treinador vê todos os treinos, sem os campos de revisão do atleta")
        void treinadorVeTudo() {
            UUID atletaId = UUID.randomUUID();
            TreinoPlanejado emRevisao = new TreinoPlanejado();
            TreinoPlanejado intacto = new TreinoPlanejado();
            PlanoSemanal plano = planoReabertoComTreinoEmRevisao(emRevisao, intacto);
            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));
            stubPlano(plano, emRevisao, intacto);

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertThat(resultado.treinosPlanejados()).hasSize(2);
            assertThat(resultado.emRevisao()).isFalse();
            assertThat(resultado.diasEmRevisao()).isEmpty();
        }

        @Test
        @DisplayName("kill switch desligado: todos os treinos sem flag e nenhuma consulta às análises")
        void killSwitchDesligadoTodosFalse() {
            UUID atletaId = UUID.randomUUID();
            workoutAnalysisProperties.getAthleteMessage().setEnabled(false);
            PlanoSemanal plano = criarPlanoSemanalMock();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .treinosPlanejados(List.of(treinoDto(UUID.randomUUID())))
                    .build());

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(false, resultado.treinosPlanejados().get(0).analiseAtletaDisponivel());
            org.mockito.Mockito.verifyNoInteractions(aiWorkoutAnalysisRepository);
        }

        @Test
        @DisplayName("análise FAILED ou sem bloco não liga a flag")
        void analiseSemBlocoNaoLigaFlag() {
            UUID atletaId = UUID.randomUUID();
            UUID realizadoId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            var semBloco = analiseComBloco(realizadoId);
            semBloco.setAtletaComoFoi(null);

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId)).thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    any(), any(), any(), any())).thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0).toBuilder()
                    .treinosPlanejados(List.of(treinoDto(realizadoId)))
                    .build());
            when(aiWorkoutAnalysisRepository.findByTreinoRealizadoIdInAndTenantId(List.of(realizadoId), tenantId))
                    .thenReturn(List.of(semBloco));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(false, resultado.treinosPlanejados().get(0).analiseAtletaDisponivel());
        }

        @Test
        @DisplayName("recalcula volumeRealizadoKm somando treinos reais na janela da semana, ignorando o campo persistido")
        void recalculaVolumeRealizadoSomandoTreinosDaSemana() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();
            // Campo persistido propositalmente desatualizado/congelado — deve ser ignorado.
            plano.setVolumeRealizadoKm(BigDecimal.ZERO);

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atletaId, tenantId, plano.getSemanaInicio(), plano.getSemanaFim()))
                    .thenReturn(List.of(
                            criarTreinoRealizadoComDistancia(BigDecimal.valueOf(10.0)),
                            criarTreinoRealizadoComDistancia(BigDecimal.valueOf(5.5))));
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(15.5, resultado.volumeRealizadoKm());
        }

        @Test
        @DisplayName("retorna volumeRealizadoKm zero quando nao ha treinos realizados na semana")
        void retornaZeroQuandoSemTreinosNaSemana() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atletaId, tenantId, plano.getSemanaInicio(), plano.getSemanaFim()))
                    .thenReturn(List.of());
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(99.0));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(0.0, resultado.volumeRealizadoKm());
        }

        @Test
        @DisplayName("trata distanciaKm nula como zero na soma")
        void trataDistanciaNulaComoZero() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atletaId, tenantId, plano.getSemanaInicio(), plano.getSemanaFim()))
                    .thenReturn(List.of(
                            criarTreinoRealizadoComDistancia(null),
                            criarTreinoRealizadoComDistancia(BigDecimal.valueOf(7.0))));
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(7.0, resultado.volumeRealizadoKm());
        }

        @Test
        @DisplayName("D8: treino CANCELADO não conta no volumeRealizadoKm; status null conta [achado /qa Bloco 2]")
        void treinoCanceladoNaoContaNoVolumeRealizado() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            TreinoRealizado cancelado = criarTreinoRealizadoComDistancia(BigDecimal.valueOf(10.0));
            cancelado.setStatusSincronizacao(StatusSincronizacao.CANCELADO);
            TreinoRealizado semStatus = criarTreinoRealizadoComDistancia(BigDecimal.valueOf(5.5));
            semStatus.setStatusSincronizacao(null);

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atletaId, tenantId, plano.getSemanaInicio(), plano.getSemanaFim()))
                    .thenReturn(List.of(cancelado, semStatus));
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, false);

            assertEquals(5.5, resultado.volumeRealizadoKm());
        }

        @Test
        @DisplayName("apenasAprovados=true busca o plano aprovado mais recente e recalcula o volume")
        void apenasAprovadosBuscaPlanoAprovadoMaisRecente() {
            UUID atletaId = UUID.randomUUID();
            PlanoSemanal plano = criarPlanoSemanalMock();

            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of(plano));
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    atletaId, tenantId, plano.getSemanaInicio(), plano.getSemanaFim()))
                    .thenReturn(List.of(criarTreinoRealizadoComDistancia(BigDecimal.valueOf(9.0))));
            when(planoSemanalMapper.toOutputDto(plano)).thenReturn(planoSemanalOutputDtoStub(0.0));

            PlanoSemanalOutputDto resultado = planoService.buscarPlanoPorAtleta(atletaId, true);

            assertEquals(9.0, resultado.volumeRealizadoKm());
            verify(planoSemanalRepository, never()).findAtivosPorAtleta(any(), any());
        }

        @Test
        @DisplayName("apenasAprovados=true lanca ResourceNotFoundException quando nao ha plano aprovado")
        void apenasAprovadosLancaExcecaoQuandoNaoHaPlanoAprovado() {
            UUID atletaId = UUID.randomUUID();

            when(planoSemanalRepository.findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId))
                    .thenReturn(List.of());

            assertThrows(ResourceNotFoundException.class,
                    () -> planoService.buscarPlanoPorAtleta(atletaId, true));
            verifyNoInteractions(treinoRealizadoRepository);
        }

        @Test
        @DisplayName("apenasAprovados=false lanca ResourceNotFoundException quando atleta nao tem plano")
        void apenasAprovadosFalseLancaExcecaoQuandoAtletaNaoTemPlano() {
            UUID atletaId = UUID.randomUUID();

            when(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId))
                    .thenReturn(List.of());

            assertThrows(ResourceNotFoundException.class,
                    () -> planoService.buscarPlanoPorAtleta(atletaId, false));
            verifyNoInteractions(treinoRealizadoRepository);
        }
    }
}
