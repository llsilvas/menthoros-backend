package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.AderenciasSemanalDto;
import br.com.menthoros.backend.dto.output.AtletaPerfilCoachOutputDto;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.dto.output.PmcPontoDto;
import br.com.menthoros.backend.dto.output.ProvaOutputDto;
import br.com.menthoros.backend.dto.output.RecordeDto;
import br.com.menthoros.backend.dto.output.SugestaoCoachOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.StatusSugestao;
import br.com.menthoros.backend.domain.billing.AthleteBilling;
import br.com.menthoros.backend.enums.AthleteBillingStatus;
import br.com.menthoros.backend.services.AthleteContractService;
import br.com.menthoros.backend.enums.TipoSugestao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.enums.ConfiancaInferencia;
import br.com.menthoros.backend.enums.FonteLimiarInferencia;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.mapper.ProvaMapper;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.dto.output.MelhorEsforcoDto;
import br.com.menthoros.backend.services.AtletaProgressService;
import br.com.menthoros.backend.services.CoachAttentionQueueService;
import br.com.menthoros.backend.services.IntervalsIcuConnectionService;
import br.com.menthoros.backend.services.MelhorEsforcoService;
import br.com.menthoros.backend.services.helper.ThresholdInferenceService;
import br.com.menthoros.backend.services.PlanoService;
import br.com.menthoros.backend.services.SugestaoCoachService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.ZoneId;
import java.time.Clock;
import br.com.menthoros.backend.services.helper.ApprovedWorkoutEditContext;
import br.com.menthoros.backend.services.helper.ApprovedWorkoutEditPolicy;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
@DisplayName("CoachAthleteProfileServiceImpl")
class CoachAthleteProfileServiceImplTest {

    @Mock private AtletaRepository atletaRepository;
    @Mock private AtletaProgressService atletaProgressService;
    @Mock private CoachAttentionQueueService coachAttentionQueueService;
    @Mock private SugestaoCoachService sugestaoCoachService;
    @Mock private PlanoService planoService;
    @Mock private PlanoMetadadosRepository planoMetadadosRepository;
    @Mock private PerfilOnboardingAtletaRepository perfilOnboardingAtletaRepository;
    @Mock private ProvaRepository provaRepository;
    @Mock private ProvaMapper provaMapper;
    @Mock private IntervalsIcuConnectionService intervalsIcuConnectionService;
    @Mock private ThresholdInferenceService thresholdInferenceService;
    @Mock private br.com.menthoros.backend.repository.TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private MelhorEsforcoService melhorEsforcoService;
    @Mock private AthleteContractService athleteContractService;
    @Mock private br.com.menthoros.backend.repository.IntegracaoExternaRepository integracaoExternaRepository;
    @Mock private br.com.menthoros.backend.services.GarminConnectionService garminConnectionService;
    @Mock private PostApprovalEditCoordinator postApprovalEditCoordinator;
    // Mock devolve status nulo: o TransactionTemplate só executa o callback — o isolamento real é
    // provado em CoachAthleteProfileDegradacaoIT.
    @Mock private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private SimpleMeterRegistry meterRegistry;
    private CoachAthleteProfileServiceImpl service;

