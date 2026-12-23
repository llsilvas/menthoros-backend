package br.com.menthoros.backend.config.external;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Pool dedicado ao push de treinos para o intervals.icu. Push é rápido (~200ms HTTP,
 * teto de 10s pelo responseTimeout do WebClient) mas não pode competir com as chamadas
 * LLM do workoutAnalysisExecutor (até 30s).
 */
@Slf4j
@Configuration
public class IntervalsIcuPushAsyncConfig {

    @Bean("intervalsIcuPushExecutor")
    public Executor intervalsIcuPushExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("INTERVALS-ICU-PUSH-");
        // Os listeners rodam em afterCommit: o AbortPolicy padrão lançaria TaskRejectedException para
        // quem commitou (aprovação, callback OAuth) com o trabalho já gravado. Descarta com log; o
        // push perdido reenvia na próxima conexão ou aprovação (limite R11).
        executor.setRejectedExecutionHandler((tarefa, pool) -> log.error(
                "Push intervals.icu/Garmin não agendado: executor saturado (ativos={}, fila={}). "
                        + "Reenvio fica para a próxima conexão ou aprovação.",
                pool.getActiveCount(), pool.getQueue().size()));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.initialize();
        return executor;
    }
}
