package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.config.core.WorkoutAnalysisProperties;
import br.com.menthoros.backend.dto.output.AthleteWorkoutAnalysisOutputDto;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.AtletaDesfecho;
import br.com.menthoros.backend.enums.EstadoAnaliseAtleta;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.WorkoutAnalysisEligibility;
import br.com.menthoros.backend.services.helper.WorkoutPlanVerdictCalculator;
import br.com.menthoros.backend.enums.WorkoutPlanVerdict;
import br.com.menthoros.backend.multitenancy.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AtletaWorkoutAnalysisServiceImpl")
class AtletaWorkoutAnalysisServiceImplTest {

    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private AiWorkoutAnalysisRepository analiseRepository;

    private WorkoutAnalysisProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private AtletaWorkoutAnalysisServiceImpl service;

    private UUID tenantId;
    private UUID atletaId;
    private UUID treinoId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
        treinoId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        properties = new WorkoutAnalysisProperties();
        meterRegistry = new SimpleMeterRegistry();
        service = new AtletaWorkoutAnalysisServiceImpl(
                treinoRealizadoRepository, analiseRepository,
                new WorkoutAnalysisEligibility(properties), properties, meterRegistry,
                Clock.fixed(Instant.parse("2026-08-30T12:00:00Z"), ZoneOffset.UTC),
                new WorkoutPlanVerdictCalculator(15.0, 2));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private TreinoRealizado realizado() {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setId(treinoId);
        tr.setTenantId(tenantId);
        tr.setAtleta(Atleta.builder().id(atletaId).build());
        tr.setPercepcaoEsforco(7);
        tr.setDataTreino(LocalDate.now());
        tr.setDuracaoMin(Duration.ofMinutes(58));
        tr.setDistanciaKm(new BigDecimal("11.2"));
        when(treinoRealizadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(tr));
        return tr;
    }

    private AnaliseWorkout completa() {
        AnaliseWorkout a = new AnaliseWorkout();
        a.setId(UUID.randomUUID());
        a.setTreinoRealizadoId(treinoId);
        a.setTenantId(tenantId);
        a.setStatus(AnaliseStatus.COMPLETED);
        a.setAnalyzedAt(Instant.parse("2026-08-30T11:00:00Z"));
        a.setAtletaReconhecimento("Você segurou o ritmo.");
        a.setAtletaComoFoi("Saiu como planejado.");
        a.setAtletaEsforco("Pesou um pouco mais que o esperado.");
        a.setAtletaProximoTreino("Capriche no sono hoje.");
        return a;
    }

