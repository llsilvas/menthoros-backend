package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.AnaliseWorkoutOutputDto;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.AtletaDesfecho;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.AnaliseWorkoutService;
import br.com.menthoros.backend.services.AthleteMessageClassifier;
import br.com.menthoros.backend.services.WorkoutAnalysisEligibility;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AnaliseWorkoutServiceImpl implements AnaliseWorkoutService {

    private final AiWorkoutAnalysisRepository analiseRepository;
    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final WorkoutAnalysisEligibility eligibility;

    /**
     * Idempotent: YES — Read-only.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<AnaliseWorkoutOutputDto> buscarAnalise(UUID treinoRealizadoId, UUID tenantId) {
        log.info("Buscando análise: treinoRealizadoId={}, tenantId={}", treinoRealizadoId, tenantId);

        TreinoRealizado treino = treinoRealizadoRepository.findById(treinoRealizadoId)
                .filter(t -> tenantId.equals(t.getTenantId()))
                .orElseThrow(() -> new DomainNotFoundException("Treino não encontrado"));

        var result = analiseRepository
                .findByTreinoRealizadoIdAndTenantId(treinoRealizadoId, tenantId)
                .filter(a -> a.getStatus() != AnaliseStatus.PENDING)
                .map(this::toDto)
                .or(() -> foraDaJanela(treino, treinoRealizadoId));

        log.info("Análise encontrada: treinoRealizadoId={}, present={}", treinoRealizadoId, result.isPresent());
        return result;
    }

    /**
     * Treino com RPE fora da janela, sem análise concluída (D3.1): nunca será analisado, então o
     * treinador recebe o desfecho já na primeira consulta em vez de 204 e polling até "indisponível".
     * Sem RPE fica fora daqui: o front mostra "sem relato" sem chamar o backend.
     */
    private Optional<AnaliseWorkoutOutputDto> foraDaJanela(TreinoRealizado treino, UUID treinoRealizadoId) {
        if (treino.getPercepcaoEsforco() == null
                || eligibility.motivoInelegivel(treino).filter(m -> m == WorkoutAnalysisEligibility.Motivo.FORA_DA_JANELA).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AnaliseWorkoutOutputDto(null, treinoRealizadoId, null, null, null, null, null,
                null, null, null, null, null, null, null, null, AtletaDesfecho.FORA_DA_JANELA, null, null));
    }

    private AnaliseWorkoutOutputDto toDto(AnaliseWorkout a) {
        return new AnaliseWorkoutOutputDto(
                a.getId(),
                a.getTreinoRealizadoId(),
                a.getStatus(),
                a.getSummaryPt(),
                a.getTechnicalInterpretationPt(),
                a.getPrimaryCause(),
                a.getRecommendationPt(),
                a.getTags(),
                a.getExecutionScore(),
                a.getRationalePt(),
                a.getAnalyzedAt(),
                a.getAtletaReconhecimento(),
                a.getAtletaComoFoi(),
                a.getAtletaEsforco(),
                a.getAtletaProximoTreino(),
                a.getAtletaDesfecho(),
                a.getAtletaBloqueadoMotivo(),
                AthleteMessageClassifier.MOTIVO_CLASSIFICADOR.equals(a.getAtletaBloqueadoMotivo()) ? Boolean.TRUE : null
        );
    }
}
