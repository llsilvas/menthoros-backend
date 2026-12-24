package br.com.menthoros.backend.services.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.config.external.IntervalsIcuPushAsyncConfig;
import br.com.menthoros.backend.dto.garmin.GarminTokenResponse;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.events.CanalConectadoEvent;
import br.com.menthoros.backend.events.PlanoAprovadoEvent;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.IntegracaoExternaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.GarminClient;
import br.com.menthoros.backend.services.GarminConnectionService;
import br.com.menthoros.backend.services.PushResult;
import br.com.menthoros.backend.services.WorkoutChannel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Reenvio ao conectar o canal, de ponta a ponta (fix-push-resend-disconnected, 1.2/1.3/1.4/2.8):
 * serviço/evento reais, listener {@code @Async} AFTER_COMMIT, processor e Postgres reais; só o
 * {@link WorkoutChannel} (HTTP do provedor) é mockado. Sem {@code @Transactional} na classe: o
 * AFTER_COMMIT só dispara com commit de verdade.
 */
@DisplayName("Reenvio ao conectar o canal — ponta a ponta")
class CanalConectadoReenvioIT extends AbstractIntegrationTest {

    @MockitoBean private WorkoutChannel workoutChannel;
    // desconectar chama o Garmin (best-effort) para remover o registro; aqui não sai HTTP.
    @MockitoBean private GarminClient garminClient;

    @Autowired private GarminConnectionService garminConnectionService;
    @Autowired private ApplicationEventPublisher eventPublisher;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired @Qualifier("intervalsIcuPushExecutor") private Executor pushExecutor;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private IntegracaoExternaRepository integracaoRepository;
    @Autowired private IntervalsIcuPushListener pushListener;

    private final AtomicLong eventIds = new AtomicLong(1000);

    @Test
    @DisplayName("aprovação sem canal deixa o treino em NAO_SINCRONIZADO, fora do retry, e nada é enviado (1.1, 1.6)")
    void aprovacaoSemCanalFicaNaoSincronizado() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDataTreino(LocalDate.now().plusDays(2));
        treino.setDiaSemana(DiaSemana.SABADO);
        treino.setTipoTreino(TipoTreino.REGENERATIVO);
        treino.setDescricao("Rodagem leve");
        treino.setDuracaoMin(Duration.ofMinutes(30));
        treino.setTentativasSincronizacao(0);
        TreinoPlanejado salvo = treinoPlanejadoRepository.save(treino);

        // Corpo síncrono do onPlanoAprovado: sem conexão ativa, o push é descartado.
        pushListener.reprocessarPlano(plano.getId(), atleta.getId(), tenantId);

