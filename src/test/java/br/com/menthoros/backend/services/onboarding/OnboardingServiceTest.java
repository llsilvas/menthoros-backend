package br.com.menthoros.backend.services.onboarding;

import br.com.menthoros.backend.domain.planner.CalibrationStage;

import br.com.menthoros.backend.domain.planner.InjuryRiskLevel;
import br.com.menthoros.backend.domain.planner.OnboardingContext;
import br.com.menthoros.backend.domain.planner.PlanningPolicy;
import br.com.menthoros.backend.domain.planner.ReviewMode;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.AthleteBaselineHistory;
import br.com.menthoros.backend.entity.AthleteBaselineState;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.CanalIntegracao;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.repository.AthleteBaselineHistoryRepository;
import br.com.menthoros.backend.repository.AthleteBaselineStateRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.onboarding.impl.OnboardingServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OnboardingServiceTest {

    @Mock private AtletaRepository atletaRepository;
    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private PerfilOnboardingAtletaRepository perfilOnboardingAtletaRepository;
    @Mock private AthleteBaselineStateRepository athleteBaselineStateRepository;
    @Mock private AthleteBaselineHistoryRepository athleteBaselineHistoryRepository;
    @Mock private ProvaRepository provaRepository;
    @Mock private ActivityNormalizer activityNormalizer;
    @Mock private ActivityDedupService activityDedupService;
    @Mock private BaselineCalculator baselineCalculator;
    @Mock private ConfidenceScorer confidenceScorer;
    @Mock private PlanningPolicyResolver planningPolicyResolver;
    @Mock private CalibrationService calibrationService;
    @Mock private br.com.menthoros.backend.services.AtletaProgressService atletaProgressService;
    @Mock private br.com.menthoros.backend.repository.PlanoTreinoRepository planoTreinoRepository;

    private final br.com.menthoros.backend.config.external.GarminProperties garminProperties =
            new br.com.menthoros.backend.config.external.GarminProperties();

    private OnboardingServiceImpl service;

    private UUID atletaId;
    private UUID tenantId;
    private Atleta atleta;

    @Mock private jakarta.persistence.EntityManager entityManager;

    @BeforeEach
    void setUp() {
        service = new OnboardingServiceImpl(
                org.mockito.Mockito.mock(br.com.menthoros.backend.services.helper.CadastroAtletaService.class), atletaRepository, treinoRealizadoRepository, perfilOnboardingAtletaRepository,
                athleteBaselineStateRepository, athleteBaselineHistoryRepository, provaRepository,
                activityNormalizer, activityDedupService,
                baselineCalculator, confidenceScorer, planningPolicyResolver, calibrationService,
                atletaProgressService, new br.com.menthoros.backend.services.helper.ProvaEnricher(), garminProperties,
                planoTreinoRepository, entityManager);
        atletaId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        atleta = Atleta.builder().id(atletaId).nome("João").nivelExperiencia(NivelExperiencia.INTERMEDIARIO).build();
        // escritas do onboarding exigem o próprio atleta; lenient porque nem todo teste passa por elas
        org.mockito.Mockito.lenient().when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atletaId);
    }

    @Nested
    @DisplayName("montarContexto")
    class MontarContexto {

        @Test
        @DisplayName("orquestra Normalizer -> Dedup -> BaselineCalculator -> ConfidenceScorer -> PlanningPolicyResolver")
        void orquestraFluxoCompleto() {
            TreinoRealizado treino = new TreinoRealizado();
            treino.setId(UUID.randomUUID());
            NormalizedActivity normalizada = normalizedActivity();

            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of(treino));
            when(activityNormalizer.toCanonical(treino)).thenReturn(normalizada);
            when(activityDedupService.deduplicar(List.of(normalizada), tenantId)).thenReturn(List.of(normalizada));
            when(baselineCalculator.calcular(atletaId, NivelExperiencia.INTERMEDIARIO, List.of(normalizada)))
                    .thenReturn(new BaselineResult(50, OrigemDado.MEASURED, 45, OrigemDado.MEASURED, 5, OrigemDado.MEASURED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(80, ConfidenceTier.A, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.A))
                    .thenReturn(new PlanningPolicy(ReviewMode.EXCEPTION_ONLY, 1.0, true));
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            OnboardingContext contexto = service.montarContexto(atletaId, tenantId);

            assertThat(contexto.baseline().ctlEstimado()).isEqualTo(50.0);
            assertThat(contexto.confidenceScore()).isEqualTo(0.80); // normalizado 0-100 -> 0.0-1.0
            assertThat(contexto.planningPolicy().reviewMode()).isEqualTo(ReviewMode.EXCEPTION_ONLY);
            verify(activityDedupService).deduplicar(List.of(normalizada), tenantId);
        }

        @Test
        @DisplayName("persiste AthleteBaselineState (cria quando nao existe)")
        void persisteSnapshotNovo() {
            stubFluxoMinimo();
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            service.montarContexto(atletaId, tenantId);

            ArgumentCaptor<AthleteBaselineState> captor = ArgumentCaptor.forClass(AthleteBaselineState.class);
            verify(athleteBaselineStateRepository).save(captor.capture());
            assertThat(captor.getValue().getCtlEstimado()).isEqualTo(50.0);
            assertThat(captor.getValue().getConfidenceScore()).isEqualTo(80);
            assertThat(captor.getValue().getConfidenceTier()).isEqualTo("A");
        }

        @Test
        @DisplayName("persiste AthleteBaselineState (atualiza quando ja existe — upsert)")
        void atualizaSnapshotExistente() {
            stubFluxoMinimo();
            AthleteBaselineState existente = new AthleteBaselineState();
            existente.setId(UUID.randomUUID());
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(existente));

            service.montarContexto(atletaId, tenantId);

            ArgumentCaptor<AthleteBaselineState> captor = ArgumentCaptor.forClass(AthleteBaselineState.class);
            verify(athleteBaselineStateRepository).save(captor.capture());
            assertThat(captor.getValue().getId()).isEqualTo(existente.getId()); // mesma linha, nao duplicou
        }

        @Test
        @DisplayName("grava uma linha nova em AthleteBaselineHistory a cada recalculo (nunca sobrescreve)")
        void gravaLinhaDeHistoricoACadaRecalculo() {
            stubFluxoMinimo();
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            service.montarContexto(atletaId, tenantId);
            service.montarContexto(atletaId, tenantId);

            ArgumentCaptor<AthleteBaselineHistory> captor = ArgumentCaptor.forClass(AthleteBaselineHistory.class);
            verify(athleteBaselineHistoryRepository, times(2)).save(captor.capture());
            for (AthleteBaselineHistory linha : captor.getAllValues()) {
                assertThat(linha.getAtletaId()).isEqualTo(atletaId);
                assertThat(linha.getTenantId()).isEqualTo(tenantId);
                assertThat(linha.getEvento()).isEqualTo("RECALCULO_ONBOARDING_CONTEXT");
                assertThat(linha.getCtlEstimado()).isEqualTo(50.0);
                assertThat(linha.getConfidenceScore()).isEqualTo(80);
            }
        }

        @Test
        @DisplayName("onboardingCompleto reflete o status do PerfilOnboardingAtleta quando existe")
        void onboardingCompletoReflitaPerfil() {
            stubFluxoMinimo();
            PerfilOnboardingAtleta perfil = new PerfilOnboardingAtleta();
            perfil.setStatus("COMPLETO");
            perfil.setPreenchidoPorCoach(true);
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(perfil));
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            service.montarContexto(atletaId, tenantId);

            ArgumentCaptor<ConfidenceScorerInput> captor = ArgumentCaptor.forClass(ConfidenceScorerInput.class);
            verify(confidenceScorer).calcular(captor.capture());
            assertThat(captor.getValue().onboardingCompleto()).isTrue();
            assertThat(captor.getValue().preenchidoPorCoach()).isTrue();
        }

        @Test
        @DisplayName("atleta legado sem PerfilOnboardingAtleta: onboardingCompleto=false, sem quebrar")
        void atletaLegadoSemPerfil() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            when(baselineCalculator.calcular(any(), any(), any()))
                    .thenReturn(new BaselineResult(25, OrigemDado.ESTIMATED, 25, OrigemDado.ESTIMATED, 0, OrigemDado.ESTIMATED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(0, ConfidenceTier.C, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.C))
                    .thenReturn(new PlanningPolicy(ReviewMode.MANDATORY_BLOCKING, 0.0, true));
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            OnboardingContext contexto = service.montarContexto(atletaId, tenantId);

            assertThat(contexto).isNotNull();
            assertThat(contexto.planningPolicy().reviewMode()).isEqualTo(ReviewMode.MANDATORY_BLOCKING);
        }

        @Test
        @DisplayName("lanca DomainNotFoundException quando atleta nao existe no tenant")
        void lancaExcecaoQuandoAtletaNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.montarContexto(atletaId, tenantId))
                    .isInstanceOf(DomainNotFoundException.class);
        }

        private void stubFluxoMinimo() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            when(baselineCalculator.calcular(any(), any(), any()))
                    .thenReturn(new BaselineResult(50, OrigemDado.MEASURED, 45, OrigemDado.MEASURED, 5, OrigemDado.MEASURED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(80, ConfidenceTier.A, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.A))
                    .thenReturn(new PlanningPolicy(ReviewMode.EXCEPTION_ONLY, 1.0, true));
        }

        @Test
        @DisplayName("atleta em calibracao: calibrationStage presente (derivado do determinarEstagio)")
        void calibrationStagePresenteEmCalibracao() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            when(baselineCalculator.calcular(any(), any(), any()))
                    .thenReturn(new BaselineResult(30, OrigemDado.ESTIMATED, 30, OrigemDado.ESTIMATED, 0, OrigemDado.ESTIMATED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(40, ConfidenceTier.B, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.B))
                    .thenReturn(new PlanningPolicy(ReviewMode.MANDATORY_NON_BLOCKING, 0.5, true));
            // estado ausente + tier != A -> persistir inicia a calibracao (semana 1)
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(calibrationService.determinarEstagio(1)).thenReturn(CalibrationStage.OBSERVATION);

            OnboardingContext contexto = service.montarContexto(atletaId, tenantId);

            assertThat(contexto.calibrationStage()).isEqualTo(CalibrationStage.OBSERVATION);
        }

        @Test
        @DisplayName("atleta graduado (tier A): calibrationStage nulo -> caminho normal (PMC)")
        void calibrationStageNuloQuandoGraduado() {
            stubFluxoMinimo();
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            OnboardingContext contexto = service.montarContexto(atletaId, tenantId);

            assertThat(contexto.calibrationStage()).isNull();
        }

        @Test
        @DisplayName("atleta ja graduado (linha existe, calibracaoIniciadaEm nula) que regride a tier B "
                + "NAO reinicia a calibracao — saida da calibracao e definitiva (fix-cold-start-load-model)")
        void naoReiniciaCalibracaoParaGraduadoQueRegrideDeTier() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            when(baselineCalculator.calcular(any(), any(), any()))
                    .thenReturn(new BaselineResult(35, OrigemDado.MEASURED, 35, OrigemDado.MEASURED, 0, OrigemDado.MEASURED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(40, ConfidenceTier.B, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.B))
                    .thenReturn(new PlanningPolicy(ReviewMode.MANDATORY_NON_BLOCKING, 0.5, true));
            AthleteBaselineState graduado = new AthleteBaselineState();
            graduado.setId(UUID.randomUUID()); // linha ja existe — atleta ja passou pela calibracao
            graduado.setCalibracaoIniciadaEm(null); // graduou: avaliarCalibracaoSeAplicavel zerou o campo
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(graduado));

            OnboardingContext contexto = service.montarContexto(atletaId, tenantId);

            assertThat(contexto.calibrationStage()).isNull();
            ArgumentCaptor<AthleteBaselineState> captor = ArgumentCaptor.forClass(AthleteBaselineState.class);
            verify(athleteBaselineStateRepository).save(captor.capture());
            assertThat(captor.getValue().getCalibracaoIniciadaEm()).isNull();
        }
    }

    @Nested
    @DisplayName("criarOuAtualizarProvaAlvo")
    class CriarOuAtualizarProvaAlvo {

        private Atleta atletaComAssessoria;

        @BeforeEach
        void setUpAtleta() {
            atletaComAssessoria = Atleta.builder().id(atletaId).nome("João")
                    .assessoria(Assessoria.builder().id(tenantId).build())
                    .build();
            org.mockito.Mockito.lenient().when(atletaRepository.findByIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(atletaComAssessoria));
        }

        @Test
        @DisplayName("cria nova Prova quando o atleta nao tem prova-alvo")
        void criaNovaProvaQuandoNaoHaProvaAlvo() {
            LocalDate dataProva = LocalDate.now().plusMonths(3);
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of());
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> {
                Prova p = inv.getArgument(0);
                if (p.getId() == null) p.setId(UUID.randomUUID());
                return p;
            });

            Prova resultado = service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, dataProva, TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia SP");

            assertThat(resultado.isProvaAlvo()).isTrue();
            assertThat(resultado.getDataProva()).isEqualTo(dataProva);
            assertThat(resultado.getDistancia()).isEqualTo(DistanciaProva.KM_21);
            assertThat(resultado.getNomeProva()).isEqualTo("Meia SP");
            assertThat(resultado.getAtleta()).isEqualTo(atletaComAssessoria);
            assertThat(resultado.getSemanasPreparacao()).isEqualTo(12);
            assertThat(resultado.getInicioPreparacao()).isEqualTo(dataProva.minusWeeks(12));
            assertThat(resultado.getDistanciaKm()).isEqualByComparingTo(new java.math.BigDecimal("21.1"));
            verify(provaRepository).save(any(Prova.class));
        }

        @Test
        @DisplayName("atualiza a Prova existente quando dataProva/distancia coincidem com a prova-alvo atual")
        void atualizaProvaExistenteQuandoCoincide() {
            LocalDate dataProva = LocalDate.now().plusMonths(3);
            Prova existente = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(dataProva).distancia(DistanciaProva.KM_21)
                    .provaAlvo(true).nomeProva("Nome antigo").build();
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of(existente));
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> inv.getArgument(0));

            Prova resultado = service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, dataProva, TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Nome novo");

            assertThat(resultado.getId()).isEqualTo(existente.getId());
            assertThat(resultado.getNomeProva()).isEqualTo("Nome novo");
            verify(provaRepository, times(1)).save(any(Prova.class)); // so a propria prova, nao ha outra pra desmarcar
        }

        @Test
        @DisplayName("desmarca provaAlvo de outra Prova quando dataProva/distancia mudam (unicidade, pre-mortem rodada 2)")
        void desmarcaOutraProvaAlvoQuandoMudaDataOuDistancia() {
            LocalDate dataAntiga = LocalDate.now().plusMonths(1);
            LocalDate dataNova = LocalDate.now().plusMonths(4);
            Prova provaAntiga = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(dataAntiga).distancia(DistanciaProva.KM_10)
                    .provaAlvo(true).nomeProva("Prova antiga").build();
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of(provaAntiga));
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> {
                Prova p = inv.getArgument(0);
                if (p.getId() == null) p.setId(UUID.randomUUID());
                return p;
            });

            Prova resultado = service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, dataNova, TipoProva.MARATONA, DistanciaProva.KM_42, null, "Maratona nova");

            assertThat(resultado.getId()).isNotEqualTo(provaAntiga.getId());
            assertThat(provaAntiga.isProvaAlvo()).isFalse(); // desmarcada na mesma chamada

            ArgumentCaptor<Prova> captor = ArgumentCaptor.forClass(Prova.class);
            verify(provaRepository, times(2)).save(captor.capture());
            assertThat(captor.getAllValues()).extracting(Prova::isProvaAlvo).containsExactly(true, false);
        }

        @Test
        @DisplayName("trocar a prova-alvo arquiva as temporadas abertas da alvo anterior, com o motivo da troca")
        void trocaDeAlvoArquivaTemporadaDaAnterior() {
            Prova provaAntiga = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(LocalDate.now().plusMonths(1)).distancia(DistanciaProva.KM_10)
                    .provaAlvo(true).nomeProva("Prova antiga").build();
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of(provaAntiga));
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> comId(inv.getArgument(0)));

            Prova nova = service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, LocalDate.now().plusMonths(4), TipoProva.MARATONA, DistanciaProva.KM_42, null, "Maratona");

            org.mockito.InOrder ordem = org.mockito.Mockito.inOrder(entityManager, provaRepository, planoTreinoRepository);
            ordem.verify(entityManager).refresh(provaAntiga, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            ordem.verify(provaRepository).save(provaAntiga);
            ordem.verify(planoTreinoRepository).archiveOpenSeasons(provaAntiga.getId(), tenantId, "prova-alvo substituída");
            verify(planoTreinoRepository, never()).archiveOpenSeasons(org.mockito.ArgumentMatchers.eq(nova.getId()),
                    any(), any());
        }

        @Test
        @DisplayName("reenviar a mesma prova-alvo (mesma data e distância) não arquiva nada")
        void mesmaAlvoNaoArquiva() {
            LocalDate dataProva = LocalDate.now().plusMonths(3);
            Prova existente = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(dataProva).distancia(DistanciaProva.KM_21)
                    .provaAlvo(true).nomeProva("Meia").build();
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of(existente));
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> inv.getArgument(0));

            service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, dataProva, TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia");

            org.mockito.Mockito.verifyNoInteractions(planoTreinoRepository);
        }

        @Test
        @DisplayName("primeira prova-alvo do atleta não arquiva nada")
        void primeiraAlvoNaoArquiva() {
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria)).thenReturn(List.of());
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> comId(inv.getArgument(0)));

            service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, LocalDate.now().plusMonths(3), TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia");

            org.mockito.Mockito.verifyNoInteractions(planoTreinoRepository);
        }

        @Test
        @DisplayName("dados legados com duas alvos, uma coincidente: arquiva só a que perdeu o alvo")
        void duasAlvosLegadasArquivaSoAPerdedora() {
            LocalDate dataProva = LocalDate.now().plusMonths(3);
            Prova coincidente = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(dataProva).distancia(DistanciaProva.KM_21)
                    .provaAlvo(true).nomeProva("Meia").build();
            Prova perdedora = Prova.builder()
                    .id(UUID.randomUUID()).dataProva(dataProva.minusWeeks(6)).distancia(DistanciaProva.KM_10)
                    .provaAlvo(true).nomeProva("10K").build();
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atletaComAssessoria))
                    .thenReturn(List.of(perdedora, coincidente));
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> inv.getArgument(0));

            service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, dataProva, TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia");

            verify(planoTreinoRepository).archiveOpenSeasons(perdedora.getId(), tenantId, "prova-alvo substituída");
            org.mockito.Mockito.verifyNoMoreInteractions(planoTreinoRepository);
        }

        private Prova comId(Prova p) {
            if (p.getId() == null) {
                p.setId(UUID.randomUUID());
            }
            return p;
        }

        @Test
        @DisplayName("lanca DomainNotFoundException quando atleta nao existe no tenant")
        void lancaExcecaoQuandoAtletaNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.criarOuAtualizarProvaAlvo(
                    atletaId, tenantId, LocalDate.now(), TipoProva.CORRIDA_RUA, DistanciaProva.KM_10, null, "X"))
                    .isInstanceOf(DomainNotFoundException.class);
        }

        @Test
        @DisplayName("lanca IllegalArgumentException quando campos obrigatorios sao nulos")
        void lancaExcecaoParaCamposObrigatoriosNulos() {
            assertThatThrownBy(() -> service.criarOuAtualizarProvaAlvo(
                    null, tenantId, LocalDate.now(), TipoProva.CORRIDA_RUA, DistanciaProva.KM_10, null, "X"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("salvarRascunho")
    class SalvarRascunho {

        @Test
        @DisplayName("cria novo PerfilOnboardingAtleta sem tocar Atleta")
        void criaNovoRascunhoSemTocarAtleta() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            PerfilOnboardingAtleta salvo = service.salvarRascunho(atletaId, tenantId, draftInput());

            assertThat(salvo.getObjetivo()).isEqualTo("Correr uma maratona");
            assertThat(salvo.getNivelExperiencia()).isEqualTo(NivelExperiencia.INTERMEDIARIO);
            assertThat(salvo.getDiasDisponiveis()).containsExactly(DiaSemana.SEGUNDA, DiaSemana.QUARTA);
            assertThat(salvo.getVolumeSemanalMax()).isEqualTo(40);
            assertThat(salvo.getTemLesao()).isFalse();
            verify(atletaRepository, org.mockito.Mockito.never()).save(any());
        }

        @Test
        @DisplayName("atualiza rascunho existente (upsert — nao duplica)")
        void atualizaRascunhoExistente() {
            PerfilOnboardingAtleta existente = new PerfilOnboardingAtleta();
            existente.setId(UUID.randomUUID());
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(existente));
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            PerfilOnboardingAtleta salvo = service.salvarRascunho(atletaId, tenantId, draftInput());

            assertThat(salvo.getId()).isEqualTo(existente.getId());
            assertThat(salvo.getObjetivo()).isEqualTo("Correr uma maratona");
        }

        @Test
        @DisplayName("atleta autentica como o proprio dono -> permitido")
        void atletaAcessaProprioRascunho() {
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atletaId);
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            PerfilOnboardingAtleta salvo = service.salvarRascunho(atletaId, tenantId, draftInput());

            assertThat(salvo.getObjetivo()).isEqualTo("Correr uma maratona");
        }

        @Test
        @DisplayName("atleta tenta editar rascunho de outro atleta -> AccessDeniedException")
        void atletaNaoAcessaRascunhoDeOutro() {
            UUID outroAtletaId = UUID.randomUUID();
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(outroAtletaId);

            assertThatThrownBy(() -> service.salvarRascunho(atletaId, tenantId, draftInput()))
                    .isInstanceOf(br.com.menthoros.backend.exception.AccessDeniedException.class);
            verify(perfilOnboardingAtletaRepository, org.mockito.Mockito.never()).save(any());
        }

        @Test
        @DisplayName("lanca DomainNotFoundException quando atleta nao existe no tenant")
        void lancaExcecaoQuandoAtletaNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.salvarRascunho(atletaId, tenantId, draftInput()))
                    .isInstanceOf(DomainNotFoundException.class);
        }

        @Test
        @DisplayName("aceita rascunho sem dispositivoMarca: o relogio e uma etapa tardia do formulario")
        void aceitaMarcaNula() {
            OnboardingDraftInput base = draftInput();
            OnboardingDraftInput semMarca = new OnboardingDraftInput(
                    base.objetivo(), base.nivelExperiencia(), base.diasDisponiveis(), base.volumeSemanalMax(),
                    base.temLesao(), base.descricaoLesao(), base.dataUltimaLesao(), base.historicoLesoes(),
                    base.maiorTreinoRecenteKm(), base.duracaoDisponivelMin(), base.restricoes(), base.modalidade(),
                    base.percepcaoCondicionamento(), base.preenchidoPorCoach(), base.canalIntegracao(), null,
                    base.dispositivoModelo());

            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            PerfilOnboardingAtleta salvo = service.salvarRascunho(atletaId, tenantId, semMarca);

            assertThat(salvo.getDispositivoMarca()).isNull();
        }

        @ParameterizedTest(name = "flag={0} marca={1} canal={2} -> rejeita={3}")
        @DisplayName("canal x marca x flag (D9)")
        @CsvSource({
                "true,  GARMIN, INTERVALS_ICU, true",
                "true,  GARMIN, MANUAL,        true",
                "true,  GARMIN, GARMIN,        false",
                "false, GARMIN, INTERVALS_ICU, false",
                "false, GARMIN, GARMIN,        false",
                "true,  COROS,  GARMIN,        true",
                "false, COROS,  GARMIN,        true",
                "true,  COROS,  INTERVALS_ICU, false",
                "false, COROS,  INTERVALS_ICU, false"
        })
        void validaCanalPorMarca(boolean flag, DispositivoMarca marca, CanalIntegracao canal, boolean rejeita) {
            garminProperties.setHabilitado(flag);
            OnboardingDraftInput base = draftInput();
            OnboardingDraftInput input = new OnboardingDraftInput(
                    base.objetivo(), base.nivelExperiencia(), base.diasDisponiveis(), base.volumeSemanalMax(),
                    base.temLesao(), base.descricaoLesao(), base.dataUltimaLesao(), base.historicoLesoes(),
                    base.maiorTreinoRecenteKm(), base.duracaoDisponivelMin(), base.restricoes(), base.modalidade(),
                    base.percepcaoCondicionamento(), base.preenchidoPorCoach(), canal, marca,
                    base.dispositivoModelo());

            if (rejeita) {
                assertThatThrownBy(() -> service.salvarRascunho(atletaId, tenantId, input))
                        .isInstanceOf(DomainRuleViolationException.class)
                        .hasMessageContaining("canal");
                verify(perfilOnboardingAtletaRepository, org.mockito.Mockito.never()).save(any());
            } else {
                when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
                when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                        .thenReturn(Optional.empty());
                when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

                assertThat(service.salvarRascunho(atletaId, tenantId, input).getCanalIntegracao())
                        .isEqualTo(canal);
            }
        }

        @Test
        @DisplayName("lanca IllegalArgumentException quando algum argumento e nulo")
        void lancaExcecaoParaArgumentosNulos() {
            assertThatThrownBy(() -> service.salvarRascunho(null, tenantId, draftInput()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.salvarRascunho(atletaId, null, draftInput()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.salvarRascunho(atletaId, tenantId, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("buscarRascunho")
    class BuscarRascunho {

        @Test
        @DisplayName("retorna o rascunho salvo")
        void retornaRascunhoSalvo() {
            PerfilOnboardingAtleta perfil = new PerfilOnboardingAtleta();
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(perfil));

            Optional<PerfilOnboardingAtleta> resultado = service.buscarRascunho(atletaId, tenantId, true);

            assertThat(resultado).contains(perfil);
        }

        @Test
        @DisplayName("retorna vazio quando o atleta ainda nao iniciou o onboarding")
        void retornaVazioSemRascunho() {
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThat(service.buscarRascunho(atletaId, tenantId, true)).isEmpty();
        }

        @Test
        @DisplayName("atleta tenta ler rascunho de outro atleta -> AccessDeniedException")
        void atletaNaoLeRascunhoDeOutro() {
            UUID outroAtletaId = UUID.randomUUID();
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(outroAtletaId);

            assertThatThrownBy(() -> service.buscarRascunho(atletaId, tenantId, false))
                    .isInstanceOf(br.com.menthoros.backend.exception.AccessDeniedException.class);
        }
    }

    @Nested
    @DisplayName("concluirOnboarding")
    class ConcluirOnboarding {

        @Test
        @DisplayName("migra os campos do rascunho para Atleta, marca perfil COMPLETO, cria Prova e calcula OnboardingContext")
        void migraCamposCriaProvaECalculaContexto() {
            Instant agora = Instant.now();
            atleta.setUpdatedAt(LocalDateTime.now().minusDays(2));
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(agora.minusSeconds(3600));
            stubFluxoDeConclusao(perfil);

            OnboardingConclusionResult resultado = service.concluirOnboarding(
                    atletaId, tenantId, LocalDate.now().plusMonths(3),
                    TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia SP");

            assertThat(resultado.perfil().getStatus()).isEqualTo("COMPLETO");
            assertThat(resultado.provaAlvo().isProvaAlvo()).isTrue();
            assertThat(resultado.context()).isNotNull();
            assertThat(resultado.confidenceTier()).isEqualTo(ConfidenceTier.A);
            ArgumentCaptor<Atleta> captor = ArgumentCaptor.forClass(Atleta.class);
            verify(atletaRepository).save(captor.capture());
            assertThat(captor.getValue().getObjetivo()).isEqualTo("Correr uma maratona");
            assertThat(captor.getValue().getNivelExperiencia()).isEqualTo(NivelExperiencia.INTERMEDIARIO);
            assertThat(captor.getValue().getVolumeSemanalMax()).isEqualTo(40);
        }

        /**
         * Prova alvo opcional (improve-athlete-onboarding-usability): o iniciante cujo objetivo e
         * "correr 10 km sem parar" nao tem prova para informar — e nao pode ficar preso no formulario.
         */
        @Test
        @DisplayName("sem dataProva, conclui sem criar Prova alvo e o resultado vem com provaAlvo nula")
        void concluiSemProvaQuandoDataProvaAusente() {
            atleta.setUpdatedAt(LocalDateTime.now().minusDays(2));
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            stubFluxoDeConclusaoSemProva(perfil);

            OnboardingConclusionResult resultado = service.concluirOnboarding(
                    atletaId, tenantId, null, null, null, null, null);

            assertThat(resultado.perfil().getStatus()).isEqualTo("COMPLETO");
            assertThat(resultado.provaAlvo()).isNull();
            assertThat(resultado.context()).isNotNull();
            verify(provaRepository, org.mockito.Mockito.never()).save(any(Prova.class));
            verify(atletaRepository).save(any());
        }

        @Test
        @DisplayName("dataProva sem distancia -> DomainRuleViolationException, e nada e persistido")
        void rejeitaProvaIncompleta() {
            atleta.setUpdatedAt(LocalDateTime.now().minusDays(2));
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(perfil));
            when(atletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, LocalDate.now().plusMonths(3),
                    TipoProva.CORRIDA_RUA, null, null, null))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                    .hasMessageContaining("distancia");
            verify(provaRepository, org.mockito.Mockito.never()).save(any(Prova.class));
        }

        @Test
        @DisplayName("rejeita a conclusao quando o rascunho ainda nao tem dispositivoMarca")
        void rejeitaConclusaoSemMarca() {
            atleta.setUpdatedAt(LocalDateTime.now().minusDays(2));
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setDispositivoMarca(null);
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(perfil));

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, null, null, null, null, null))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                    .hasMessageContaining("dispositivoMarca");
            verify(atletaRepository, org.mockito.Mockito.never()).save(any());
            verify(perfilOnboardingAtletaRepository, org.mockito.Mockito.never()).save(any());
        }

        @Test
        @DisplayName("a resposta do atleta prevalece sobre edição posterior, sem tocar no nível nem apagar o resto (CA16, CA17)")
        void respostaDoAtletaPrevaleceSemApagar() {
            atleta.setUpdatedAt(LocalDateTime.now());
            atleta.setNivelExperiencia(br.com.menthoros.backend.enums.NivelExperiencia.AVANCADO);
            atleta.setVolumeSemanalMax(60);
            atleta.setObjetivo("do treinador");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setObjetivo(null);
            perfil.setVolumeSemanalMax(null);
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getObjetivo()).isEqualTo("do treinador");
            assertThat(atleta.getVolumeSemanalMax()).isEqualTo(60);
            assertThat(atleta.getNivelExperiencia())
                    .isEqualTo(br.com.menthoros.backend.enums.NivelExperiencia.AVANCADO);
        }

        @Test
        @DisplayName("atleta pendente não conclui sem responder sobre lesão (CA10)")
        void pendenteSemRespostaDeLesao() {
            atleta.setRequiresOnboarding(true);
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now());
            perfil.setTemLesao(null);
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(perfil));

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, null, null, null, null, null))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                    .hasMessageContaining("lesao");
            verify(atletaRepository, org.mockito.Mockito.never()).save(any());
        }

        @Test
        @DisplayName("lanca DomainNotFoundException quando rascunho nao existe")
        void lancaExcecaoQuandoRascunhoNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, LocalDate.now().plusMonths(3),
                    TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia SP"))
                    .isInstanceOf(DomainNotFoundException.class);
        }

        @Test
        @DisplayName("atleta tenta concluir onboarding de outro atleta -> AccessDeniedException")
        void atletaNaoConcluiOnboardingDeOutro() {
            UUID outroAtletaId = UUID.randomUUID();
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(outroAtletaId);

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, LocalDate.now().plusMonths(3),
                    TipoProva.CORRIDA_RUA, DistanciaProva.KM_21, null, "Meia SP"))
                    .isInstanceOf(br.com.menthoros.backend.exception.AccessDeniedException.class);
            verify(atletaRepository, org.mockito.Mockito.never()).save(any());
        }

        private void stubFluxoDeConclusao(PerfilOnboardingAtleta perfil) {
            stubFluxoDeConclusaoSemProva(perfil);
            // criarOuAtualizarProvaAlvo
            when(provaRepository.findByAtletaAndProvaAlvoTrue(atleta)).thenReturn(List.of());
            when(provaRepository.save(any(Prova.class))).thenAnswer(inv -> {
                Prova p = inv.getArgument(0);
                if (p.getId() == null) p.setId(UUID.randomUUID());
                return p;
            });
        }

        @Test
        @DisplayName("trava a linha e só então relê o atleta, antes de copiar o rascunho (D7, D8)")
        void releComTrava() {
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            org.mockito.InOrder ordem = org.mockito.Mockito.inOrder(atletaRepository, entityManager);
            ordem.verify(atletaRepository).lockRow(atletaId, tenantId);
            ordem.verify(entityManager).refresh(atleta);
            ordem.verify(atletaRepository).save(atleta);
        }

        @Test
        @DisplayName("CA14: atleta com lesão ativa não tem a lesão sobrescrita pelo rascunho antigo, mesmo na primeira conclusão")
        void naoSobrescreveLesaoAtiva() {
            atleta.setTemLesao(true);
            atleta.setDescricaoLesao("dor no joelho");
            atleta.setHistoricoLesoes("2025-03-01 — liberada");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setTemLesao(false);
            perfil.setDescricaoLesao(null);
            perfil.setHistoricoLesoes(null);
            stubFluxoDeConclusaoSemProva(perfil);
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atletaId);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getTemLesao()).isTrue();
            assertThat(atleta.getDescricaoLesao()).isEqualTo("dor no joelho");
            assertThat(atleta.getHistoricoLesoes()).isEqualTo("2025-03-01 — liberada");
            assertThat(atleta.getObjetivo()).isEqualTo("Correr uma maratona");
        }

        @Test
        @DisplayName("CA14: perfil já COMPLETO não copia os campos de lesão, e os demais campos continuam sendo copiados")
        void perfilCompletoNaoCopiaLesao() {
            atleta.setTemLesao(false);
            atleta.setDescricaoLesao(null);
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setStatus("COMPLETO");
            perfil.setTemLesao(true);
            perfil.setDescricaoLesao("lombalgia do rascunho antigo");
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getTemLesao()).isFalse();
            assertThat(atleta.getDescricaoLesao()).isNull();
            assertThat(atleta.getVolumeSemanalMax()).isEqualTo(40);
        }

        @Test
        @DisplayName("primeira conclusão sem lesão ativa copia a lesão do rascunho")
        void primeiraConclusaoCopiaLesao() {
            atleta.setTemLesao(false);
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setTemLesao(true);
            perfil.setDescricaoLesao("canelite");
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getTemLesao()).isTrue();
            assertThat(atleta.getDescricaoLesao()).isEqualTo("canelite");
        }

        @Test
        @DisplayName("CA10: detalhe de lesão que o atleta não preencheu não apaga o histórico gravado")
        void detalheNaoPreenchidoPreservaHistorico() {
            atleta.setTemLesao(false);
            atleta.setDescricaoLesao("canelite antiga");
            atleta.setDataUltimaLesao(LocalDate.of(2025, 3, 1));
            atleta.setHistoricoLesoes("2025-03-01 — liberada");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setTemLesao(false);
            perfil.setDescricaoLesao(" ");
            perfil.setDataUltimaLesao(null);
            perfil.setHistoricoLesoes(null);
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getDescricaoLesao()).isEqualTo("canelite antiga");
            assertThat(atleta.getDataUltimaLesao()).isEqualTo(LocalDate.of(2025, 3, 1));
            assertThat(atleta.getHistoricoLesoes()).isEqualTo("2025-03-01 — liberada");
        }

        @Test
        @DisplayName("histórico informado pelo atleta se soma ao gravado, sem apagar as liberações")
        void historicoDoAtletaAcumula() {
            atleta.setTemLesao(false);
            atleta.setHistoricoLesoes("2025-03-01 — liberada");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setTemLesao(false);
            perfil.setHistoricoLesoes("torci o pé em 2023");
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getHistoricoLesoes()).isEqualTo("2025-03-01 — liberada\ntorci o pé em 2023");
        }

        @Test
        @DisplayName("objetivo em branco no rascunho não apaga o gravado")
        void objetivoEmBrancoNaoApaga() {
            atleta.setObjetivo("do treinador");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now().minusSeconds(3600));
            perfil.setObjetivo("  ");
            stubFluxoDeConclusaoSemProva(perfil);

            service.concluirOnboarding(atletaId, tenantId, null, null, null, null, null);

            assertThat(atleta.getObjetivo()).isEqualTo("do treinador");
        }

        @Test
        @DisplayName("lesão informada sem descrição não conclui (CA10)")
        void lesaoSemDescricaoNaoConclui() {
            atleta.setTemLesao(false);
            atleta.setDescricaoLesao("canelite antiga");
            PerfilOnboardingAtleta perfil = rascunhoPreenchido(Instant.now());
            perfil.setTemLesao(true);
            perfil.setDescricaoLesao(" ");
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(perfil));

            assertThatThrownBy(() -> service.concluirOnboarding(
                    atletaId, tenantId, null, null, null, null, null))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                    .hasMessageContaining("lesao");
            verify(atletaRepository, org.mockito.Mockito.never()).save(any());
        }

        /** Stubs do fluxo sem prova alvo — strict stubbing acusaria os stubs de Prova como mortos. */
        private void stubFluxoDeConclusaoSemProva(PerfilOnboardingAtleta perfil) {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(perfil));
            when(atletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(perfilOnboardingAtletaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            // montarContexto
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            when(baselineCalculator.calcular(any(), any(), any()))
                    .thenReturn(new BaselineResult(50, OrigemDado.MEASURED, 45, OrigemDado.MEASURED, 5, OrigemDado.MEASURED));
            when(confidenceScorer.calcular(any())).thenReturn(new ConfidenceScoreResult(80, ConfidenceTier.A, false));
            when(planningPolicyResolver.resolver(ConfidenceTier.A))
                    .thenReturn(new PlanningPolicy(ReviewMode.EXCEPTION_ONLY, 1.0, true));
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenAnswer(inv -> {
                AthleteBaselineState estado = new AthleteBaselineState();
                estado.setConfidenceTier(ConfidenceTier.A.name());
                return Optional.of(estado);
            });
        }

        private PerfilOnboardingAtleta rascunhoPreenchido(Instant criadoEm) {
            return rascunhoPreenchido(criadoEm, criadoEm);
        }

        private PerfilOnboardingAtleta rascunhoPreenchido(Instant criadoEm, Instant atualizadoEm) {
            PerfilOnboardingAtleta perfil = new PerfilOnboardingAtleta();
            perfil.setId(UUID.randomUUID());
            perfil.setCriadoEm(criadoEm);
            perfil.setAtualizadoEm(atualizadoEm);
            perfil.setObjetivo("Correr uma maratona");
            perfil.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
            perfil.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA));
            perfil.setVolumeSemanalMax(40);
            perfil.setTemLesao(false);
            perfil.setDispositivoMarca(DispositivoMarca.GARMIN);
            return perfil;
        }
    }

    @Nested
    @DisplayName("obterStatusCalibracao")
    class ObterStatusCalibracao {

        @Test
        @DisplayName("retorna vazio quando o atleta nao esta em calibracao")
        void retornaVazioQuandoNaoEstaEmCalibracao() {
            AthleteBaselineState estado = new AthleteBaselineState();
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(estado));

            assertThat(service.obterStatusCalibracao(atletaId, tenantId, true)).isEmpty();
        }

        @Test
        @DisplayName("retorna phase/stage/weekNumber/confidenceScore quando em calibracao")
        void retornaStatusQuandoEmCalibracao() {
            AthleteBaselineState estado = new AthleteBaselineState();
            estado.setCalibracaoIniciadaEm(LocalDate.now().minusWeeks(1).atStartOfDay(ZoneId.systemDefault()).toInstant());
            estado.setConfidenceScore(40);
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(estado));
            when(calibrationService.determinarEstagio(2)).thenReturn(CalibrationStage.CALIBRATION);

            Optional<CalibrationStatusResult> resultado = service.obterStatusCalibracao(atletaId, tenantId, true);

            assertThat(resultado).isPresent();
            assertThat(resultado.get().phase()).isEqualTo(br.com.menthoros.backend.domain.planner.TrainingPhase.CALIBRATION);
            assertThat(resultado.get().stage()).isEqualTo(CalibrationStage.CALIBRATION);
            assertThat(resultado.get().weekNumber()).isEqualTo(2);
            assertThat(resultado.get().confidenceScore()).isEqualTo(40);
        }

        @Test
        @DisplayName("atleta tenta ler status de calibracao de outro atleta -> AccessDeniedException")
        void atletaNaoLeStatusDeOutro() {
            UUID outroAtletaId = UUID.randomUUID();
            when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(outroAtletaId);

            assertThatThrownBy(() -> service.obterStatusCalibracao(atletaId, tenantId, false))
                    .isInstanceOf(br.com.menthoros.backend.exception.AccessDeniedException.class);
        }
    }

    @Nested
    @DisplayName("avaliarCalibracaoSeAplicavel")
    class AvaliarCalibracaoSeAplicavel {

        @Test
        @DisplayName("retorna vazio quando o atleta nao esta em calibracao (calibracaoIniciadaEm nulo)")
        void retornaVazioQuandoNaoEstaEmCalibracao() {
            AthleteBaselineState estado = new AthleteBaselineState();
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(estado));

            Optional<CalibrationEvaluation> resultado = service.avaliarCalibracaoSeAplicavel(
                    atletaId, tenantId, LocalDate.now(), InjuryRiskLevel.SAFE);

            assertThat(resultado).isEmpty();
            org.mockito.Mockito.verifyNoInteractions(calibrationService);
        }

        @Test
        @DisplayName("retorna vazio quando nao ha AthleteBaselineState (atleta nunca passou pelo onboarding)")
        void retornaVazioSemBaseline() {
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            Optional<CalibrationEvaluation> resultado = service.avaliarCalibracaoSeAplicavel(
                    atletaId, tenantId, LocalDate.now(), InjuryRiskLevel.SAFE);

            assertThat(resultado).isEmpty();
        }

        @Test
        @DisplayName("avalia a semana e mantem calibracaoIniciadaEm quando ainda nao elegivel para sair")
        void avaliaSemanaSemSairDaCalibracao() {
            Instant inicioCalibracao = LocalDate.now().minusWeeks(2).atStartOfDay(ZoneId.systemDefault()).toInstant();
            AthleteBaselineState estado = new AthleteBaselineState();
            estado.setCalibracaoIniciadaEm(inicioCalibracao);
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(estado));
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            CalibrationEvaluation evaluation = new CalibrationEvaluation(
                    CalibrationStage.STABILIZATION,
                    new BaselineResult(50, OrigemDado.MEASURED, 45, OrigemDado.MEASURED, 5, OrigemDado.MEASURED),
                    new ConfidenceScoreResult(40, ConfidenceTier.B, false),
                    false);
            when(calibrationService.avaliarSemana(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), any()))
                    .thenReturn(evaluation);

            Optional<CalibrationEvaluation> resultado = service.avaliarCalibracaoSeAplicavel(
                    atletaId, tenantId, LocalDate.now(), InjuryRiskLevel.SAFE);

            assertThat(resultado).contains(evaluation);
            org.mockito.Mockito.verify(athleteBaselineStateRepository, org.mockito.Mockito.never()).save(any());
            assertThat(estado.getCalibracaoIniciadaEm()).isEqualTo(inicioCalibracao);
        }

        @Test
        @DisplayName("limpa calibracaoIniciadaEm quando elegivel para sair da calibracao")
        void limpaCalibracaoQuandoElegivel() {
            Instant inicioCalibracao = LocalDate.now().minusWeeks(3).atStartOfDay(ZoneId.systemDefault()).toInstant();
            AthleteBaselineState estado = new AthleteBaselineState();
            estado.setCalibracaoIniciadaEm(inicioCalibracao);
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(estado));
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId)).thenReturn(List.of());
            when(activityDedupService.deduplicar(List.of(), tenantId)).thenReturn(List.of());
            CalibrationEvaluation evaluation = new CalibrationEvaluation(
                    CalibrationStage.STABILIZATION,
                    new BaselineResult(60, OrigemDado.MEASURED, 50, OrigemDado.MEASURED, 10, OrigemDado.MEASURED),
                    new ConfidenceScoreResult(70, ConfidenceTier.B, false),
                    true);
            when(calibrationService.avaliarSemana(any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any(), any()))
                    .thenReturn(evaluation);
            when(athleteBaselineStateRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            service.avaliarCalibracaoSeAplicavel(atletaId, tenantId, LocalDate.now(), InjuryRiskLevel.SAFE);

            ArgumentCaptor<AthleteBaselineState> captor = ArgumentCaptor.forClass(AthleteBaselineState.class);
            verify(athleteBaselineStateRepository).save(captor.capture());
            assertThat(captor.getValue().getCalibracaoIniciadaEm()).isNull();
        }

        @Test
        @DisplayName("lanca IllegalArgumentException quando algum argumento e nulo")
        void lancaExcecaoParaArgumentosNulos() {
            assertThatThrownBy(() -> service.avaliarCalibracaoSeAplicavel(null, tenantId, LocalDate.now(), InjuryRiskLevel.SAFE))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.avaliarCalibracaoSeAplicavel(atletaId, tenantId, null, InjuryRiskLevel.SAFE))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.avaliarCalibracaoSeAplicavel(atletaId, tenantId, LocalDate.now(), null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private OnboardingDraftInput draftInput() {
        return new OnboardingDraftInput(
                "Correr uma maratona",
                NivelExperiencia.INTERMEDIARIO,
                List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA),
                40,
                false,
                null,
                null,
                null,
                null,
                60,
                null,
                "CORRIDA",
                "BOA",
                false,
                CanalIntegracao.INTERVALS_ICU,
                DispositivoMarca.GARMIN,
                null
        );
    }

    private NormalizedActivity normalizedActivity() {
        return new NormalizedActivity(
                UUID.randomUUID(), "a1", atletaId, LocalDate.now(), Sport.RUNNING,
                45, 10.0, 150, 170, Duration.ofSeconds(270), null, 6,
                br.com.menthoros.backend.enums.FonteDados.GARMIN, 0.9);
    }
}
