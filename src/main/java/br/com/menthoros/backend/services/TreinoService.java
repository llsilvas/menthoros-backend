package br.com.menthoros.backend.services;


import br.com.menthoros.backend.dto.input.TreinoManualInputDto;
import br.com.menthoros.backend.dto.input.TreinoRealizadoInputDto;
import br.com.menthoros.backend.dto.llm.TreinoPlanejadoLlmDto;
import br.com.menthoros.backend.dto.output.ResumoSemanalTreinoDto;
import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import jakarta.validation.Valid;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface TreinoService {

    int MAX_JANELA_DIAS = 30;

    TreinoRealizado addTreino(UUID treinoPlanejadoId, TreinoRealizadoInputDto treinoRealizadoInputDto);

    TreinoRealizadoOutputDto updateTreino(UUID id, TreinoRealizadoInputDto treinoRealizadoInputDto);

    void deleteTreino(UUID id);

    /**
     * Busca um treino realizado por id, no escopo do tenant corrente, para o detalhe do coach.
     *
     * Idempotent: YES — leitura, sem mutação.
     * Side Effects: NONE
     * Tenant-aware: YES — via TenantContext.getRequiredTenantId() + findByIdAndTenantId.
     *
     * @param id id do treino realizado
     * @return o DTO do treino realizado (inclui métricas derivadas como o decoupling)
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException se não existir no tenant
     */
    TreinoRealizadoOutputDto getTreinoById(UUID id);

    void gravarTreino(UUID atletaId, TreinoPlanejadoLlmDto planoSemanalOutputDto);

    TreinoRealizadoOutputDto lancarTreino(UUID atletaId, @Valid TreinoRealizadoInputDto treinoRealizadoInputDto);

    void marcarTreinoPerdido(UUID treinoPlanejadoId);

    /**
     * Marca em lote como PERDIDO os treinos planejados informados e recalcula o status do plano UMA vez
     * ao final — evitando o N+1 de chamar {@link #marcarTreinoPerdido(UUID)} por treino.
     *
     * <p>Defensivo: só marca os que ainda estão PENDENTE (treinos em outro status são ignorados
     * silenciosamente, nunca sobrescritos) e valida que o {@code plano} pertence ao tenant corrente.
     *
     * <p><b>Idempotent:</b> YES (lista vazia / sem PENDENTE é no-op). <b>Side Effects:</b> Database update
     * (treinos + status do plano). <b>Tenant-aware:</b> YES (valida o tenant do plano).
     *
     * @param plano   plano dono dos treinos (recalculado ao final)
     * @param treinos treinos a marcar como PERDIDO (apenas os PENDENTE são afetados)
     * @throws org.springframework.security.access.AccessDeniedException se o plano não é do tenant corrente
     */
    void marcarTreinosPerdidos(PlanoSemanal plano, List<TreinoPlanejado> treinos);

    ResumoSemanalTreinoDto getResumoSemanal(UUID atletaId, LocalDate targetDate);

    /**
     * Registra treino executado manualmente pelo próprio atleta.
     * Idempotent: NO. Side Effects: Database insert + TreinoRegistradoEvent + TSB update. Tenant-aware: YES.
     *
     * @param atletaId ID do atleta (resolvido do JWT no controller)
     * @param input    dados do treino manual
     * @return treino salvo como DTO
     * @throws br.com.menthoros.backend.exception.DomainNotFoundException      se atletaId não pertence ao tenant
     * @throws br.com.menthoros.backend.exception.DomainRuleViolationException se data anterior a 7 dias
     */
    TreinoRealizadoOutputDto registrarTreinoManualAtleta(UUID atletaId, TreinoManualInputDto input);

    /**
     * "Concluí o treino" sem realizado no dia: cria o realizado com tipo, duração e distância
     * prescritas do planejado (fonte MANUAL, criado pelo atleta) e fecha o planejado com
     * {@link #vincularPlanejado}. Participa da transação do chamador, que trava o planejado antes.
     *
     * <p><b>Idempotent:</b> NO — cria um realizado a cada chamada; a idempotência por planejado é do chamador.
     * <p><b>Side Effects:</b> insert em tb_treino_realizado (via seam de ingestão, com evento e carga) e
     * update do planejado, do plano semanal e da prova.
     * <p><b>Tenant-aware:</b> YES — o tenant vem do atleta já validado pelo chamador.
     */
    TreinoRealizado registrarConclusaoDoPlanejado(Atleta atleta, TreinoPlanejado planejado, LocalDate data);

    /**
     * Fecha o planejado com um realizado já persistido: {@code REALIZADO}, pulo limpo, vínculo,
     * plano semanal recalculado e resultado da prova. Mesmo bloco do registro manual com match.
     *
     * <p><b>Idempotent:</b> YES — revincular o mesmo par não muda o estado.
     * <p><b>Side Effects:</b> update do planejado, do realizado (vínculo), do plano semanal e da prova.
     * <p><b>Tenant-aware:</b> NO — o chamador garante que os dois são do mesmo atleta e tenant.
     */
    void vincularPlanejado(TreinoPlanejado planejado, TreinoRealizado realizado);

    /**
     * Lista treinos realizados recentes do atleta, ordenados por data DESC.
     * Idempotent: YES. Side Effects: NONE. Tenant-aware: YES.
     *
     * @param atletaId ID do atleta
     * @param dias     janela de consulta (limitado a 30 internamente)
     * @return lista de treinos realizados no período
     */
    List<TreinoRealizadoOutputDto> listarTreinosRecentes(UUID atletaId, int dias);
}
