package br.com.menthoros.backend.services;

import br.com.menthoros.backend.entity.TreinoRealizado;

import java.util.UUID;

/**
 * Manual reconciliation actions with audit trail in tb_treino_reconciliacao.
 * Four operations: link manually, mark as not planned, unlink, get state.
 */
public interface ManualReconciliationService {
    TreinoRealizado linkManually(UUID treinoRealizadoId, UUID treinoPlanejadoId, UUID tenantId, String actorId);
    TreinoRealizado markAsNotPlanned(UUID treinoRealizadoId, UUID tenantId, String actorId);
    TreinoRealizado unlinkManually(UUID treinoRealizadoId, UUID tenantId, String actorId);
    TreinoRealizado getReconciliationState(UUID treinoRealizadoId, UUID tenantId);

    /**
     * Registra, no realizado avulso, o vínculo feito pelo "Concluí" do atleta (D22): status
     * {@code VINCULADO_MANUAL}, ator atleta, auditoria {@code ATLETA_CONCLUIU} e reprocessamento.
     * Não toca o planejado nem duração/distância do realizado: o chamador fecha o planejado antes.
     */
    TreinoRealizado registrarVinculoPorConclusao(UUID treinoRealizadoId, UUID treinoPlanejadoId, UUID tenantId, String actorId);
}
