package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.MotivoPulo;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

/**
 * Pulo declarado pelo atleta (planejado {@code PERDIDO} com {@code puladoEm}) sem a entidade JPA,
 * entrada dos avaliadores da fila (fix-weekly-close-jump-reason, D4).
 */
public record DeclaredSkipSignal(LocalDate date, @Nullable MotivoPulo reason) {

    public static DeclaredSkipSignal from(TreinoPlanejado tp) {
        return new DeclaredSkipSignal(tp.getDataTreino(), tp.getMotivoPulo());
    }
}