        assertThat(status(salvo)).isEqualTo(StatusSincronizacao.NAO_SINCRONIZADO);
        verifyNoInteractions(workoutChannel);
    }

    @Test
    @DisplayName("conectar o Garmin reenvia os treinos pendentes uma vez; DESCANSO fica de fora (1.2, 1.4)")
    void conectarGarminReenvia() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        TreinoPlanejado t2 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        TreinoPlanejado descanso = seedTreino(atleta, plano, TipoTreino.DESCANSO);
        when(workoutChannel.push(any(), any(), any())).thenAnswer(i -> PushResult.okCriado(eventIds.incrementAndGet()));

        garminConnectionService.ativar(atleta, tenantId,
                new GarminTokenResponse("acc", "ref", "Bearer", 86400, 7775999L, null), "uid-" + UUID.randomUUID(),
                List.of());

        esperar(() -> status(t1) == StatusSincronizacao.SINCRONIZADO && status(t2) == StatusSincronizacao.SINCRONIZADO);
        verify(workoutChannel, times(2)).push(any(), any(), any());
        assertThat(status(descanso)).isEqualTo(StatusSincronizacao.NAO_SINCRONIZADO);

        // Segunda conexão: só sobrou DESCANSO pendente, o plano não é selecionado (N7).
        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));
        dormir(Duration.ofSeconds(1));
        verify(workoutChannel, times(2)).push(any(), any(), any());
    }

    @Test
    @DisplayName("conectar o intervals.icu reenvia os treinos pendentes uma vez (1.3)")
    void conectarIntervalsIcuReenvia() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);
        when(workoutChannel.push(any(), any(), any())).thenAnswer(i -> PushResult.okCriado(eventIds.incrementAndGet()));

        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));

        esperar(() -> status(t1) == StatusSincronizacao.SINCRONIZADO);
        verify(workoutChannel, times(1)).push(any(), any(), any());
    }

    @Test
    @DisplayName("rollback da transação de ativação não dispara o reenvio")
    void rollbackNaoDispara() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);

        transactionTemplate.executeWithoutResult(s -> {
            eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId));
            s.setRollbackOnly();
        });

        dormir(Duration.ofSeconds(1));
        verify(workoutChannel, never()).push(any(), any(), any());
    }

    @Test
    @DisplayName("executor saturado: a ativação do Garmin retorna sucesso, a conexão fica ativa e o reenvio perdido é logado (2.8)")
    void executorSaturadoNaoQuebraAAtivacao() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        CountDownLatch liberar = new CountDownLatch(1);
        Logger logger = (Logger) LoggerFactory.getLogger(IntervalsIcuPushAsyncConfig.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // 4 threads (max) + 100 na fila: a próxima submissão é rejeitada.
            for (int i = 0; i < 104; i++) {
                pushExecutor.execute(() -> aguardar(liberar));
            }

            garminConnectionService.ativar(atleta, tenantId,
                    new GarminTokenResponse("acc", "ref", "Bearer", 86400, 7775999L, null),
                    "uid-" + UUID.randomUUID(), List.of());

            assertThat(integracaoRepository.findActiveByAtletaIdAndPlataformaAndTenantId(
                    atleta.getId(), FonteDados.GARMIN, tenantId)).isPresent();
            assertThat(appender.list).anyMatch(e -> e.getLevel() == Level.ERROR
                    && e.getFormattedMessage().contains("não agendada"));
        } finally {
            logger.detachAppender(appender);
            liberar.countDown();
        }
    }

    @Test
    @DisplayName("plano parcialmente sincronizado: cria o pendente, atualiza o sincronizado pelo id e preserva os dois na reconciliação; plano passado fica de fora (1.9)")
    @SuppressWarnings("unchecked")
    void planoParcialmenteSincronizado() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado sincronizado = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        sincronizado.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
        sincronizado.setExternalId("500");
        treinoPlanejadoRepository.save(sincronizado);
        TreinoPlanejado pendente = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        // Mesmo metadado: o atleta tem um só (OneToOne), dois quebram a leitura do atleta.
        PlanoSemanal passado = seedPlano(atleta, plano.getPlanoMetaDados(),
                LocalDate.now().minusDays(14), LocalDate.now().minusDays(8));
        seedTreino(atleta, passado, TipoTreino.REGENERATIVO);
        seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);
        when(workoutChannel.push(any(), any(), any())).thenAnswer(i -> {
            Long id = i.getArgument(2);
            return id == null ? PushResult.okCriado(eventIds.incrementAndGet()) : PushResult.okAtualizado(id);
        });

        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));

        esperar(() -> status(pendente) == StatusSincronizacao.SINCRONIZADO);
        ArgumentCaptor<java.util.Set<String>> armazenados = ArgumentCaptor.forClass(java.util.Set.class);
        verify(workoutChannel, timeout(5000)).removerOrfaos(any(), any(), any(), any(), armazenados.capture());
        String idNovo = treinoPlanejadoRepository.findById(pendente.getId()).orElseThrow().getExternalId();
        assertThat(armazenados.getValue()).contains("500", idNovo);
        verify(workoutChannel, times(1)).push(any(), any(), eq(500L));
        verify(workoutChannel, times(1)).push(any(), any(), isNull());
        verify(workoutChannel, times(2)).push(any(), any(), any());
    }

    @Test
    @DisplayName("falha temporária no reenvio leva o treino ao retry existente e não marca a conexão como sincronizada (1.7)")
    void falhaTemporariaVaiParaORetry() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        IntegracaoExterna conexao = seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);
        when(workoutChannel.push(any(), any(), any()))
                .thenReturn(PushResult.erro(StatusSincronizacao.ERRO_TEMPORARIO, "timeout"));

        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));

        esperar(() -> status(t1) == StatusSincronizacao.ERRO_TEMPORARIO);
        assertThat(treinoPlanejadoRepository.findAllAguardandoRetryIntervalsIcu())
                .extracting(TreinoPlanejado::getId).contains(t1.getId());
        assertThat(integracaoRepository.findById(conexao.getId()).orElseThrow().getUltimaSincronizacao()).isNull();
    }

    @Test
    @DisplayName("aprovação com o envio no ar e conexão chegando: o treino sai uma vez e não fica em SINCRONIZANDO (1.8)")
    void conexaoDuranteAprovacao() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);
        CountDownLatch entrou = new CountDownLatch(1);
        CountDownLatch liberar = new CountDownLatch(1);
        when(workoutChannel.push(any(), any(), any())).thenAnswer(i -> {
            entrou.countDown();
            aguardar(liberar);
            return PushResult.okCriado(eventIds.incrementAndGet());
        });

        pushListener.onPlanoAprovado(new PlanoAprovadoEvent(plano.getId(), atleta.getId(), tenantId));
        aguardarAte(entrou);
        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));
        dormir(Duration.ofSeconds(1));
        liberar.countDown();

        esperar(() -> status(t1) == StatusSincronizacao.SINCRONIZADO);
        verify(workoutChannel, times(1)).push(any(), any(), any());
    }

    @Test
    @DisplayName("reenvio com o envio no ar e aprovação chegando: o claim barra o segundo envio (1.8)")
    void aprovacaoDuranteReenvio() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        seedConexao(atleta, tenantId, FonteDados.INTERVALS_ICU);
        CountDownLatch entrou = new CountDownLatch(1);
        CountDownLatch liberar = new CountDownLatch(1);
        when(workoutChannel.push(any(), any(), any())).thenAnswer(i -> {
            entrou.countDown();
            aguardar(liberar);
            return PushResult.okCriado(eventIds.incrementAndGet());
        });

        transactionTemplate.executeWithoutResult(s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), tenantId)));
        aguardarAte(entrou);
        pushListener.onPlanoAprovado(new PlanoAprovadoEvent(plano.getId(), atleta.getId(), tenantId));
        dormir(Duration.ofSeconds(1));
        assertThat(status(t1)).isEqualTo(StatusSincronizacao.SINCRONIZANDO);
        liberar.countDown();

        esperar(() -> status(t1) == StatusSincronizacao.SINCRONIZADO);
        verify(workoutChannel, times(1)).push(any(), any(), any());
    }

    @Test
    @DisplayName("conexão revogada no meio do reenvio continua revogada; a reconciliação que falha não derruba o lote (1.11)")
    void revogacaoDuranteReenvio() {
        revogacaoNoMeioDoLote((atleta, plano) -> transactionTemplate.executeWithoutResult(
                s -> eventPublisher.publishEvent(new CanalConectadoEvent(atleta.getId(), atleta.getAssessoria().getId()))));
    }

    @Test
    @DisplayName("conexão revogada no meio do envio da aprovação continua revogada (1.11)")
    void revogacaoDuranteAprovacao() {
        revogacaoNoMeioDoLote((atleta, plano) -> pushListener.onPlanoAprovado(
                new PlanoAprovadoEvent(plano.getId(), atleta.getId(), atleta.getAssessoria().getId())));
    }

    private void revogacaoNoMeioDoLote(java.util.function.BiConsumer<Atleta, PlanoSemanal> disparo) {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();
        PlanoSemanal plano = seedPlano(atleta);
        TreinoPlanejado t1 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        TreinoPlanejado t2 = seedTreino(atleta, plano, TipoTreino.REGENERATIVO);
        IntegracaoExterna conexao = seedConexao(atleta, tenantId, FonteDados.GARMIN);
        AtomicBoolean revogou = new AtomicBoolean();
        doAnswer(i -> {
            if (revogou.compareAndSet(false, true)) {
                garminConnectionService.desconectar(atleta.getId(), tenantId);
            }
            return PushResult.okCriado(eventIds.incrementAndGet());
        }).when(workoutChannel).push(any(), any(), any());
        // Com a credencial zerada, a listagem do provedor recusa a instância velha.
        doThrow(new IllegalStateException("401")).when(workoutChannel)
                .removerOrfaos(any(), any(), any(), any(), any());

        disparo.accept(atleta, plano);

        esperar(() -> status(t1) == StatusSincronizacao.SINCRONIZADO && status(t2) == StatusSincronizacao.SINCRONIZADO);
        // O nudge vem depois do fim do lote e da reconciliação: chegar nele prova que a exceção foi absorvida.
        verify(workoutChannel, timeout(5000)).tocarEvento(any(), anyLong(), any());
        IntegracaoExterna depois = integracaoRepository.findById(conexao.getId()).orElseThrow();
        assertThat(depois.isAtivo()).isFalse();
        assertThat(depois.getAccessToken()).isNull();
        assertThat(depois.getUltimaSincronizacao()).isNull();
    }

    private static void aguardarAte(CountDownLatch latch) {
        try {
            assertThat(latch.await(15, TimeUnit.SECONDS)).as("listener chegou ao push").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // Com timeout: um assert que falhe antes do countDown não pode prender as threads do executor,
    // que é compartilhado com os outros ITs do mesmo contexto.
    private static void aguardar(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private StatusSincronizacao status(TreinoPlanejado t) {
        return treinoPlanejadoRepository.findById(t.getId()).orElseThrow().getStatusSincronizacao();
    }

    private static void esperar(BooleanSupplier condicao) {
        long limite = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < limite) {
            if (condicao.getAsBoolean()) {
                return;
            }
            dormir(Duration.ofMillis(100));
        }
        throw new AssertionError("condição não atendida em 15s (listener assíncrono)");
    }

    private static void dormir(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private Atleta seedAtleta() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Reenvio Canal IT");
        assessoria.setDominio("reenvio-canal-it-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Reenvio IT");
        atleta.setEmail("reenvio-it-" + UUID.randomUUID() + "@test.com");
        atleta.setObjetivo("Correr 10km");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private PlanoSemanal seedPlano(Atleta atleta) {
        // Janela larga: imune à virada de dia entre a JVM e o fuso do atleta.
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(atleta);
        meta.setAssessoria(atleta.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        return seedPlano(atleta, planoMetadadosRepository.save(meta),
                LocalDate.now().minusDays(2), LocalDate.now().plusDays(5));
    }

    private PlanoSemanal seedPlano(Atleta atleta, PlanoMetaDados meta, LocalDate inicio, LocalDate fim) {

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(inicio);
        plano.setSemanaFim(fim);
        plano.setVolumePlanejadoKm(BigDecimal.valueOf(40));
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(PlanoReviewStatus.APROVADO);
        plano.setObjetivoSemanal("Semana de teste");
        return planoSemanalRepository.save(plano);
    }

    private TreinoPlanejado seedTreino(Atleta atleta, PlanoSemanal plano, TipoTreino tipo) {
        TreinoPlanejado t = new TreinoPlanejado();
        t.setPlanoSemanal(plano);
        t.setAtleta(atleta);
        t.setTenantId(atleta.getAssessoria().getId());
        t.setDataTreino(LocalDate.now().plusDays(2));
        t.setDiaSemana(DiaSemana.SABADO);
        t.setTipoTreino(tipo);
        t.setDescricao("Rodagem leve");
        t.setDuracaoMin(Duration.ofMinutes(30));
        t.setStatusSincronizacao(StatusSincronizacao.NAO_SINCRONIZADO);
        t.setTentativasSincronizacao(0);
        return treinoPlanejadoRepository.save(t);
    }

    private IntegracaoExterna seedConexao(Atleta atleta, UUID tenantId, FonteDados plataforma) {
        IntegracaoExterna c = new IntegracaoExterna();
        c.setAtleta(atleta);
        c.setTenantId(tenantId);
        c.setPlataforma(plataforma);
        c.setExternalAthleteId("ext-" + UUID.randomUUID());
        c.setAccessToken("token-it");
        c.setTokenExpiraEm(Instant.now().plus(Duration.ofHours(1)));
        c.setAtivo(true);
        return integracaoRepository.save(c);
    }
}
