package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.dto.input.PartialProposalConfirmInputDto;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.enums.MotivoPulo;

import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;

/**
 * O treino de hoje do atleta autenticado — modo treino. "Hoje" é no fuso do atleta.
 */
public interface AtletaTreinoHojeService {

    /**
     * @param atletaId atleta já resolvido do token
     * @return o planejado de hoje com alvos por etapa, ou vazio quando não há treino hoje
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException se o atleta não pertence ao tenant
     */
    Optional<TreinoHojeDto> getTreinoHoje(UUID atletaId);

    /**
     * "Não vou conseguir hoje": o planejado de hoje vai a {@code PERDIDO} com motivo (opcional) e
     * carimbo. Não cria {@code TreinoRealizado}; a reversão acontece quando um realizado vincula.
     *
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException      atleta fora do tenant
     * @throws br.com.menthoros.backend.exception.DomainRuleViolationException sem treino hoje, ou já realizado
     */
    TreinoHojeDto pularHoje(UUID atletaId, MotivoPulo motivo);

    /**
     * "Concluí o treino": fecha o planejado de hoje em {@code REALIZADO} com realizado vinculado.
     * Idempotente por planejado: já fechado com vínculo devolve o estado e o realizado existentes.
     *
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException      atleta fora do tenant
     * @throws br.com.menthoros.backend.exception.DomainRuleViolationException sem treino hoje, pulado, parcial ou realizado sem vínculo
     */
    TreinoHojeDto concluirHoje(UUID atletaId);

    /**
     * Parcial declarado: grava {@code PARCIAL} e a fração no planejado de hoje, sem criar realizado.
     * Repetir com a mesma fração é idempotente.
     *
     * @param input etapas concluídas ou duração feita; pode ser nulo quando o prescrito é zero
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException      atleta fora do tenant
     * @throws br.com.menthoros.backend.exception.DomainRuleViolationException sem treino hoje, estado que não aceita parcial, ou fração fora de (0, 1)
     */
    TreinoHojeDto declararParcialHoje(UUID atletaId, @Nullable ExecucaoParcialInputDto input);

    TreinoHojeDto confirmPartialProposal(UUID atletaId, PartialProposalConfirmInputDto input);

    TreinoHojeDto dismissPartialProposal(UUID atletaId, UUID plannedWorkoutId);

    TreinoHojeDto markPartialProposalShown(UUID atletaId, UUID plannedWorkoutId);
}
