package br.com.menthoros.backend.events;

import java.util.UUID;

/**
 * Evento publicado quando um canal de treino (Garmin ou intervals.icu) é ativado para o atleta.
 *
 * <p>Publicado dentro da transação de ativação; consumidores DEVEM usar
 * {@code @TransactionalEventListener(phase = AFTER_COMMIT)}. Consumidor:
 * {@code IntervalsIcuCanalConectadoListener} (reenvio dos treinos que ficaram sem canal).
 *
 * @param atletaId atleta que conectou o canal
 * @param tenantId assessoria (tenant) do atleta
 */
public record CanalConectadoEvent(UUID atletaId, UUID tenantId) {
}