    @Test
    @DisplayName("COMPLETED devolve os quatro textos, os números e carimba a primeira visualização")
    void completedDevolveDto() {
        TreinoRealizado tr = realizado();
        tr.setFonteDados(br.com.menthoros.backend.enums.FonteDados.GARMIN);
        tr.setDeviceName("Forerunner 970");
        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setDuracaoMin(Duration.ofMinutes(61));
        planejado.setDistanciaKm(new BigDecimal("11.0"));
        planejado.setPercepcaoEsforcoEsperada(6);
        tr.setTreinoPlanejado(planejado);
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).isPresent();
        AthleteWorkoutAnalysisOutputDto dto = result.get();
        assertThat(dto.status()).isEqualTo(AnaliseStatus.COMPLETED);
        assertThat(dto.comoFoi()).isEqualTo("Saiu como planejado.");
        assertThat(dto.executado().duracaoMin()).isEqualTo(58L);
        assertThat(dto.executado().rpe()).isEqualTo(7);
        assertThat(dto.executado().fonteDados()).isEqualTo(br.com.menthoros.backend.enums.FonteDados.GARMIN);
        assertThat(dto.executado().deviceName()).isEqualTo("Forerunner 970");
        assertThat(dto.planejado().rpeEsperado()).isEqualTo(6);
        assertThat(dto.veredito()).isEqualTo(WorkoutPlanVerdict.DENTRO_DO_PLANO);
        assertThat(analise.getAtletaPrimeiraVisualizacaoEm()).isEqualTo(Instant.parse("2026-08-30T12:00:00Z"));
        assertThat(meterRegistry.counter("atleta_analise_visualizada_total").count()).isEqualTo(1.0);
        assertThat(meterRegistry.counter("atleta_treino_veredito_total",
                "veredito", "DENTRO_DO_PLANO", "tenant", tenantId.toString()).count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("COMPLETED sem planejado vinculado conta a métrica de veredito com tag sem_planejado")
    void completedSemPlanejadoContaMetricaComoSemVeredito() {
        realizado();
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).hasValueSatisfying(dto -> assertThat(dto.veredito()).isNull());
        assertThat(meterRegistry.counter("atleta_treino_veredito_total",
                "veredito", "sem_planejado", "tenant", tenantId.toString()).count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("assessorias distintas incrementam séries separadas da métrica (achado Codex: distribuição por assessoria)")
    void tenantsDistintosGeramSeriesSeparadasNaMetricaDeVeredito() {
        TreinoRealizado tr = realizado();
        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setDuracaoMin(Duration.ofMinutes(61));
        planejado.setDistanciaKm(new BigDecimal("11.0"));
        planejado.setPercepcaoEsforcoEsperada(6);
        tr.setTreinoPlanejado(planejado);
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        service.buscarAnalise(atletaId, treinoId);

        UUID outroTenantId = UUID.randomUUID();
        assertThat(meterRegistry.counter("atleta_treino_veredito_total",
                "veredito", "DENTRO_DO_PLANO", "tenant", tenantId.toString()).count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.counter("atleta_treino_veredito_total",
                "veredito", "DENTRO_DO_PLANO", "tenant", outroTenantId.toString()).count())
                .isEqualTo(0.0);
    }

    @Test
    @DisplayName("segunda visualização não incrementa a métrica nem regrava o carimbo")
    void segundaVisualizacaoNaoConta() {
        realizado();
        AnaliseWorkout analise = completa();
        Instant primeira = Instant.parse("2026-08-29T08:00:00Z");
        analise.setAtletaPrimeiraVisualizacaoEm(primeira);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));

        service.buscarAnalise(atletaId, treinoId);

        assertThat(analise.getAtletaPrimeiraVisualizacaoEm()).isEqualTo(primeira);
        assertThat(meterRegistry.counter("atleta_analise_visualizada_total").count()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("corrida: outra requisição carimbou primeiro (0 linhas) — métrica não conta duas vezes")
    void corridaNoCarimboNaoContaDuasVezes() {
        realizado();
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(0);

        assertThat(service.buscarAnalise(atletaId, treinoId)).isPresent();
        assertThat(meterRegistry.counter("atleta_analise_visualizada_total").count()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("elegível sem linha (janela do @Async) devolve 200 PENDING com os números")
    void elegivelSemLinhaEhPending() {
        realizado();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).isPresent();
        assertThat(result.get().status()).isEqualTo(AnaliseStatus.PENDING);
        assertThat(result.get().comoFoi()).isNull();
        assertThat(result.get().executado().duracaoMin()).isEqualTo(58L);
        assertThat(result.get().planejado()).isNull();
        assertThat(result.get().veredito()).isNull();
    }

    @Test
    @DisplayName("PENDING com planejado vinculado já devolve o veredito, antes do texto da IA")
    void pendingComPlanejadoJaTemVeredito() {
        TreinoRealizado tr = realizado();
        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setDuracaoMin(Duration.ofMinutes(45));
        planejado.setDistanciaKm(new BigDecimal("8.0"));
        planejado.setPercepcaoEsforcoEsperada(7);
        tr.setTreinoPlanejado(planejado);
        tr.setDuracaoMin(Duration.ofMinutes(30));
        tr.setDistanciaKm(new BigDecimal("8.0"));
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).hasValueSatisfying(dto -> {
            assertThat(dto.status()).isEqualTo(AnaliseStatus.PENDING);
            assertThat(dto.comoFoi()).isNull();
            assertThat(dto.veredito()).isEqualTo(WorkoutPlanVerdict.ABAIXO_DO_PLANO);
        });
    }

    private TreinoPlanejado planejadoEmRevisao(TreinoRealizado tr, boolean emRevisao) {
        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setDuracaoMin(Duration.ofMinutes(45));
        planejado.setDistanciaKm(new BigDecimal("30.0"));
        planejado.setPercepcaoEsforcoEsperada(7);
        planejado.setRevisaoPendente(emRevisao);
        tr.setTreinoPlanejado(planejado);
        return planejado;
    }

    @Test
    @DisplayName("N7l: PENDING com planejado em revisão não traz comparação nem veredito e avisa")
    void pendingComPlanejadoEmRevisaoOmiteAPrescricao() {
        TreinoRealizado tr = realizado();
        planejadoEmRevisao(tr, true);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).hasValueSatisfying(dto -> {
            assertThat(dto.planejado()).isNull();
            assertThat(dto.veredito()).isNull();
            assertThat(dto.prescricaoEmRevisao()).isTrue();
            assertThat(dto.executado().duracaoMin()).isEqualTo(58L);
        });
    }

    @Test
    @DisplayName("N7l: COMPLETED com planejado em revisão não traz comparação nem veredito e avisa")
    void completedComPlanejadoEmRevisaoOmiteAPrescricao() {
        TreinoRealizado tr = realizado();
        planejadoEmRevisao(tr, true);
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).hasValueSatisfying(dto -> {
            assertThat(dto.status()).isEqualTo(AnaliseStatus.COMPLETED);
            assertThat(dto.planejado()).isNull();
            assertThat(dto.veredito()).isNull();
            assertThat(dto.prescricaoEmRevisao()).isTrue();
        });
    }

