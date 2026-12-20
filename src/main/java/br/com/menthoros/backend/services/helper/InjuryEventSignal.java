package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;

import java.time.OffsetDateTime;

/** Evento da trilha de lesão sem a entidade JPA, entrada dos avaliadores da fila. */
public record InjuryEventSignal(
        InjuryEventKind kind,
        InjuryAuthorRole authorRole,
        ClearanceSignal signal,
        String text,
        ClearanceRequestStatus requestStatus,
        OffsetDateTime createdAt
) {
    public static InjuryEventSignal from(InjuryEvent e) {
        return new InjuryEventSignal(e.getKind(), e.getAuthorRole(), e.getSignal(), e.getText(),
                e.getRequestStatus(), e.getCreatedAt());
    }
}
