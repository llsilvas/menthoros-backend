package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.enums.MotivoPulo;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Declaração de pulo de um treino da semana pelo próprio atleta, inclusive de dia passado
 * (fix-weekly-close-jump-reason). "Hoje" e janela no fuso do atleta.
 */
public interface AtletaPuloRetroativoService {

    /**
     * Declara o pulo: {@code PENDENTE} vai a {@code PERDIDO}; {@code PERDIDO} só recebe carimbo e
     * motivo. Uma segunda declaração troca o motivo e mantém o primeiro carimbo. Grava só o treino.
     *
     * @param atletaId atleta já resolvido do token
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException      atleta fora do tenant, ou
     *         treino inexistente, de outro atleta, de plano não visível ou congelado
     * @throws br.com.menthoros.backend.exception.DomainRuleViolationException treino futuro, janela
     *         encerrada ou estado que não aceita declaração
     * @throws org.springframework.dao.OptimisticLockingFailureException       segunda perda do conflito
     */
    TreinoPlanejadoOutputDto pular(UUID atletaId, UUID treinoPlanejadoId, @Nullable MotivoPulo motivo);
}
