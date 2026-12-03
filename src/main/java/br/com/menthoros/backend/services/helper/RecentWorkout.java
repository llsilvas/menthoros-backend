package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.enums.TipoTreino;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

/**
 * Treino realizado com sensações informadas, reduzido ao que o
 * {@link CoachAttentionSignalEvaluator#evaluateRecurringPain} precisa — o serviço faz o mapeamento a
 * partir da entidade. Realizado sem sensações não vira {@code RecentWorkout}: vazio quer dizer que o
 * atleta não disse nada, não "sem dor".
 */
public record RecentWorkout(
        LocalDate date,
        @Nullable TipoTreino type,
        @Nullable Integer rpe,
        boolean pain,
        @Nullable String comment
) {
}
