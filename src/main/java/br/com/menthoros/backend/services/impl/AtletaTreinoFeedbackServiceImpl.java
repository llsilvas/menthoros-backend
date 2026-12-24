package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.input.FeedbackTreinoInputDto;
import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.events.TreinoRegistradoEvent;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.AtletaTreinoFeedbackService;
import br.com.menthoros.backend.services.IngestaoTreinoRealizadoService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * <p><b>Isolamento:</b> o realizado é buscado por {@code id + tenantId} e depois confirmado como
 * do atleta autenticado — as duas checagens juntas são o gate; nenhuma leitura seguinte confia
 * só na primeira.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AtletaTreinoFeedbackServiceImpl implements AtletaTreinoFeedbackService {

    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final IngestaoTreinoRealizadoService ingestaoTreinoRealizadoService;
    private final TreinoMapper treinoMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final ApplicationEventPublisher eventPublisher;
    private final AiWorkoutAnalysisRepository analiseRepository;

    /**
     * Idempotent: YES — último envio vence. Side Effects: UPDATE em tb_treino_realizado (e,
     * via {@code reprocessar}, possível recálculo de tssCalculado e da carga do dia) e publicação de
     * {@code TreinoRegistradoEvent} quando o treino ainda não tem análise registrada (análise
     * pós-treino, após o commit).
     * Tenant-aware: YES.
     */
    @Override
    @Transactional
    public TreinoRealizadoOutputDto registrarFeedback(UUID atletaId, UUID treinoRealizadoId, FeedbackTreinoInputDto input) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        TreinoRealizado treino = treinoRealizadoRepository.findByIdAndTenantId(treinoRealizadoId, tenantId)
                .filter(tr -> tr.getAtleta() != null && atletaId.equals(tr.getAtleta().getId()))
                .orElseThrow(() -> new DomainNotFoundException("Treino realizado não encontrado"));

        treino.setPercepcaoEsforco(input.percepcaoEsforco());
        treino.setSensacoes(input.sensacoes() == null ? null : new java.util.HashSet<>(input.sensacoes()));
        treino.setFeedbackAtleta(input.comentario());
        treino.setNivelDor(input.nivelDor());
        treino.setNivelFadiga(input.nivelFadiga());
        treino.setQualidadeSonoNoiteAnterior(input.qualidadeSonoNoiteAnterior());
        treino.setNivelRecuperacao(input.nivelRecuperacao());
        treino.setFeedbackRegistradoEm(LocalDateTime.now(clock));
        treinoRealizadoRepository.save(treino);

        // O RPE pode ser a única fonte de TSS deste treino (sync sem FC/pace) — reprocessar
        // recalcula tssCalculado e a carga do dia com o valor recém-gravado (D9).
        ingestaoTreinoRealizadoService.reprocessar(treinoRealizadoId, null);

        // Treino sincronizado chega sem RPE e o evento do insert não passa na elegibilidade da análise;
        // é aqui que o RPE aparece. Só sem análise registrada: o listener pula apenas COMPLETED, e
        // reenviar o feedback com análise PENDING ou FAILED dispararia LLM de novo a cada envio.
        if (!analiseRepository.existsByTreinoRealizadoIdAndTenantId(treino.getId(), tenantId)) {
            eventPublisher.publishEvent(new TreinoRegistradoEvent(treino.getId(), tenantId));
        }

        log.info("Feedback registrado: treinoRealizadoId={}, atletaId={}, rpe={}",
                treinoRealizadoId, atletaId, input.percepcaoEsforco());
        // Métrica de sucesso da change (SPRINTS.md): treinos com feedback / treinos realizados.
        Counter.builder("atleta_treino_feedback_total")
                .description("Feedbacks pós-treino ('Como foi?') registrados, de qualquer origem")
                .register(meterRegistry)
                .increment();
        return treinoMapper.toOutputDto(treino);
    }
}
