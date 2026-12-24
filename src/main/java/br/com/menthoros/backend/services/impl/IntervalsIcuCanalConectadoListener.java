package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.events.CanalConectadoEvent;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Ao conectar um canal (Garmin ou intervals.icu), reenvia os planos aprovados vigentes ou futuros
 * que ficaram com treino {@code NAO_SINCRONIZADO} por falta de canal (fix-push-resend-disconnected).
 *
 * <p>Cada plano selecionado é reenviado inteiro por
 * {@link IntervalsIcuPushListener#reprocessarPlano}: o treino pendente é criado e o já sincronizado
 * sai como update pelo id armazenado. A fila de retry do scheduler não é tocada.
 *
 * <p><b>Idempotente:</b> YES — o push converge pelo {@code externalId} determinístico e pelo claim.
 * <p><b>Side Effects:</b> chamadas HTTP externas e atualização dos treinos, via
 * {@code reprocessarPlano}.
 * <p><b>Tenant-aware:</b> YES — atleta e planos são resolvidos com {@code event.tenantId()}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IntervalsIcuCanalConectadoListener {

    private final AtletaRepository atletaRepository;
    private final PlanoSemanalRepository planoSemanalRepository;
    private final AtletaHojeResolver atletaHojeResolver;
    private final IntervalsIcuPushListener pushListener;

    @Async("intervalsIcuPushExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCanalConectado(CanalConectadoEvent event) {
        UUID atletaId = event.atletaId();
        UUID tenantId = event.tenantId();

        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId).orElse(null);
        if (atleta == null) {
            log.warn("Reenvio ao conectar canal abortado: atleta {} não encontrado no tenant {}", atletaId, tenantId);
            return;
        }

        // Fuso do atleta, não o da JVM (UTC no Railway): no domingo à noite o plano da semana
        // vigente sairia da seleção.
        LocalDate hoje = atletaHojeResolver.hojeDe(atleta);
        List<UUID> planoIds = planoSemanalRepository
                .findIdsAprovadosVigentesComTreinoNaoSincronizado(tenantId, atletaId, hoje);

        for (UUID planoId : planoIds) {
            // A seleção acima é anterior ao envio (fila, um plano por vez): plano reaberto nesse meio
            // não vai ao relógio.
            if (!planoSemanalRepository.existsByIdAndAssessoriaIdAndReviewStatus(
                    planoId, tenantId, PlanoReviewStatus.APROVADO)) {
                log.info("Reenvio ao conectar canal pulou o plano {} (atleta {}): não está mais aprovado",
                        planoId, atletaId);
                continue;
            }
            try {
                pushListener.reprocessarPlano(planoId, atletaId, tenantId);
            } catch (Exception e) {
                log.error("Reenvio ao conectar canal falhou no plano {} (atleta {}): {}", planoId, atletaId,
                        e.getMessage(), e);
            }
        }
    }
}
