package br.com.menthoros.backend.entity;

import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Evento da trilha de lesão (add-injury-clearance-flow, D1). Append-only: só {@code requestStatus} e
 * {@code resolvedAt} mudam depois do insert, e só em {@code CLEARANCE_REQUESTED}.
 *
 * <p>{@code createdAt} vem do banco ({@code clock_timestamp()}), não da aplicação: mais de um evento
 * é gravado na mesma transação e a ordem do episódio é por esse instante. Depois do insert o campo
 * fica nulo na instância até um {@code refresh}.</p>
 */
@Entity
@Table(name = "tb_injury_event")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InjuryEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "athlete_id", nullable = false)
    private UUID athleteId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 30)
    private InjuryEventKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "author_role", nullable = false, length = 10)
    private InjuryAuthorRole authorRole;

    /** {@code sub} do JWT de quem chamou, nunca o {@code atleta_id}. */
    @Column(name = "author_user_id", nullable = false)
    private UUID authorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "signal", length = 20)
    private ClearanceSignal signal;

    /** Descrição do reporte ou observação do treinador; o sinal do atleta não tem texto. */
    @Column(name = "text", length = 500)
    private String text;

    @Enumerated(EnumType.STRING)
    @Column(name = "request_status", length = 20)
    private ClearanceRequestStatus requestStatus;

    @Column(name = "resolved_at")
    private OffsetDateTime resolvedAt;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private OffsetDateTime createdAt;
}
