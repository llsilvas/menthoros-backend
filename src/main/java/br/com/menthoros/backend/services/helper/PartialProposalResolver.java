package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.output.PartialProposalDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Deriva a proposta de execução parcial do treino de hoje (add-imported-activity-partial-proposal,
 * D1/D2). Idempotent: YES. Side Effects: NONE. Tenant-aware: YES ({@code tenantId} explícito).
 */
@Component
@RequiredArgsConstructor
public class PartialProposalResolver {

    private static final BigDecimal MIN_FRACTION = new BigDecimal("0.150");
    private static final BigDecimal MAX_FRACTION = new BigDecimal("0.850");

    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final ActivityTypeCompatibilityMatrix activityTypeCompatibilityMatrix;
    private final CandidateSelector candidateSelector;
    private final ReconciliationDecisionExecutor reconciliationDecisionExecutor;

    public Optional<PartialProposalDto> resolve(Atleta atleta, TreinoPlanejado planned, LocalDate today,
            UUID tenantId) {
        if (planned.getStatusTreino() != TreinoExecucaoStatus.PENDENTE
                || planned.getPartialProposalDismissedAt() != null
                || planned.getDuracaoMin() == null || planned.getDuracaoMin().isZero()) {
            return Optional.empty();
        }
        // Exatamente uma: com duas, a proposta poderia ser o aquecimento de uma corrida completa ou a
        // cópia da mesma corrida vinda de outra fonte.
        List<TreinoRealizado> ofTheDay = treinoRealizadoRepository
                .findDoDiaNaoCancelados(atleta.getId(), tenantId, today).stream()
                .filter(r -> activityTypeCompatibilityMatrix.isCompatible(r.getTipoTreino(), planned.getTipoTreino()))
                .toList();
        if (ofTheDay.size() != 1 || !isProposable(ofTheDay.getFirst())) {
            return Optional.empty();
        }
        TreinoRealizado activity = ofTheDay.getFirst();
        BigDecimal fraction = BigDecimal.valueOf(activity.getDuracaoMin().toSeconds())
                .divide(BigDecimal.valueOf(planned.getDuracaoMin().toSeconds()), 3, RoundingMode.HALF_UP);
        if (fraction.compareTo(MIN_FRACTION) < 0 || fraction.compareTo(MAX_FRACTION) > 0) {
            return Optional.empty();
        }
        ReconciliationStatus engineDecision = reconciliationDecisionExecutor
                .avaliar(activity, candidateSelector.buscarCandidatos(activity, tenantId), atleta)
                .getStatus();
        if (engineDecision == ReconciliationStatus.VINCULADO_AUTOMATICO) {
            return Optional.empty();
        }
        return Optional.of(new PartialProposalDto(activity.getId(), fraction,
                (int) Math.round(activity.getDuracaoMin().toSeconds() / 60.0), activity.getDistanciaKm()));
    }

    private static boolean isProposable(TreinoRealizado activity) {
        boolean imported = activity.getFonteDados() != null && activity.getFonteDados() != FonteDados.MANUAL
                && activity.getFonteDados() != FonteDados.IA_GERADO;
        boolean humanMarkedUnplanned = activity.getReconciliationStatus() == ReconciliationStatus.NAO_PLANEJADO
                && !"SYSTEM".equals(activity.getReconciledBy());
        return imported && activity.getTreinoPlanejado() == null && !humanMarkedUnplanned
                && activity.getDuracaoMin() != null;
    }
}
