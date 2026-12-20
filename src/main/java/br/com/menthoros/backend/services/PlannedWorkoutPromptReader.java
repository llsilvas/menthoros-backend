package br.com.menthoros.backend.services;

import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lê o bloco {@code planned} do prompt da análise (add-reopened-plan-derived-views, D3). Bean próprio, com
 * transação {@code REQUIRES_NEW} em {@code REPEATABLE_READ}: o marcador de revisão, a prescrição e as etapas
 * (preguiçosas) vêm do mesmo snapshot, sem mexer na transação do listener, que também grava. Devolve dados
 * materializados, nunca a entidade, porque o proxy preguiçoso ficaria preso à sessão externa.
 */
@Component
@RequiredArgsConstructor
public class PlannedWorkoutPromptReader {

    private final TreinoRealizadoRepository treinoRealizadoRepository;

    /**
     * Idempotent: YES. Side Effects: Database read. Tenant-aware: YES.
     * Vazio quando não há planejado vinculado ou ele está em revisão: o prompt não revela prescrição oculta.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> ler(UUID treinoRealizadoId, UUID tenantId) {
        TreinoRealizado treino = treinoRealizadoRepository.findByIdAndTenantId(treinoRealizadoId, tenantId).orElse(null);
        TreinoPlanejado planejado = treino != null ? treino.getTreinoPlanejado() : null;
        Map<String, Object> planned = new HashMap<>();
        if (planejado == null || planejado.isRevisaoPendente()) {
            return planned;
        }
        planned.put("type", planejado.getTipoTreino());
        planned.put("distance_km", planejado.getDistanciaKm());
        planned.put("expected_rpe", planejado.getPercepcaoEsforcoEsperada());
        WorkoutAnalysisPromptDataBuilder.putMinutos(planned, "duration_min", planejado.getDuracaoMin());
        List<EtapaTreino> etapas = planejado.getEtapas();
        if (etapas != null && !etapas.isEmpty()) {
            planned.put("steps", etapas.stream().map(PlannedWorkoutPromptReader::plannedStep).toList());
        }
        return planned;
    }

    private static Map<String, Object> plannedStep(EtapaTreino e) {
        Map<String, Object> step = new HashMap<>();
        step.put("order", e.getOrdem());
        step.put("type", e.getTipoEtapa());
        step.put("duration_min", e.getDuracaoMin());
        step.put("distance_km", e.getDistanciaKm());
        step.put("hr_target", e.getFcAlvoEtapa());
        step.put("pace_target", e.getRitmoAlvo());
        step.put("repetitions", e.getRepeticoes());
        return step;
    }
}