    @Test
    @DisplayName("N7l: sem marcador a comparação e o veredito voltam e o aviso não aparece")
    void semMarcadorAComparacaoVolta() {
        TreinoRealizado tr = realizado();
        planejadoEmRevisao(tr, false);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        Optional<AthleteWorkoutAnalysisOutputDto> result = service.buscarAnalise(atletaId, treinoId);

        assertThat(result).hasValueSatisfying(dto -> {
            assertThat(dto.planejado()).isNotNull();
            assertThat(dto.veredito()).isNotNull();
            assertThat(dto.prescricaoEmRevisao()).isNull();
        });
    }

    @Test
    @DisplayName("linha PENDING devolve 200 PENDING")
    void linhaPendingEhPending() {
        realizado();
        AnaliseWorkout pendente = new AnaliseWorkout();
        pendente.setStatus(AnaliseStatus.PENDING);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(pendente));

        assertThat(service.buscarAnalise(atletaId, treinoId))
                .hasValueSatisfying(dto -> assertThat(dto.status()).isEqualTo(AnaliseStatus.PENDING));
    }

    // ===== Estados públicos (fix-analysis-block-reason, 1.4-1.9, 2.2, 2.7) =====
    // Antes: sem RPE e fora da janela davam 204. A Q3 decidiu estado em vez do vazio.

    @Test
    @DisplayName("sem RPE dentro da janela: AGUARDANDO_RELATO, sem status")
    void semRpeAguardandoRelato() {
        realizado().setPercepcaoEsforco(null);

        AthleteWorkoutAnalysisOutputDto dto = service.buscarAnalise(atletaId, treinoId).orElseThrow();

        assertThat(dto.estado()).isEqualTo(EstadoAnaliseAtleta.AGUARDANDO_RELATO);
        assertThat(dto.status()).isNull();
        assertThat(dto.comoFoi()).isNull();
        assertThat(dto.executado()).isNotNull();
    }

    @Test
    @DisplayName("relato fora da janela sem análise: SEM_ANALISE, nunca PENDING (N6)")
    void relatoForaDaJanelaSemAnalise() {
        realizado().setDataTreino(LocalDate.now().minusDays(31));

        AthleteWorkoutAnalysisOutputDto dto = service.buscarAnalise(atletaId, treinoId).orElseThrow();

        assertThat(dto.estado()).isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
        assertThat(dto.status()).isNull();
    }

    @Test
    @DisplayName("PENDING presa fora da janela: SEM_ANALISE, não em análise (2.7)")
    void pendingForaDaJanelaSemAnalise() {
        realizado().setDataTreino(LocalDate.now().minusDays(31));
        AnaliseWorkout pendente = new AnaliseWorkout();
        pendente.setStatus(AnaliseStatus.PENDING);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(pendente));

        assertThat(service.buscarAnalise(atletaId, treinoId).orElseThrow().estado())
                .isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
    }

    @Test
    @DisplayName("sem RPE fora da janela: SEM_ANALISE, nunca AGUARDANDO_RELATO (N8)")
    void semRpeForaDaJanelaSemAnalise() {
        TreinoRealizado tr = realizado();
        tr.setPercepcaoEsforco(null);
        tr.setDataTreino(LocalDate.now().minusDays(31));

        assertThat(service.buscarAnalise(atletaId, treinoId).orElseThrow().estado())
                .isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
    }

    @Test
    @DisplayName("análise pronta com 31 dias segue visível (N7, Q11)")
    void analiseProntaForaDaJanelaVisivel() {
        realizado().setDataTreino(LocalDate.now().minusDays(31));
        AnaliseWorkout analise = completa();
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        AthleteWorkoutAnalysisOutputDto dto = service.buscarAnalise(atletaId, treinoId).orElseThrow();

        assertThat(dto.status()).isEqualTo(AnaliseStatus.COMPLETED);
        assertThat(dto.estado()).isNull();
        assertThat(dto.comoFoi()).isEqualTo("Saiu como planejado.");
    }

    @ParameterizedTest(name = "desfecho {0} na janela: SEM_ANALISE")
    @EnumSource(value = AtletaDesfecho.class, names = {"BLOQUEADO", "VAZIO", "FALHA"})
    @DisplayName("bloqueado, vazio e falha gravados: SEM_ANALISE (A6)")
    void desfechoSemBlocoSemAnalise(AtletaDesfecho desfecho) {
        realizado();
        AnaliseWorkout semBloco = completa();
        semBloco.setAtletaComoFoi(null);
        semBloco.setAtletaDesfecho(desfecho);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(semBloco));

        AthleteWorkoutAnalysisOutputDto dto = service.buscarAnalise(atletaId, treinoId).orElseThrow();

        assertThat(dto.estado()).isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
        assertThat(dto.status()).isNull();
        assertThat(meterRegistry.counter("atleta_analise_visualizada_total").count()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("FAILED com desfecho gravado: SEM_ANALISE (A6)")
    void failedComDesfechoSemAnalise() {
        realizado();
        AnaliseWorkout falha = new AnaliseWorkout();
        falha.setStatus(AnaliseStatus.FAILED);
        falha.setAtletaDesfecho(AtletaDesfecho.FALHA);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(falha));

        assertThat(service.buscarAnalise(atletaId, treinoId).orElseThrow().estado())
                .isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
    }

    @Test
    @DisplayName("bloqueada pelo classificador: o JSON não carrega o motivo interno (A9, N4)")
    void bloqueadaNaoVazaMotivo() throws Exception {
        realizado();
        AnaliseWorkout bloqueada = completa();
        bloqueada.setAtletaComoFoi(null);
        bloqueada.setAtletaDesfecho(AtletaDesfecho.BLOQUEADO);
        bloqueada.setAtletaBloqueadoMotivo("PRESCRICAO_CLASSIFICADOR");
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(bloqueada));

        AthleteWorkoutAnalysisOutputDto dto = service.buscarAnalise(atletaId, treinoId).orElseThrow();
        String json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(dto);

        assertThat(json).doesNotContain("PRESCRICAO_CLASSIFICADOR").doesNotContain("BLOQUEADO").doesNotContain("FALHA");
        assertThat(json).contains("SEM_ANALISE");
    }

    @Test
    @DisplayName("translation_failed com bloco completo mostra o bloco (N3)")
    void traducaoFalhaComBlocoMostra() {
        realizado();
        AnaliseWorkout analise = completa();
        analise.setTranslationFailed(true);
        analise.setAtletaDesfecho(AtletaDesfecho.PUBLICADO);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(analise));
        when(analiseRepository.marcarPrimeiraVisualizacao(eq(analise.getId()), any())).thenReturn(1);

        assertThat(service.buscarAnalise(atletaId, treinoId).orElseThrow().comoFoi()).isEqualTo("Saiu como planejado.");
    }

    @Test
    @DisplayName("kill switch desligado: 204 mesmo com análise bloqueada gravada (N5)")
    void killSwitchDesligadoBloqueadaEh204() {
        realizado();
        properties.getAthleteMessage().setEnabled(false);

        assertThat(service.buscarAnalise(atletaId, treinoId)).isEmpty();
    }

    @Test
    @DisplayName("religado o switch, a bloqueada gravada no período desligado vira SEM_ANALISE (N5)")
    void switchReligadoLeDesfechoGravado() {
        realizado();
        AnaliseWorkout bloqueada = completa();
        bloqueada.setAtletaComoFoi(null);
        bloqueada.setAtletaDesfecho(AtletaDesfecho.BLOQUEADO);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(bloqueada));
        properties.getAthleteMessage().setEnabled(true);

        assertThat(service.buscarAnalise(atletaId, treinoId).orElseThrow().estado())
                .isEqualTo(EstadoAnaliseAtleta.SEM_ANALISE);
    }

    @Test
    @DisplayName("FAILED anterior à change (desfecho nulo): 204, como hoje (N2)")
    void failedEh204() {
        realizado();
        AnaliseWorkout falha = new AnaliseWorkout();
        falha.setStatus(AnaliseStatus.FAILED);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(falha));

        assertThat(service.buscarAnalise(atletaId, treinoId)).isEmpty();
    }

    @Test
    @DisplayName("COMPLETED sem bloco anterior à change (desfecho nulo): 204, como hoje (N2)")
    void blocoNuloEh204() {
        realizado();
        AnaliseWorkout semBloco = completa();
        semBloco.setAtletaComoFoi(null);
        when(analiseRepository.findByTreinoRealizadoIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.of(semBloco));

        assertThat(service.buscarAnalise(atletaId, treinoId)).isEmpty();
        assertThat(meterRegistry.counter("atleta_analise_visualizada_total").count()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("kill switch desligado: 204 para qualquer realizado")
    void killSwitchDesligadoEh204() {
        realizado();
        properties.getAthleteMessage().setEnabled(false);
        // Sem stub de análise de propósito: com o switch desligado o serviço nem consulta.

        assertThat(service.buscarAnalise(atletaId, treinoId)).isEmpty();
    }

    @Test
    @DisplayName("realizado de outro atleta do mesmo tenant: 404")
    void outroAtletaEh404() {
        TreinoRealizado deOutro = realizado();
        deOutro.setAtleta(Atleta.builder().id(UUID.randomUUID()).build());

        assertThatThrownBy(() -> service.buscarAnalise(atletaId, treinoId))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    @DisplayName("outro tenant (repo não encontra): 404")
    void outroTenantEh404() {
        when(treinoRealizadoRepository.findByIdAndTenantId(treinoId, tenantId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.buscarAnalise(atletaId, treinoId))
                .isInstanceOf(DomainNotFoundException.class);
    }
}
