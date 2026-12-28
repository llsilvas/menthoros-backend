package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.ReporteLesaoOutputDto;
import br.com.menthoros.backend.enums.ClearanceSignal;

import java.util.UUID;

/**
 * Reporte de lesão e pedido de liberação (add-injury-clearance-flow). Todas as escritas leem o atleta com
 * {@code SELECT ... FOR UPDATE} (D7, ADR-0016) e fazem {@code @CacheEvict} de {@code atletas},
 * {@code atletas-list} e {@code metadados-atleta} (D5). O chamador dos endpoints {@code /me} resolve o
 * atleta <strong>fora</strong> da transação do serviço e passa só o {@code atletaId}: dentro de uma
 * transação aberta o resolver carrega o {@code Atleta} e a trava devolveria a instância velha.
 *
 * <p>{@code author_user_id} sai do {@code sub} do JWT, nunca do {@code atleta_id}.</p>
 */
public interface InjuryClearanceService {

    /**
     * Reporte do atleta. Sem lesão ativa grava {@code temLesao = true} e a descrição (obrigatória); com lesão
     * ativa não altera o estado e cancela o pedido {@code PENDING}, se houver.
     * Idempotent: NÃO — cada chamada grava um evento {@code REPORTED}.
     * Side Effects: {@code tb_atleta} (sem lesão ativa) e {@code tb_injury_event}. Tenant-aware: YES.
     */
    ReporteLesaoOutputDto report(UUID atletaId, String descricao);

    /**
     * Pedido de liberação do atleta; nunca altera {@code temLesao}.
     * Idempotent: NÃO — {@code 409 PEDIDO_JA_PENDENTE} com pedido aberto. Side Effects: {@code tb_injury_event}.
     * Tenant-aware: YES.
     */
    void requestClearance(UUID atletaId, ClearanceSignal tipo);

    /**
     * Liberação pelo treinador, com ou sem pedido. Exige a ciência dos reportes pendentes.
     * Idempotent: NÃO — sem lesão ativa, {@code 409 SEM_LESAO_ATIVA}. Side Effects: {@code tb_atleta},
     * {@code tb_injury_event}. Tenant-aware: YES.
     */
    void confirm(UUID atletaId, String observacao);

    /**
     * Recusa do pedido pendente; a lesão continua ativa.
     * Idempotent: NÃO — sem pedido {@code PENDING}, {@code 409 SEM_PEDIDO_PENDENTE}.
     * Side Effects: {@code tb_injury_event}. Tenant-aware: YES.
     */
    void decline(UUID atletaId, String observacao);

    /**
     * Ciência do treinador: uma só cobre todos os {@code REPORTED} pendentes do episódio.
     * Idempotent: SIM — sem reporte em aberto não grava evento. Side Effects: {@code tb_injury_event}.
     * Tenant-aware: YES.
     */
    void acknowledge(UUID atletaId);

    /**
     * Liberação feita pelo cadastro (PUT do atleta, {@code temLesao true → false}): confere a ciência dos
     * reportes, resolve o pedido {@code PENDING} como {@code CONFIRMED} e grava o {@code CLEARED} do treinador.
     * Roda na transação do chamador, que já leu o atleta com a trava; não aplica a regra de liberação.
     * Idempotent: NÃO. Side Effects: {@code tb_injury_event}. Tenant-aware: YES.
     *
     * @throws br.com.menthoros.backend.exception.DomainConflictCodeException {@code LESAO_REPORTADA_NAO_VISTA}
     */
    void registrarLiberacaoPeloCadastro(br.com.menthoros.backend.entity.Atleta atleta);

    /**
     * Encerra o pedido de liberação em aberto quando o treinador registra a lesão de novo, como o reporte
     * do atleta. Não cria evento. Roda na transação do chamador, que já leu o atleta com a trava.
     * Idempotent: SIM. Side Effects: {@code tb_injury_event}. Tenant-aware: YES.
     */
    void cancelarPedidoDeLiberacao(br.com.menthoros.backend.entity.Atleta atleta);

    /**
     * Anula o texto livre de lesão do atleta que sai (exclusão): {@code tb_injury_event.text} e os campos
     * {@code descricaoLesao}/{@code historicoLesoes} do rascunho de onboarding. Os campos de {@code tb_atleta}
     * ficam com o chamador. Roda na transação do chamador, que já leu o atleta com a trava.
     * Idempotent: SIM — repetir não muda nada. Side Effects: {@code tb_injury_event},
     * {@code tb_perfil_onboarding_atleta}. Tenant-aware: YES.
     */
    void anonimizarTextos(java.util.UUID atletaId);
}