    private UUID tenantId;
    private UUID atletaId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        atleta = Atleta.builder()
                .id(atletaId)
                .nome("Ana")
                .sobrenome("Silva")
                .objetivo("Correr maratona em 4h")
                .nivelExperiencia(NivelExperiencia.INTERMEDIARIO)
                .build();
        lenient().when(provaRepository.findUpcomingByAtletaIdAndTenantId(eq(atletaId), eq(tenantId), any(LocalDate.class)))
                .thenReturn(List.of());
        lenient().when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                        eq(atletaId), eq(tenantId), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of());
        lenient().when(melhorEsforcoService.buscar(eq(atletaId), eq("42d"))).thenReturn(List.of());

        meterRegistry = new SimpleMeterRegistry();
        service = new CoachAthleteProfileServiceImpl(
                atletaRepository, atletaProgressService, coachAttentionQueueService, sugestaoCoachService,
                planoService, planoMetadadosRepository, perfilOnboardingAtletaRepository, provaRepository, provaMapper, treinoRealizadoRepository,
                intervalsIcuConnectionService, thresholdInferenceService, melhorEsforcoService, meterRegistry,
                athleteContractService, transactionManager, garminConnectionService, postApprovalEditCoordinator,
                new ApprovedWorkoutEditContext(
                        new AtletaHojeResolver(Clock.fixed(Instant.parse("2026-06-17T15:00:00Z"), ZoneId.of("America/Sao_Paulo"))),
                        new ApprovedWorkoutEditPolicy(), integracaoExternaRepository));
        // Default: sem cobrança (os testes de cobrança sobrescrevem)
        lenient().when(athleteContractService.resolveBilling(eq(atletaId), any(LocalDate.class)))
                .thenReturn(java.util.Optional.empty());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("buscarPerfil")
    class BuscarPerfil {

        @Test
        @DisplayName("atleta de outro tenant → DomainNotFoundException, sub-serviços não chamados")
        void atletaDeOutroTenant() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.buscarPerfil(atletaId))
                    .isInstanceOf(DomainNotFoundException.class)
                    .hasMessageContaining("não encontrado");

            verifyNoInteractions(atletaProgressService, coachAttentionQueueService,
                    sugestaoCoachService, planoService);
        }

        @Test
        @DisplayName("happy path — retorna perfil completo com todos os blocos")
        void happyPath() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.atletaId()).isEqualTo(atletaId);
            assertThat(perfil.nomeAtleta()).isEqualTo("Ana Silva");
            assertThat(perfil.objetivo()).isEqualTo("Correr maratona em 4h");
            assertThat(perfil.nivelExperiencia()).isEqualTo("INTERMEDIARIO");
            assertThat(perfil.pmc()).hasSize(1);
            assertThat(perfil.aderenciaSemanal()).hasSize(1);
            assertThat(perfil.recordes()).hasSize(1);
            assertThat(perfil.planoVigente()).isNull();
            assertThat(perfil.realizadosRecentes()).isEmpty();
            assertThat(perfil.proximaProva()).isNull();
            assertThat(perfil.provas()).isEmpty();
            assertThat(perfil.sinaisRecentes()).isEmpty();
            assertThat(perfil.sugestoesRecentes()).isEmpty();
            assertThat(perfil.avisos()).isNull();
            assertThat(perfil.geradoEm()).isNotNull();
        }

        @Test
        @DisplayName("melhoresEsforcos — atleta conectado com dados preenche o campo (CA1)")
        void melhoresEsforcosPreenchidoQuandoAtletaConectado() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            List<MelhorEsforcoDto> esforcos = List.of(new MelhorEsforcoDto("5k", 5000.0, 1796, "5:59/km"));
            when(melhorEsforcoService.buscar(atletaId, "42d")).thenReturn(esforcos);

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.melhoresEsforcos()).isEqualTo(esforcos);
            assertThat(meterRegistry.get("melhores_esforcos_perfil_exibido_total")
                    .tag("preenchido", "true").counter().count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("melhoresEsforcos — sub-serviço falha, avisos inclui 'melhoresEsforcos', resto carrega (CA5)")
        void melhoresEsforcosFalhaNaoQuebraPerfil() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(melhorEsforcoService.buscar(atletaId, "42d"))
                    .thenThrow(new br.com.menthoros.backend.exception.IntervalsIcuApiException(
                            org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "falhou"));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.melhoresEsforcos()).isEmpty();
            assertThat(perfil.avisos()).containsExactly("melhoresEsforcos");
            assertThat(perfil.pmc()).hasSize(1);
            assertThat(meterRegistry.get("melhores_esforcos_perfil_exibido_total")
                    .tag("preenchido", "false").counter().count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("melhoresEsforcos indisponível no canal Garmin (409): lista vazia sem aviso de falha parcial")
        void melhoresEsforcosCanalGarminSemAviso() {
            stubPerfilMinimo();
            when(melhorEsforcoService.buscar(atletaId, "42d"))
                    .thenThrow(new br.com.menthoros.backend.exception.DomainConflictException(
                            "Melhores esforços indisponíveis para o canal Garmin"));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.melhoresEsforcos()).isEmpty();
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("realizadosRecentes — janela de 7 dias, mais recente primeiro, com feedback quando carimbado")
        void realizadosRecentesJanelaEOrdem() {
            stubPerfilMinimo();
            TreinoRealizado antigo = new TreinoRealizado();
            antigo.setId(UUID.randomUUID());
            antigo.setDataTreino(LocalDate.now().minusDays(3));
            antigo.setTipoTreino(TipoTreino.FACIL);
            antigo.setFonteDados(br.com.menthoros.backend.enums.FonteDados.INTERVALS_ICU);
            antigo.setDuracaoMin(java.time.Duration.ofMinutes(40));
            TreinoRealizado recente = new TreinoRealizado();
            recente.setId(UUID.randomUUID());
            recente.setDataTreino(LocalDate.now());
            recente.setTipoTreino(TipoTreino.INTERVALADO);
            recente.setFonteDados(br.com.menthoros.backend.enums.FonteDados.GARMIN);
            recente.setDeviceName("Forerunner 970");
            recente.setDuracaoMin(java.time.Duration.ofMinutes(45));
            recente.setPercepcaoEsforco(6);
            recente.setSensacoes(java.util.Set.of(br.com.menthoros.backend.enums.Sensacao.PERNAS_PESADAS));
            recente.setFeedbackAtleta("Difícil");
            recente.setFeedbackRegistradoEm(java.time.LocalDateTime.now());
            when(treinoRealizadoRepository.findByAtletaIdAndTenantIdAndDataTreinoBetween(
                    eq(atletaId), eq(tenantId), any(LocalDate.class), any(LocalDate.class)))
                    .thenReturn(List.of(antigo, recente));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.realizadosRecentes()).hasSize(2);
            assertThat(perfil.realizadosRecentes().get(0).id()).isEqualTo(recente.getId());
            assertThat(perfil.realizadosRecentes().get(0).percepcaoEsforco()).isEqualTo(6);
            assertThat(perfil.realizadosRecentes().get(0).deviceName()).isEqualTo("Forerunner 970");
            assertThat(perfil.realizadosRecentes().get(1).deviceName()).isNull();
            assertThat(perfil.realizadosRecentes().get(0).sensacoes()).containsExactly(br.com.menthoros.backend.enums.Sensacao.PERNAS_PESADAS);
            assertThat(perfil.realizadosRecentes().get(0).feedbackRegistradoEm()).isNotNull();
            assertThat(perfil.realizadosRecentes().get(1).id()).isEqualTo(antigo.getId());
            assertThat(perfil.realizadosRecentes().get(1).percepcaoEsforco()).isNull();
            assertThat(perfil.realizadosRecentes().get(1).feedbackRegistradoEm()).isNull();
        }

        @Test
        @DisplayName("proximaProva — retorna a prova futura mais próxima e preserva marcação de prova alvo")
        void proximaProvaRetornaMenorDataFuturaPreservandoAlvo() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            Prova provaDistante = new Prova();
            Prova provaMaisProxima = new Prova();
            LocalDate hoje = LocalDate.now();
            ProvaOutputDto dtoDistante = provaDto("Meia preparatória", hoje.plusDays(30), false);
            ProvaOutputDto dtoMaisProxima = provaDto("Maratona alvo", hoje.plusDays(7), true);
            when(provaRepository.findUpcomingByAtletaIdAndTenantId(eq(atletaId), eq(tenantId), any(LocalDate.class)))
                    .thenReturn(List.of(provaDistante, provaMaisProxima));
            when(provaMapper.toOutputDto(provaDistante)).thenReturn(dtoDistante);
            when(provaMapper.toOutputDto(provaMaisProxima)).thenReturn(dtoMaisProxima);

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.proximaProva()).isEqualTo(dtoMaisProxima);
            assertThat(perfil.proximaProva().nomeProva()).isEqualTo("Maratona alvo");
            assertThat(perfil.proximaProva().dataProva()).isEqualTo(hoje.plusDays(7));
            assertThat(perfil.proximaProva().provaAlvo()).isTrue();
            verify(provaRepository).findUpcomingByAtletaIdAndTenantId(eq(atletaId), eq(tenantId), any(LocalDate.class));
        }

        @Test
        @DisplayName("provas — preparatória antes da prova-alvo: lista traz as duas e proximaProva é a preparatória")
        void provasTrazPreparatoriaEAlvo() {
            stubPerfilMinimo();
            Prova preparatoria = new Prova();
            Prova alvo = new Prova();
            LocalDate hoje = LocalDate.now();
            ProvaOutputDto dtoPreparatoria = provaDto("Meia preparatória", hoje.plusDays(14), false);
            ProvaOutputDto dtoAlvo = provaDto("Maratona alvo", hoje.plusDays(60), true);
            when(provaRepository.findUpcomingByAtletaIdAndTenantId(eq(atletaId), eq(tenantId), any(LocalDate.class)))
                    .thenReturn(List.of(preparatoria, alvo));
            when(provaMapper.toOutputDto(preparatoria)).thenReturn(dtoPreparatoria);
            when(provaMapper.toOutputDto(alvo)).thenReturn(dtoAlvo);

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.provas()).containsExactly(dtoPreparatoria, dtoAlvo);
            assertThat(perfil.proximaProva()).isEqualTo(dtoPreparatoria);
        }

        @Test
        @DisplayName("nome sem sobrenome — usa apenas nome")
        void nomeSemSobrenome() {
            atleta = Atleta.builder().id(atletaId).nome("Carlos").objetivo("Correr 10k").build();
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            assertThat(service.buscarPerfil(atletaId).nomeAtleta()).isEqualTo("Carlos");
        }

        @Test
        @DisplayName("distanceSummary — km por semana e 7 dias vêm do serviço de progresso, mesma janela de 8 semanas")
        void distanceSummaryPreenchido() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            var resumo = new br.com.menthoros.backend.dto.output.DistanceSummaryDto(
                    List.of(new br.com.menthoros.backend.dto.output.DistanceSummaryDto.WeeklyDistanceDto(
                            LocalDate.of(2026, 9, 21), new java.math.BigDecimal("5.0"))),
                    new java.math.BigDecimal("5.0"), new java.math.BigDecimal("3.7"));
            when(atletaProgressService.getDistanceSummary(atletaId, 8)).thenReturn(resumo);

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.distanceSummary()).isEqualTo(resumo);
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("distanceSummary — falha vira aviso 'distanceSummary', campo ausente, resto carrega")
        void distanceSummaryFalhaNaoQuebraPerfil() {
            stubAtleta();
            stubPmc();
            stubAderencia();
            stubRecordes();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(atletaProgressService.getDistanceSummary(atletaId, 8)).thenThrow(new RuntimeException("timeout"));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.distanceSummary()).isNull();
            assertThat(perfil.avisos()).containsExactly("distanceSummary");
            assertThat(perfil.aderenciaSemanal()).hasSize(1);
        }

        @Test
        @DisplayName("sub-serviço de PMC falha — avisos inclui 'pmc', demais blocos carregam")
        void falhaParialPmc() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any()))
                    .thenThrow(new RuntimeException("timeout PMC"));
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.pmc()).isEmpty();
            assertThat(perfil.avisos()).containsExactly("pmc");
            assertThat(perfil.aderenciaSemanal()).isEmpty();
        }

        @Test
        @DisplayName("plano APROVADO — treinos da semana são populados e ordenados por dataTreino")
        void planoAprovado() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            PlanoSemanal plano = planoAprovadoComTreinos();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.of(plano));

            AtletaPerfilCoachOutputDto.PlanoVigenteDto planoVigente = service.buscarPerfil(atletaId).planoVigente();

            assertThat(planoVigente).isNotNull();
            assertThat(planoVigente.reviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
            assertThat(planoVigente.treinos()).hasSize(2);
            assertThat(planoVigente.treinos().get(0).diaSemana()).isEqualTo("SEGUNDA");
            assertThat(planoVigente.treinos().get(0).statusExecucao()).isEqualTo("PENDENTE");
        }

        @Test
        @DisplayName("plano AGUARDANDO_REVISAO — treinos são retornados para permitir edição pelo coach")
        void planoAguardandoRevisao() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.of(plano));

            AtletaPerfilCoachOutputDto.PlanoVigenteDto planoVigente = service.buscarPerfil(atletaId).planoVigente();

            assertThat(planoVigente).isNotNull();
            assertThat(planoVigente.reviewStatus()).isEqualTo(PlanoReviewStatus.AGUARDANDO_REVISAO);
            assertThat(planoVigente.treinos()).hasSize(2);
            assertThat(planoVigente.treinos().get(0).diaSemana()).isEqualTo("SEGUNDA");
        }

        @Test
        @DisplayName("treino SINCRONIZADO com conexão intervals.icu ativa — DTO carrega status e flag true")
        void treinoSincronizadoComConexaoAtiva() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId))
                    .thenReturn(Optional.of(new IntegracaoExterna()));

            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.getTreinosPlanejados().get(0).setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.of(plano));

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).statusSincronizacao()).isEqualTo("SINCRONIZADO");
            assertThat(treinos.get(0).atletaConectadoIntervalsIcu()).isTrue();
            assertThat(treinos.get(1).atletaConectadoIntervalsIcu()).isTrue();
            verify(intervalsIcuConnectionService, org.mockito.Mockito.times(1))
                    .conexaoAtiva(atletaId, tenantId);
        }

        @Test
        @DisplayName("tssPlanejado é exposto quando presente e ausente (null) quando não calculado")
        void tssPlanejadoExposto() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId))
                    .thenReturn(Optional.empty());

            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.of(planoAprovadoComTreinos()));

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).tssPlanejado()).isEqualTo(65);
            assertThat(treinos.get(1).tssPlanejado()).isNull();
        }

        @Test
        @DisplayName("sem conexão intervals.icu ativa — flag atletaConectadoIntervalsIcu é false e status default NAO_SINCRONIZADO")
        void treinoSemConexaoAtiva() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId))
                    .thenReturn(Optional.empty());

            PlanoSemanal plano = planoAprovadoComTreinos();
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId))
                    .thenReturn(Optional.of(plano));

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).statusSincronizacao()).isEqualTo("NAO_SINCRONIZADO");
            assertThat(treinos.get(0).atletaConectadoIntervalsIcu()).isFalse();
            verify(intervalsIcuConnectionService, org.mockito.Mockito.times(1))
                    .conexaoAtiva(atletaId, tenantId);
        }

        @Test
        @DisplayName("atleta só-Garmin: channelConnected true sem mudar a flag do intervals.icu nem a dos melhores esforços")
        void atletaSoGarminTemCanalConectado() {
            stubPerfilComPlano(planoAprovadoComTreinos());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());
            when(garminConnectionService.conexaoDeCanal(atletaId, tenantId))
                    .thenReturn(Optional.of(new IntegracaoExterna()));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.planoVigente().treinos())
                    .allSatisfy(t -> {
                        assertThat(t.channelConnected()).isTrue();
                        assertThat(t.atletaConectadoIntervalsIcu()).isFalse();
                    });
            assertThat(perfil.melhoresEsforcosIntegracaoConectada()).isFalse();
            verify(garminConnectionService, org.mockito.Mockito.times(1)).conexaoDeCanal(atletaId, tenantId);
        }

        @Test
        @DisplayName("resumo expõe treinoRealizadoId e ritmoAlvo; distância ausente sai nula, não 0.0")
        void resumoExpoeVinculoRitmoEDistanciaNula() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            TreinoPlanejado comVinculo = plano.getTreinosPlanejados().get(0);
            TreinoRealizado realizado = new TreinoRealizado();
            realizado.setId(UUID.randomUUID());
            comVinculo.setTreinoRealizado(realizado);
            comVinculo.setRitmoAlvo("5:30");
            plano.getTreinosPlanejados().get(1).setDistanciaKm(null);
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());
            when(garminConnectionService.conexaoDeCanal(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).treinoRealizadoId()).isEqualTo(realizado.getId());
            assertThat(treinos.get(0).ritmoAlvo()).isEqualTo("5:30");
            assertThat(treinos.get(0).distanciaKm()).isEqualTo(8.0);
            assertThat(treinos.get(1).treinoRealizadoId()).isNull();
            assertThat(treinos.get(1).ritmoAlvo()).isNull();
            assertThat(treinos.get(1).distanciaKm()).isNull();
        }

        @Test
        @DisplayName("atleta sem canal: channelConnected false")
        void atletaSemCanal() {
            stubPerfilComPlano(planoAprovadoComTreinos());
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());
            when(garminConnectionService.conexaoDeCanal(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos).allSatisfy(t -> assertThat(t.channelConnected()).isFalse());
        }

        @Test
        @DisplayName("syncInProgress reflete push em andamento por treino")
        void syncInProgressPorTreino() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.getTreinosPlanejados().get(0).setStatusSincronizacao(StatusSincronizacao.SINCRONIZANDO);
            plano.getTreinosPlanejados().get(0).setUltimaTentativaSincronizacao(java.time.LocalDateTime.now());
            plano.getTreinosPlanejados().get(1).setStatusSincronizacao(StatusSincronizacao.ERRO_PERMANENTE);
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).syncInProgress()).isTrue();
            assertThat(treinos.get(1).syncInProgress()).isFalse();
        }

        @Test
        @DisplayName("plano aprovado: editable segue a regra do PATCH no fuso do atleta e expõe editedAfterApprovalAt")
        void editableEmPlanoAprovado() {
            // hoje = 2026-06-17 em São Paulo: tp1 (16/06) é passado, tp2 (18/06) é futuro
            PlanoSemanal plano = planoAprovadoComTreinos();
            Instant editadoEm = Instant.parse("2026-06-17T12:00:00Z");
            plano.getTreinosPlanejados().get(1).setEditedAfterApprovalAt(editadoEm);
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).editable()).isFalse();
            assertThat(treinos.get(0).editRejection()).isEqualTo("PAST_DAY");
            assertThat(treinos.get(1).editable()).isTrue();
            assertThat(treinos.get(1).editRejection()).isNull();
            assertThat(treinos.get(0).editedAfterApprovalAt()).isNull();
            assertThat(treinos.get(1).editedAfterApprovalAt()).isEqualTo(editadoEm);
        }

        @Test
        @DisplayName("plano aprovado: treino de hoje de atleta com relógio não é editável; uma consulta de relógio por perfil")
        void treinoDeHojeComConexaoRevogada() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.getTreinosPlanejados().get(0).setDataTreino(LocalDate.of(2026, 6, 17));
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());
            // conexão revogada conta como relógio: a regra mora no coordinator (mesma do PATCH)
            when(postApprovalEditCoordinator.hasWatch(atletaId, tenantId)).thenReturn(true);

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).editable()).isFalse();
            assertThat(treinos.get(0).editRejection()).isEqualTo("TODAY_ON_WATCH");
            assertThat(treinos.get(1).editable()).isTrue();
            // uma consulta de relógio por perfil, independente do número de treinos
            verify(postApprovalEditCoordinator, org.mockito.Mockito.times(1)).hasWatch(atletaId, tenantId);
        }

        @Test
        @DisplayName("P3: plano em revisão: treino de prova vinculado não é editável e os demais continuam")
        void provaVinculadaEmRevisao() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.getTreinosPlanejados().get(0).setTipoTreino(TipoTreino.PROVA);
            plano.getTreinosPlanejados().get(0).setProva(new br.com.menthoros.backend.entity.Prova());
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).editable()).isFalse();
            assertThat(treinos.get(0).editRejection()).isEqualTo("PROVA_VINCULADA");
            assertThat(treinos.get(1).editable()).isTrue();

            plano.getTreinosPlanejados().get(0).setStatusTreino(TreinoExecucaoStatus.REALIZADO);
            assertThat(service.buscarPerfil(atletaId).planoVigente().treinos().get(0).editRejection())
                    .isEqualTo("NOT_PENDING");
        }

        @Test
        @DisplayName("plano em revisão: todo treino é editável, inclusive de dia passado")
        void editableEmRevisao() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos).allSatisfy(t -> {
                assertThat(t.editable()).isTrue();
                assertThat(t.editRejection()).isNull();
            });
            verifyNoInteractions(postApprovalEditCoordinator);
        }

        @Test
        @DisplayName("plano aprovado e concluído: perfil mantém o resultado da policy (sem guarda de plano concluído)")
        void editableEmPlanoAprovadoConcluido() {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.setStatus(br.com.menthoros.backend.enums.PlanoStatus.CONCLUIDO);
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).editable()).isFalse();
            assertThat(treinos.get(0).editRejection()).isEqualTo("PAST_DAY");
            assertThat(treinos.get(1).editable()).isTrue();
            assertThat(treinos.get(1).editRejection()).isNull();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = StatusSincronizacao.class,
                names = {"ERRO_VALIDACAO", "SINCRONIZADO_PARCIAL"})
        @DisplayName("syncError exposto quando a mensagem é nossa (validação e envio parcial)")
        void syncErrorExpostoEmValidacaoEParcial(StatusSincronizacao status) {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.getTreinosPlanejados().get(0).setStatusSincronizacao(status);
            plano.getTreinosPlanejados().get(0).setErroSincronizacao("Etapa sem duração");
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).syncError()).isEqualTo("Etapa sem duração");
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = StatusSincronizacao.class,
                names = {"ERRO_PERMANENTE", "ERRO_TEMPORARIO", "ERRO_AUTENTICACAO", "ERRO_LIMITE_RATE"})
        @DisplayName("syncError omitido nos demais erros (mensagem pode carregar texto bruto de exceção)")
        void syncErrorOmitidoNosDemaisErros(StatusSincronizacao status) {
            PlanoSemanal plano = planoAprovadoComTreinos();
            plano.getTreinosPlanejados().get(0).setStatusSincronizacao(status);
            plano.getTreinosPlanejados().get(0).setErroSincronizacao("Erro inesperado no push Garmin: NPE em ...");
            stubPerfilComPlano(plano);
            when(intervalsIcuConnectionService.conexaoAtiva(atletaId, tenantId)).thenReturn(Optional.empty());

            List<AtletaPerfilCoachOutputDto.TreinoPlanejadoResumoDto> treinos =
                    service.buscarPerfil(atletaId).planoVigente().treinos();

            assertThat(treinos.get(0).syncError()).isNull();
        }

        @Test
        @DisplayName("sinais do atleta retornados via getSinaisParaAtleta(atletaId, 3)")
        void sinaisDoAtleta() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            CoachAttentionItemOutputDto sinal = sinal(atletaId, MotivoAtencao.FADIGA, Severidade.ALTA);
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3))
                    .thenReturn(List.of(sinal));

            var sinais = service.buscarPerfil(atletaId).sinaisRecentes();

            assertThat(sinais).hasSize(1);
            assertThat(sinais.get(0).motivo()).isEqualTo(MotivoAtencao.FADIGA);
        }

        @Test
        @DisplayName("sugestões retornam o que o service entregar (limite aplicado no repositório)")
        void sugestoesPassthrough() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId))
                    .thenReturn(List.of(
                            sugestao(TipoSugestao.RECOVERY),
                            sugestao(TipoSugestao.RECOVERY),
                            sugestao(TipoSugestao.RECOVERY)));

            var sugestoes = service.buscarPerfil(atletaId).sugestoesRecentes();

            assertThat(sugestoes).hasSize(3);
        }

        @Test
        @DisplayName("verifica que todas as chamadas aos sub-serviços usam o atletaId correto")
        void verificaParametrosSubServicos() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());

            service.buscarPerfil(atletaId);

            verify(atletaProgressService).getHistoricoPmc(eq(atletaId), any(), any());
            verify(atletaProgressService).getAderenciaSemanal(atletaId, 8);
            verify(atletaProgressService).getRecordes(atletaId);
            verify(planoService).findPlanoVigenteRelevante(atletaId, tenantId);
            verify(coachAttentionQueueService).getSinaisParaAtleta(atletaId, 3);
            verify(sugestaoCoachService).listarPorAtleta(atletaId);
        }

        @Test
        @DisplayName("atleta sem cobrança → billingStatus e nextDueDate ausentes (CA1)")
        void semCobranca() {
            stubPerfilMinimo();

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.billingStatus()).isNull();
            assertThat(perfil.nextDueDate()).isNull();
        }

        @Test
        @DisplayName("cobrança vem do serviço de contrato: status e próximo vencimento, sem valor")
        void cobrancaDoServico() {
            stubPerfilMinimo();
            when(athleteContractService.resolveBilling(eq(atletaId), any(LocalDate.class)))
                    .thenReturn(java.util.Optional.of(
                            new AthleteBilling(AthleteBillingStatus.OVERDUE, LocalDate.now().minusDays(3))));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.billingStatus()).isEqualTo(AthleteBillingStatus.OVERDUE);
            assertThat(perfil.nextDueDate()).isEqualTo(LocalDate.now().minusDays(3));
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("falha ao resolver cobrança degrada com aviso, sem derrubar o perfil (falha parcial)")
        void cobrancaFalhaParcial() {
            stubPerfilMinimo();
            when(athleteContractService.resolveBilling(eq(atletaId), any(LocalDate.class)))
                    .thenThrow(new RuntimeException("timeout"));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.billingStatus()).isNull();
            assertThat(perfil.avisos()).contains("cobranca");
        }

        @Test
        @DisplayName("relogio vem do perfil de onboarding: marca e modelo")
        void relogioDoPerfilDeOnboarding() {
            stubPerfilMinimo();
            PerfilOnboardingAtleta onboarding = new PerfilOnboardingAtleta();
            onboarding.setDispositivoMarca(DispositivoMarca.APPLE);
            onboarding.setDispositivoModelo("Watch Ultra 2");
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(onboarding));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.relogio()).isEqualTo(
                    new AtletaPerfilCoachOutputDto.RelogioDto(DispositivoMarca.APPLE, "Watch Ultra 2"));
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("sem perfil de onboarding: relogio nulo e sem aviso")
        void relogioSemPerfil() {
            stubPerfilMinimo();
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.empty());

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.relogio()).isNull();
            assertThat(perfil.avisos()).isNull();
        }

        private void canalMaisRecente(br.com.menthoros.backend.entity.IntegracaoExterna integracao) {
            when(integracaoExternaRepository.findFirstByAtletaIdAndPlataformaInAndTenantIdOrderByAtivoDescAtualizadoEmDesc(
                    atletaId, List.of(br.com.menthoros.backend.enums.FonteDados.INTERVALS_ICU,
                            br.com.menthoros.backend.enums.FonteDados.GARMIN), tenantId))
                    .thenReturn(Optional.ofNullable(integracao));
        }

        private br.com.menthoros.backend.entity.IntegracaoExterna integracao(
                br.com.menthoros.backend.enums.FonteDados plataforma, boolean ativo, String scopes, String erro) {
            var i = new br.com.menthoros.backend.entity.IntegracaoExterna();
            i.setPlataforma(plataforma);
            i.setAtivo(ativo);
            i.setScopes(scopes);
            i.setLastSyncError(erro);
            return i;
        }

        @Test
        @DisplayName("conexaoCanal: Garmin ativo com as duas permissões")
        void conexaoCanalGarminAtivo() {
            stubPerfilMinimo();
            canalMaisRecente(integracao(br.com.menthoros.backend.enums.FonteDados.GARMIN, true,
                    "WORKOUT_IMPORT,ACTIVITY_EXPORT", null));

            var canal = service.buscarPerfil(atletaId).conexaoCanal();

            assertThat(canal).isEqualTo(new AtletaPerfilCoachOutputDto.ConexaoCanalDto(
                    br.com.menthoros.backend.enums.FonteDados.GARMIN, true, true, true, null, null));
        }

        @Test
        @DisplayName("conexaoCanal: ultimaSincronizacao vem da IntegracaoExterna")
        void conexaoCanalComUltimaSincronizacao() {
            stubPerfilMinimo();
            var garmin = integracao(br.com.menthoros.backend.enums.FonteDados.GARMIN, true,
                    "WORKOUT_IMPORT,ACTIVITY_EXPORT", null);
            java.time.Instant ultima = java.time.Instant.parse("2026-11-05T09:30:00Z");
            garmin.setUltimaSincronizacao(ultima);
            canalMaisRecente(garmin);

            assertThat(service.buscarPerfil(atletaId).conexaoCanal().ultimaSincronizacao()).isEqualTo(ultima);
        }

        @Test
        @DisplayName("conexaoCanal: Garmin revogado aparece com ativo=false e o motivo")
        void conexaoCanalGarminRevogado() {
            stubPerfilMinimo();
            canalMaisRecente(integracao(br.com.menthoros.backend.enums.FonteDados.GARMIN, false, null,
                    "Autorização revogada"));

            var canal = service.buscarPerfil(atletaId).conexaoCanal();

            assertThat(canal.ativo()).isFalse();
            assertThat(canal.workoutImport()).isFalse();
            assertThat(canal.lastSyncError()).isEqualTo("Autorização revogada");
        }

        @Test
        @DisplayName("conexaoCanal: intervals.icu deriva as permissões dos scopes do ICU")
        void conexaoCanalIntervalsIcu() {
            stubPerfilMinimo();
            canalMaisRecente(integracao(br.com.menthoros.backend.enums.FonteDados.INTERVALS_ICU, true,
                    "ACTIVITY:READ,CALENDAR:WRITE", null));

            var canal = service.buscarPerfil(atletaId).conexaoCanal();

            assertThat(canal.plataforma()).isEqualTo(br.com.menthoros.backend.enums.FonteDados.INTERVALS_ICU);
            assertThat(canal.workoutImport()).isTrue();
            assertThat(canal.activityExport()).isTrue();
        }

        @Test
        @DisplayName("conexaoCanal: atleta sem canal tem null e nenhum aviso")
        void conexaoCanalNuncaConectou() {
            stubPerfilMinimo();
            canalMaisRecente(null);

            var perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.conexaoCanal()).isNull();
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("perfil anterior à marca obrigatória (dispositivo_marca nulo): relogio nulo, modelo não vaza, sem aviso")
        void relogioComMarcaNula() {
            stubPerfilMinimo();
            PerfilOnboardingAtleta onboarding = new PerfilOnboardingAtleta();
            onboarding.setDispositivoModelo("Forerunner 265");
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(onboarding));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.relogio()).isNull();
            assertThat(perfil.avisos()).isNull();
        }

        @Test
        @DisplayName("falha ao ler o onboarding degrada com aviso \"relogio\", sem derrubar o perfil")
        void relogioFalhaParcial() {
            stubPerfilMinimo();
            when(perfilOnboardingAtletaRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenThrow(new RuntimeException("timeout"));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.relogio()).isNull();
            assertThat(perfil.avisos()).containsExactly("relogio");
        }

        private void stubPerfilMinimo() {
            stubAtleta();
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
        }
    }

    @Nested
    @DisplayName("resolverLimiareisInferidos")
    class ResolverLimiareisInferidos {

        @Test
        @DisplayName("metaDados não encontrado → limiareisInferidos null no perfil")
        void metaDadosNulo_retornaLimiareisNulo() {
            stubAtleta();
            stubServicosSecundarios();

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNull();
        }

        @Test
        @DisplayName("metaDados sem campos inferidos → limiareisInferidos null no perfil")
        void metaDadosSemCamposInferidos_retornaLimiareisNulo() {
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder().atleta(atleta).build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNull();
        }

        @Test
        @DisplayName("FC desatualizado com estimativa → fcLimiarEstimado preenchido no perfil")
        void fcDesatualizadoComEstimativa_retornaFcEstimado() {
            atleta.setFcLimiar(null);
            atleta.setDataUltimoTesteFc(null);
            when(thresholdInferenceService.isFcLimiarDesatualizado(eq(atleta), any())).thenReturn(true);
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder()
                    .atleta(atleta)
                    .fcLimiarEstimado(163)
                    .confiancaInferenciaFc(ConfiancaInferencia.ALTA)
                    .dataInferenciaLimiar(LocalDate.of(2026, 6, 20))
                    .build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNotNull();
            assertThat(perfil.limiareisInferidos().fcLimiarEstimado()).isEqualTo(163);
            assertThat(perfil.limiareisInferidos().confiancaInferenciaFc())
                    .isEqualTo(ConfiancaInferencia.ALTA);
            assertThat(perfil.limiareisInferidos().paceLimiarEstimadoFormatado()).isNull();
        }

        @Test
        @DisplayName("pace desatualizado com fonteLimiarPace PROVA_REGISTRADA → fonteLimiarEstimado reflete o valor persistido")
        void paceDesatualizadoComFonteProva_retornaFonteProvaRegistrada() {
            atleta.setPaceLimiar(null);
            atleta.setDataUltimoTestePace(null);
            when(thresholdInferenceService.isPaceLimiarDesatualizado(eq(atleta), any())).thenReturn(true);
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder()
                    .atleta(atleta)
                    .paceLimiarEstimado(new BigDecimal("4.6333"))
                    .confiancaInferenciaPace(ConfiancaInferencia.ALTA)
                    .fonteLimiarPace(FonteLimiarInferencia.PROVA_REGISTRADA)
                    .dataInferenciaLimiar(LocalDate.of(2026, 6, 20))
                    .build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNotNull();
            assertThat(perfil.limiareisInferidos().fonteLimiarEstimado())
                    .isEqualTo(FonteLimiarInferencia.PROVA_REGISTRADA);
        }

        @Test
        @DisplayName("pace desatualizado com fonteLimiarPace MEDIA_TREINOS → fonteLimiarEstimado reflete o valor persistido")
        void paceDesatualizadoComFonteQuintil_retornaFonteMediaTreinos() {
            atleta.setPaceLimiar(null);
            atleta.setDataUltimoTestePace(null);
            when(thresholdInferenceService.isPaceLimiarDesatualizado(eq(atleta), any())).thenReturn(true);
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder()
                    .atleta(atleta)
                    .paceLimiarEstimado(new BigDecimal("4.7500"))
                    .confiancaInferenciaPace(ConfiancaInferencia.MEDIA)
                    .fonteLimiarPace(FonteLimiarInferencia.MEDIA_TREINOS)
                    .dataInferenciaLimiar(LocalDate.of(2026, 6, 20))
                    .build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNotNull();
            assertThat(perfil.limiareisInferidos().fonteLimiarEstimado())
                    .isEqualTo(FonteLimiarInferencia.MEDIA_TREINOS);
        }

        @Test
        @DisplayName("fonteLimiarPace nunca calculado (null) → fonteLimiarEstimado null, campo omitido pelo NON_NULL")
        void fonteLimiarPaceNulo_retornaFonteEstimadoNulo() {
            atleta.setPaceLimiar(null);
            atleta.setDataUltimoTestePace(null);
            when(thresholdInferenceService.isPaceLimiarDesatualizado(eq(atleta), any())).thenReturn(true);
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder()
                    .atleta(atleta)
                    .paceLimiarEstimado(new BigDecimal("4.7500"))
                    .confiancaInferenciaPace(ConfiancaInferencia.MEDIA)
                    .dataInferenciaLimiar(LocalDate.of(2026, 6, 20))
                    .build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNotNull();
            assertThat(perfil.limiareisInferidos().fonteLimiarEstimado()).isNull();
        }

        @Test
        @DisplayName("ambos os limiares atualizados (< 90 dias) → limiareisInferidos null no perfil")
        void ambosAtualizados_retornaLimiareisNulo() {
            atleta.setFcLimiar(165);
            atleta.setDataUltimoTesteFc(LocalDate.now().minusDays(30));
            atleta.setPaceLimiar(new BigDecimal("5.00"));
            atleta.setDataUltimoTestePace(LocalDate.now().minusDays(30));
            stubAtleta();
            stubServicosSecundarios();
            PlanoMetaDados metaDados = PlanoMetaDados.builder()
                    .atleta(atleta)
                    .fcLimiarEstimado(163)
                    .build();
            when(planoMetadadosRepository.findLatestByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(metaDados));

            AtletaPerfilCoachOutputDto perfil = service.buscarPerfil(atletaId);

            assertThat(perfil.limiareisInferidos()).isNull();
        }

        private void stubServicosSecundarios() {
            when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
            when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
            when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
            when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.empty());
            when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
            when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
        }
    }

    private void stubAtleta() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
    }

    private void stubPmc() {
        when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any()))
                .thenReturn(List.of(new PmcPontoDto(LocalDate.now(), 50.0, 55.0, -5.0, 80, "FATIGADO")));
    }

    private void stubAderencia() {
        when(atletaProgressService.getAderenciaSemanal(atletaId, 8))
                .thenReturn(List.of(new AderenciasSemanalDto(LocalDate.of(2026, 6, 16), 5, new java.math.BigDecimal("4"), 80, 0)));
    }

    private void stubRecordes() {
        when(atletaProgressService.getRecordes(atletaId))
                .thenReturn(List.of(new RecordeDto("5k", 1500L, LocalDate.of(2026, 5, 1), UUID.randomUUID())));
    }

    private void stubPerfilComPlano(PlanoSemanal plano) {
        stubAtleta();
        when(atletaProgressService.getHistoricoPmc(eq(atletaId), any(), any())).thenReturn(List.of());
        when(atletaProgressService.getAderenciaSemanal(atletaId, 8)).thenReturn(List.of());
        when(atletaProgressService.getRecordes(atletaId)).thenReturn(List.of());
        when(coachAttentionQueueService.getSinaisParaAtleta(atletaId, 3)).thenReturn(List.of());
        when(sugestaoCoachService.listarPorAtleta(atletaId)).thenReturn(List.of());
        when(planoService.findPlanoVigenteRelevante(atletaId, tenantId)).thenReturn(Optional.of(plano));
    }

    private PlanoSemanal planoAprovadoComTreinos() {
        TreinoPlanejado tp1 = new TreinoPlanejado();
        tp1.setDataTreino(LocalDate.of(2026, 6, 16));
        tp1.setDiaSemana(DiaSemana.SEGUNDA);
        tp1.setTipoTreino(TipoTreino.FACIL);
        tp1.setDistanciaKm(BigDecimal.valueOf(8.0));
        tp1.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        tp1.setTssPlanejado(65);

        TreinoPlanejado tp2 = new TreinoPlanejado();
        tp2.setDataTreino(LocalDate.of(2026, 6, 18));
        tp2.setDiaSemana(DiaSemana.QUARTA);
        tp2.setTipoTreino(TipoTreino.CONTINUO);
        tp2.setDistanciaKm(BigDecimal.valueOf(12.0));
        tp2.setStatusTreino(TreinoExecucaoStatus.PENDENTE);

        return planoSemanalBuilder(PlanoReviewStatus.APROVADO, List.of(tp1, tp2));
    }

    private PlanoSemanal planoSemanalBuilder(PlanoReviewStatus reviewStatus, List<TreinoPlanejado> treinos) {
        PlanoSemanal plano = PlanoSemanal.builder()
                .id(UUID.randomUUID())
                .semanaInicio(LocalDate.of(2026, 6, 16))
                .semanaFim(LocalDate.of(2026, 6, 22))
                .reviewStatus(reviewStatus)
                .build();
        plano.setTreinosPlanejados(treinos);
        return plano;
    }

    private CoachAttentionItemOutputDto sinal(UUID atId, MotivoAtencao motivo, Severidade severidade) {
        return new CoachAttentionItemOutputDto(atId, "Atleta", severidade, 100, motivo,
                "Ação sugerida", Instant.now(), List.of(), null);
    }

    private SugestaoCoachOutputDto sugestao(TipoSugestao tipo) {
        return new SugestaoCoachOutputDto(UUID.randomUUID(), atletaId, "Ana", tipo,
                StatusSugestao.PENDING, "HIGH", "Recuperar", null, Instant.now(), null, null, null, null, null, false, null, 0L);
    }

    private ProvaOutputDto provaDto(String nome, LocalDate data, boolean provaAlvo) {
        return new ProvaOutputDto(
                UUID.randomUUID(),
                nome,
                data,
                null,
                null,
                null,
                provaAlvo,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                (int) ChronoUnit.DAYS.between(LocalDate.now(), data),
                false,
                null,
                true,
                null,
                null
        );
    }
}
