package br.com.menthoros.backend.config.external;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.Executor;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Executores assíncronos liberam também as threads de core ociosas")
class ExecutoresSemThreadRetidaTest {

    static Stream<Executor> executores() {
        LLMConfig llm = new LLMConfig();
        ReflectionTestUtils.setField(llm, "corePoolSize", 2);
        ReflectionTestUtils.setField(llm, "maxPoolSize", 5);
        ReflectionTestUtils.setField(llm, "queueCapacity", 100);
        return Stream.of(
                llm.llmTaskExecutor(),
                new WorkoutAnalysisAsyncConfig().workoutAnalysisExecutor(),
                new IntervalsIcuPushAsyncConfig().intervalsIcuPushExecutor(),
                new WeeklyFocusAsyncConfig().weeklyFocusExecutor(),
                new WaitlistNotificationAsyncConfig().waitlistNotificationExecutor(),
                new StravaWebhookAsyncConfig().stravaWebhookExecutor());
    }

    @ParameterizedTest
    @MethodSource("executores")
    void permiteTimeoutDasThreadsDeCore(Executor executor) {
        ThreadPoolTaskExecutor pool = (ThreadPoolTaskExecutor) executor;
        try {
            assertThat(pool.getThreadPoolExecutor().allowsCoreThreadTimeOut()).isTrue();
        } finally {
            pool.shutdown();
        }
    }
}
