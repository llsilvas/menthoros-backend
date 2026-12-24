package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.llm.AnaliseWorkoutRawDto;
import br.com.menthoros.backend.dto.llm.AthleteMessageDto;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.AtletaDesfecho;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PrimaryAnalysisCause;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.events.TreinoRegistradoEvent;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.routing.ModelRouter;
import br.com.menthoros.backend.routing.TaskComplexity;
import br.com.menthoros.backend.services.AthleteMessageClassifier;
import br.com.menthoros.backend.services.AthleteMessageGenerator;
import br.com.menthoros.backend.services.WorkoutAnalysisTranslator;
import br.com.menthoros.backend.util.Utils;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.converter.StructuredOutputConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@code WorkoutAnalysisListener} com PostgreSQL e transação real (fix-analysis-block-reason, 2.5 e
 * 2.9). O LLM é simulado: o que está sob teste é a persistência, a concorrência e o momento da
 * contagem do teto (depois do commit), que Mockito não prova.
 */
@DisplayName("WorkoutAnalysisListener com transação real: concorrência e teto de custo")
class WorkoutAnalysisListenerIT extends AbstractIntegrationTest {

    private static final Duration ESPERA_MAXIMA = Duration.ofSeconds(20);

    @Autowired private WorkoutAnalysisListener listener;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private TreinoRealizadoRepository treinoRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MeterRegistry meterRegistry;

    @MockitoSpyBean private AiWorkoutAnalysisRepository analiseRepository;
    @MockitoBean private ModelRouter modelRouter;
    @MockitoBean private WorkoutAnalysisTranslator translator;
    @MockitoBean private AthleteMessageGenerator athleteMessageGenerator;
    @MockitoBean private AthleteMessageClassifier athleteMessageClassifier;

    private Assessoria assessoria;
    private Atleta atleta;
    private ChatClient.CallResponseSpec callSpec;

    @BeforeEach
    void seed() {
        assessoria = new Assessoria();
        assessoria.setNome("Assessoria Listener IT");
        assessoria.setDominio("listener-it-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);
        atleta = novoAtleta(assessoria);

        AnaliseWorkoutRawDto raw = new AnaliseWorkoutRawDto("summary", "interpretation",
                PrimaryAnalysisCause.NORMAL, "recommendation", null, 8, "rationale");
        ChatClient sonnet = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        callSpec = mock(ChatClient.CallResponseSpec.class);
        when(modelRouter.route(TaskComplexity.COMPLEX)).thenReturn(sonnet);
        when(sonnet.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(nullable(String.class))).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.entity(any(StructuredOutputConverter.class))).thenReturn(raw);
        when(translator.translate(any())).thenAnswer(inv -> inv.getArgument(0));
        when(athleteMessageGenerator.gerar(anyString(), any())).thenReturn(Optional.of(blocoValido()));
        when(athleteMessageClassifier.mandaMudarPlano(any())).thenReturn(false);
    }

    @Test
    @DisplayName("2.5: dois eventos do mesmo treino em paralelo deixam uma linha COMPLETED, sem FAILED por cima")
    void eventosConcorrentesDoMesmoTreino() throws Exception {
        TreinoRealizado treino = novoTreino(atleta);
        segurarLlmAteDoisEmVoo();

        listener.onTreinoRegistrado(new TreinoRegistradoEvent(treino.getId(), assessoria.getId()));
        listener.onTreinoRegistrado(new TreinoRegistradoEvent(treino.getId(), assessoria.getId()));

        AnaliseWorkout analise = esperarConcluida(treino);
        Thread.sleep(1_000); // a perdedora termina depois; dá tempo de ela deixar estrago, se fosse deixar
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM tb_analise_workout WHERE treino_realizado_id = ?", Integer.class, treino.getId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM tb_analise_workout WHERE treino_realizado_id = ?", String.class, treino.getId()))
                .isEqualTo("COMPLETED");
        assertThat(analise.getAtletaDesfecho()).isEqualTo(AtletaDesfecho.PUBLICADO);
    }

    @Test
    @DisplayName("2.9: a contagem do teto roda depois do commit, e erro SQL real nela não desfaz a análise")
    void contagemDepoisDoCommitEErroNaoDesfaz() throws Exception {
        TreinoRealizado treino = novoTreino(atleta);
        AtomicReference<String> statusVistoDeFora = new AtomicReference<>();
        AtomicReference<Throwable> erroNaContagem = new AtomicReference<>();
        doAnswer(inv -> {
            // Conexão própria do pool, não a vinculada à thread do listener: só vê o que foi commitado.
            statusVistoDeFora.set(CompletableFuture.supplyAsync(() -> jdbc.queryForObject(
                    "SELECT status FROM tb_analise_workout WHERE treino_realizado_id = ?",
                    String.class, treino.getId())).get(10, TimeUnit.SECONDS));
            try {
                jdbc.queryForObject("SELECT 1/0", Integer.class);
            } catch (RuntimeException e) {
                erroNaContagem.set(e);
                throw e;
            }
            return 0L;
        }).when(analiseRepository).contarAnalisesDoAtletaNoPeriodo(eq(assessoria.getId()), eq(atleta.getId()), any(), any());

        listener.onTreinoRegistrado(new TreinoRegistradoEvent(treino.getId(), assessoria.getId()));
        esperarConcluida(treino);
        esperar(() -> erroNaContagem.get() != null);

        assertThat(statusVistoDeFora.get()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject(
                "SELECT atleta_como_foi FROM tb_analise_workout WHERE treino_realizado_id = ?", String.class, treino.getId()))
                .isEqualTo(blocoValido().howItWent());

        TreinoRealizado outro = novoTreino(atleta);
        listener.onTreinoRegistrado(new TreinoRegistradoEvent(outro.getId(), assessoria.getId()));
        assertThat(esperarConcluida(outro).getStatus()).isEqualTo(AnaliseStatus.COMPLETED);
    }

    @Test
    @DisplayName("N10: 26 no mês e duas em paralelo — o alerta sai ao menos uma vez")
    void alertaConcorrenteNaFronteira() throws Exception {
        for (int i = 0; i < 26; i++) {
            inserirAnaliseConcluida(novoTreino(atleta), Instant.now());
        }
        double antes = alertas();
        TreinoRealizado a = novoTreino(atleta);
        TreinoRealizado b = novoTreino(atleta);
        segurarLlmAteDoisEmVoo();

        listener.onTreinoRegistrado(new TreinoRegistradoEvent(a.getId(), assessoria.getId()));
        listener.onTreinoRegistrado(new TreinoRegistradoEvent(b.getId(), assessoria.getId()));
        esperarConcluida(a);
        esperarConcluida(b);

        esperar(() -> alertas() - antes >= 1.0);
        assertThat(alertas() - antes).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    @DisplayName("2.9: a contagem soma só o atleta e o tenant, com analyzed_at nos limites do mês")
    void contagemRespeitaAtletaTenantEMes() {
        WorkoutAnalysisListener.LimitesDoMes mes = WorkoutAnalysisListener.limitesDoMes(Instant.parse("2026-12-15T12:00:00Z"));
        inserirAnaliseConcluida(novoTreino(atleta), Instant.parse("2026-12-10T12:00:00Z"));
        inserirAnaliseConcluida(novoTreino(atleta), Instant.parse("2026-11-30T12:00:00Z"));
        inserirAnaliseConcluida(novoTreino(novoAtleta(assessoria)), Instant.parse("2026-12-10T12:00:00Z"));
        Assessoria outra = new Assessoria();
        outra.setNome("Outra Listener IT");
        outra.setDominio("listener-it-outra-" + UUID.randomUUID());
        outra.setPlano(PlanoAssessoria.BASIC);
        outra = assessoriaRepository.save(outra);
        inserirAnaliseConcluida(novoTreino(novoAtleta(outra)), Instant.parse("2026-12-10T12:00:00Z"));

        assertThat(analiseRepository.contarAnalisesDoAtletaNoPeriodo(assessoria.getId(), atleta.getId(), mes.inicio(), mes.fim()))
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("N11: análise concluída 00:00:30 de 01/01 em Brasília conta em janeiro, não em dezembro")
    void viradaDeMes() {
        Instant conclusao = Instant.parse("2027-01-01T03:00:30Z");
        inserirAnaliseConcluida(novoTreino(atleta), conclusao);
        inserirAnaliseConcluida(novoTreino(atleta), Instant.parse("2026-12-20T12:00:00Z"));

        WorkoutAnalysisListener.LimitesDoMes mes = WorkoutAnalysisListener.limitesDoMes(conclusao);

        assertThat(analiseRepository.contarAnalisesDoAtletaNoPeriodo(assessoria.getId(), atleta.getId(), mes.inicio(), mes.fim()))
                .isEqualTo(1L);
    }

    // ===== helpers =====

    private void segurarLlmAteDoisEmVoo() {
        CountDownLatch emVoo = new CountDownLatch(2);
        AnaliseWorkoutRawDto raw = new AnaliseWorkoutRawDto("summary", "interpretation",
                PrimaryAnalysisCause.NORMAL, "recommendation", null, 8, "rationale");
        when(callSpec.entity(any(StructuredOutputConverter.class))).thenAnswer(inv -> {
            emVoo.countDown();
            emVoo.await(10, TimeUnit.SECONDS);
            return raw;
        });
    }

    private double alertas() {
        var counter = meterRegistry.find("atleta_analise_teto_custo_excedido_total")
                .tag("tenant", assessoria.getId().toString()).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private void inserirAnaliseConcluida(TreinoRealizado treino, Instant analyzedAt) {
        jdbc.update("""
                INSERT INTO tb_analise_workout (treino_realizado_id, tenant_id, status, analyzed_at, atleta_desfecho)
                VALUES (?, ?, 'COMPLETED', ?, 'PUBLICADO')
                """, treino.getId(), treino.getTenantId(), Timestamp.from(analyzedAt));
    }

    private Atleta novoAtleta(Assessoria dona) {
        Atleta a = new Atleta();
        a.setNome("Atleta Listener IT");
        a.setEmail(UUID.randomUUID() + "@menthoros.test");
        a.setObjetivo("Correr 10km");
        a.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setAssessoria(dona);
        return atletaRepository.save(a);
    }

    private TreinoRealizado novoTreino(Atleta dono) {
        LocalDate data = LocalDate.now().minusDays(1);
        TreinoRealizado tr = new TreinoRealizado();
        tr.setAtleta(dono);
        tr.setTenantId(dono.getAssessoria().getId());
        tr.setDataTreino(data);
        tr.setDiaSemana(Utils.converterDayOfWeekParaDiaSemana(data.getDayOfWeek()));
        tr.setTipoTreino(TipoTreino.CONTINUO);
        tr.setDuracaoMin(Duration.ofMinutes(42));
        tr.setDistanciaKm(BigDecimal.valueOf(6.06));
        tr.setPercepcaoEsforco(6);
        tr.setFonteDados(FonteDados.MANUAL);
        tr.setExternalId("listener-it-" + UUID.randomUUID());
        tr.setStatus(TreinoExecucaoStatus.REALIZADO);
        return treinoRepository.save(tr);
    }

    private AnaliseWorkout esperarConcluida(TreinoRealizado treino) throws InterruptedException {
        Instant limite = Instant.now().plus(ESPERA_MAXIMA);
        while (Instant.now().isBefore(limite)) {
            Optional<AnaliseWorkout> analise = analiseRepository
                    .findByTreinoRealizadoIdAndTenantId(treino.getId(), treino.getTenantId());
            if (analise.isPresent() && analise.get().getStatus() != AnaliseStatus.PENDING) {
                return analise.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Análise não concluída em " + ESPERA_MAXIMA + " para o realizado " + treino.getId());
    }

    private void esperar(java.util.function.BooleanSupplier condicao) throws InterruptedException {
        Instant limite = Instant.now().plus(ESPERA_MAXIMA);
        while (Instant.now().isBefore(limite) && !condicao.getAsBoolean()) {
            Thread.sleep(100);
        }
    }

    private static AthleteMessageDto blocoValido() {
        return new AthleteMessageDto(
                "Você segurou o ritmo nos dois blocos de tempo.",
                "Saiu como planejado: 58 min contra 61 previstos.",
                "Um 7 num treino previsto como 6 — pesou um pouco mais que o esperado.",
                "Capriche no sono hoje e vale comentar com seu coach como você acorda amanhã.");
    }
}
