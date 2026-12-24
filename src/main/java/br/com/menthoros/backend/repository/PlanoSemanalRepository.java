package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;


@Repository
public interface PlanoSemanalRepository extends JpaRepository<PlanoSemanal, UUID> {

    /**
     * Único ponto da regra "plano visível ao atleta": {@code APROVADO}, ou {@code AGUARDANDO_REVISAO}
     * reaberto (decisão P-01 mora aqui). Alias obrigatório: {@code ps}. Toda consulta de superfície do
     * atleta concatena esta constante; não reimplementar a regra em memória.
     */
    String VISIVEL_AO_ATLETA = """
            (ps.reviewStatus = br.com.menthoros.backend.enums.PlanoReviewStatus.APROVADO
             OR (ps.reviewStatus = br.com.menthoros.backend.enums.PlanoReviewStatus.AGUARDANDO_REVISAO
                 AND ps.motivoReabertura IS NOT NULL))
            """;

    Optional<PlanoSemanal> findPlanoSemanalByAtletaIdAndTreinosPlanejadosDataTreino(UUID id, LocalDate localDate);

    @Query("""
              select ps from PlanoSemanal ps
              where ps.atleta.id = :atletaId
                and :data between ps.semanaInicio and ps.semanaFim
            """)
    Optional<PlanoSemanal> findByAtletaIdAndSemana(@Param("atletaId") UUID atletaId,
                                                   @Param("data") LocalDate data);

    Optional<PlanoSemanal> findTopByAtletaIdOrderBySemanaInicioDesc(UUID atletaId);

    Optional<PlanoSemanal> findByAtletaIdAndSemanaInicioBetween(UUID atletaId, LocalDate with, LocalDate with1);

    boolean existsByAtletaIdAndSemanaInicioLessThanEqualAndSemanaFimGreaterThanEqualAndStatusNot(UUID atletaId, LocalDate hoje, LocalDate hoje1, PlanoStatus status);

    Optional<PlanoSemanal> findByAtletaIdAndSemanaInicio(UUID atletaId, LocalDate semanaInicio);

    /**
     * Indica se o atleta já possui um plano ATIVO (review status diferente de
     * REJEITADO) na semana alvo, dentro do tenant. Casa com o índice único
     * parcial {@code uk_plano_semanal_atleta_semana_ativo} — um plano rejeitado
     * não bloqueia a geração de um novo.
     */
    @Query("""
              select case when count(ps) > 0 then true else false end
              from PlanoSemanal ps
              where ps.atleta.id = :atletaId
                and ps.semanaInicio = :semanaInicio
                and ps.atleta.assessoria.id = :tenantId
                and ps.reviewStatus <> br.com.menthoros.backend.enums.PlanoReviewStatus.REJEITADO
            """)
    boolean existePlanoAtivoNaSemana(@Param("atletaId") UUID atletaId,
                                     @Param("semanaInicio") LocalDate semanaInicio,
                                     @Param("tenantId") UUID tenantId);

    Optional<PlanoSemanal> findTopByAtletaIdAndSemanaInicioBeforeAndStatusOrderBySemanaInicioDesc(
            UUID atletaId, LocalDate semanaInicio, PlanoStatus status);

    /**
     * Planos ativos de um atleta no tenant, do mais recente para o mais antigo.
     *
     * <p><b>Ativo exclui REJEITADO</b>, o mesmo predicado do índice único
     * {@code uk_plano_semanal_atleta_semana_ativo} (V52): o modelo de dados já define plano
     * rejeitado como não-ativo, e é por isso que ele permite um rejeitado e um novo na mesma
     * semana.</p>
     *
     * <p>A versão anterior filtrava só {@code status != CONCLUIDO} e devolvia {@code Optional} sem
     * ordenar nem limitar. Como {@code rejeitarPlano} mexe apenas em {@code reviewStatus} — o
     * {@code status} continua PLANEJADO —, rejeitar um plano e gerar outro deixava dois registros
     * casando a query: o Hibernate lançava {@code NonUniqueResultException} e
     * {@code GET /api/v1/planos/{atletaId}} respondia 500 no fluxo mais comum do produto.</p>
     *
     * <p>Retorna lista, não {@code Optional} — mesmo motivo da query de semanas correntes abaixo:
     * o chamador usa o primeiro, e sobreposição eventual degrada em escolha, não em 500. A ordem é
     * determinística sem desempate adicional porque o índice único já garante no máximo um ativo
     * por (atleta, semana).</p>
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria.id
     */
    @Query("""
                select ps from PlanoSemanal ps
                    where ps.atleta.id = :atletaId
                      and ps.assessoria.id = :tenantId
                      and ps.status != 'CONCLUIDO'
                      and ps.reviewStatus != 'REJEITADO'
                    order by ps.semanaInicio desc
            """)
    List<PlanoSemanal> findAtivosPorAtleta(@Param("atletaId") UUID atletaId,
                                            @Param("tenantId") UUID tenantId);

    /**
     * Semanas já encerradas ({@code CONCLUIDO}) de um atleta, da mais recente para a mais antiga.
     * O limite vem do {@link Pageable}: o chamador pede só as últimas N, nunca o histórico inteiro.
     *
     * <p>Exclui {@code REJEITADO}, o mesmo critério de {@link #findAtivosPorAtleta}: plano rejeitado
     * não representa a semana.</p>
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria.id
     */
    @Query("""
            select ps from PlanoSemanal ps
            where ps.atleta.id = :atletaId
              and ps.assessoria.id = :tenantId
              and ps.status = br.com.menthoros.backend.enums.PlanoStatus.CONCLUIDO
              and ps.reviewStatus <> br.com.menthoros.backend.enums.PlanoReviewStatus.REJEITADO
            order by ps.semanaInicio desc
            """)
    List<PlanoSemanal> findConcluidosPorAtleta(@Param("atletaId") UUID atletaId,
                                               @Param("tenantId") UUID tenantId,
                                               Pageable pageable);

    /**
     * Busca um PlanoSemanal filtrando por id e tenantId (assessoria.id).
     * Previne cross-tenant data leakage garantindo que o plano pertence ao tenant.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Query("SELECT ps FROM PlanoSemanal ps WHERE ps.id = :id AND ps.assessoria.id = :tenantId")
    Optional<PlanoSemanal> findByIdAndTenantId(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * Como {@link #findByIdAndTenantId}, com lock pessimista: serializa edição, exclusão, adição e
     * aprovação do mesmo plano (add-reopened-plan-workout-freeze, D7). Quem trava antes de ler o estado
     * de revisão nunca liga o marcador num plano que outra transação acabou de aprovar.
     *
     * Idempotent: YES — leitura. Side Effects: lock de linha até o fim da transação. Tenant-aware: YES.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ps FROM PlanoSemanal ps WHERE ps.id = :id AND ps.assessoria.id = :tenantId")
    Optional<PlanoSemanal> findByIdAndTenantIdForUpdate(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * Semana corrente de um atleta (plano cujo intervalo contém :hoje), tenant-scoped.
     * Retorna lista ordenada por semanaInicio desc — o chamador usa o primeiro — para ser
     * resiliente a eventual sobreposição de semanas (em vez de estourar como Optional).
     *
     * Idempotent: YES — leitura pura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            WHERE ps.atleta.id = :atletaId AND ps.assessoria.id = :tenantId
              AND :hoje BETWEEN ps.semanaInicio AND ps.semanaFim
            ORDER BY ps.semanaInicio DESC
            """)
    List<PlanoSemanal> findSemanaCorrente(@Param("atletaId") UUID atletaId,
                                          @Param("tenantId") UUID tenantId,
                                          @Param("hoje") LocalDate hoje);

    /**
     * Semanas correntes de TODOS os atletas do tenant numa única query (evita N+1 no lote/preview).
     * Faz fetch do atleta (usado fora de transação no lote). Ordena por semanaInicio desc para que,
     * em caso de sobreposição, o primeiro plano de cada atleta seja o mais recente.
     *
     * Idempotent: YES — leitura pura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            JOIN FETCH ps.atleta
            WHERE ps.assessoria.id = :tenantId
              AND :hoje BETWEEN ps.semanaInicio AND ps.semanaFim
            ORDER BY ps.semanaInicio DESC
            """)
    List<PlanoSemanal> findSemanasCorrentes(@Param("tenantId") UUID tenantId, @Param("hoje") LocalDate hoje);

    /**
     * Planos elegíveis ao fechamento automático (fallback): não CONCLUIDO e cuja semana terminou
     * há pelo menos a carência (semanaFim <= limiteCarencia), tenant-scoped.
     *
     * Idempotent: YES — leitura pura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            WHERE ps.assessoria.id = :tenantId
              AND ps.status <> br.com.menthoros.backend.enums.PlanoStatus.CONCLUIDO
              AND ps.semanaFim <= :limiteCarencia
            """)
    List<PlanoSemanal> findElegiveisFallback(@Param("tenantId") UUID tenantId,
                                             @Param("limiteCarencia") LocalDate limiteCarencia);

    /**
     * Busca o plano mais recente APROVADO de um atleta, restrito ao tenant.
     * Usado pelo endpoint GET /api/v1/planos/{atletaId} quando caller é ATLETA.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria.id explicitamente
     */
    Optional<PlanoSemanal> findTopByAtletaIdAndAssessoriaIdAndReviewStatusOrderBySemanaInicioDesc(
            UUID atletaId, UUID assessoriaId, PlanoReviewStatus reviewStatus);

    /**
     * Busca o plano mais recente visível ao atleta: `APROVADO`, ou `AGUARDANDO_REVISAO` reaberto
     * por uma prova (prova-no-plano-semanal, D4 — o atleta continua vendo a versão vigente com
     * o treino PROVA em vez de cair na semana anterior). A regra mora em {@link #VISIVEL_AO_ATLETA}:
     * um plano nunca aprovado fica invisível ao atleta nas consultas que usam essa constante — não é
     * uma garantia de toda leitura de plano ou treino.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria.id explicitamente
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            WHERE ps.atleta.id = :atletaId
              AND ps.assessoria.id = :tenantId
              AND """ + VISIVEL_AO_ATLETA + """
            ORDER BY ps.semanaInicio DESC
            """)
    List<PlanoSemanal> findVisiveisParaAtletaOrderBySemanaInicioDesc(
            @Param("atletaId") UUID atletaId, @Param("tenantId") UUID tenantId);

    /**
     * Localiza a semana aberta que contém {@code data}, para o gatilho de prova em semana já
     * gerada (prova-no-plano-semanal, D5). Diferente de {@code findByAtletaIdAndSemana}
     * (usado na geração): filtra tenant e exclui semana encerrada (`CONCLUIDO`) e plano
     * rejeitado — tocar um `REJEITADO` não faz sentido, ele já não representa a semana.
     *
     * Idempotent: YES — não altera dados.
     * Side Effects: lock PESSIMISTIC_WRITE na linha do plano até o fim da transação (D7); exige
     * transação ativa no chamador.
     * Tenant-aware: YES — filtra por assessoria.id explicitamente
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            WHERE ps.atleta.id = :atletaId
              AND ps.assessoria.id = :tenantId
              AND :data BETWEEN ps.semanaInicio AND ps.semanaFim
              AND ps.status <> br.com.menthoros.backend.enums.PlanoStatus.CONCLUIDO
              AND ps.reviewStatus <> br.com.menthoros.backend.enums.PlanoReviewStatus.REJEITADO
            """)
    // Só fluxos de escrita da prova usam esta busca; o lock os serializa com edição e aprovação (D7).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PlanoSemanal> findSemanaAbertaParaProva(
            @Param("atletaId") UUID atletaId, @Param("tenantId") UUID tenantId, @Param("data") LocalDate data);

    /**
     * Lista planos de um tenant com reviewStatus específico cuja semana ainda não encerrou
     * (semanaFim >= dataReferencia), ordenados por semanaInicio ASC.
     *
     * O filtro de data garante que apenas planos relevantes para a semana corrente
     * ou semanas futuras sejam retornados, excluindo histórico de semanas passadas.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Query("""
            SELECT ps FROM PlanoSemanal ps
            WHERE ps.assessoria.id = :tenantId
              AND ps.reviewStatus = :reviewStatus
              AND ps.semanaFim >= :dataReferencia
            ORDER BY ps.semanaInicio ASC
            """)
    List<PlanoSemanal> findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
            @Param("tenantId") UUID tenantId,
            @Param("reviewStatus") PlanoReviewStatus reviewStatus,
            @Param("dataReferencia") LocalDate dataReferencia);

    /**
     * Planos aprovados, vigentes ou futuros (semanaFim >= hoje), do atleta com ao menos um treino
     * exportável ainda {@code NAO_SINCRONIZADO} (DESCANSO nunca é exportado e não seleciona o
     * plano). Seleção do reenvio ao conectar um canal; cada plano é reenviado inteiro.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Query("""
            SELECT ps.id FROM PlanoSemanal ps
            WHERE ps.assessoria.id = :tenantId
              AND ps.atleta.id = :atletaId
              AND ps.reviewStatus = br.com.menthoros.backend.enums.PlanoReviewStatus.APROVADO
              AND ps.semanaFim >= :hoje
              AND EXISTS (
                  SELECT 1 FROM TreinoPlanejado tp
                  WHERE tp.planoSemanal = ps
                    AND tp.tenantId = :tenantId
                    AND tp.statusSincronizacao = br.com.menthoros.backend.enums.StatusSincronizacao.NAO_SINCRONIZADO
                    AND tp.tipoTreino <> br.com.menthoros.backend.enums.TipoTreino.DESCANSO)
            ORDER BY ps.semanaInicio ASC
            """)
    List<UUID> findIdsAprovadosVigentesComTreinoNaoSincronizado(
            @Param("tenantId") UUID tenantId,
            @Param("atletaId") UUID atletaId,
            @Param("hoje") LocalDate hoje);

    /**
     * Confere o status do plano no momento do envio (fix-push-resend-disconnected): o reenvio ao
     * conectar canal roda depois da seleção, e o coach pode ter reaberto o plano nesse meio.
     *
     * Idempotent: YES · Side Effects: NONE · Tenant-aware: YES
     */
    boolean existsByIdAndAssessoriaIdAndReviewStatus(UUID id, UUID assessoriaId,
                                                     PlanoReviewStatus reviewStatus);

    /**
     * Busca o plano mais recente do atleta cuja semana ainda não encerrou (semanaFim >= hoje),
     * independente do reviewStatus. Usado no perfil do atleta para o coach.
     *
     * <p>Rejeitar e regenerar deixa dois planos na mesma semana; sem o desempate, o banco devolvia
     * qualquer um e a aba Plano sumia com o aprovado. O índice {@code uk_plano_semanal_atleta_semana_ativo}
     * garante no máximo um não-rejeitado por semana, então basta descartar o rejeitado quando ele
     * existe. Filtro e não ORDER BY: o Postgres recusa expressão no ORDER BY de um SELECT DISTINCT.
     *
     * <p>O filtro usa CURRENT_DATE do banco (não LocalDate.now() em Java) para evitar divergência
     * de fuso horário entre servidor e banco na virada de semana.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE.
     * Tenant-aware: YES — filtra por assessoria.id.
     *
     * <p>{@code treinoRealizado} (e as sensações, coleção EAGER dele) vêm em fetch join: o vínculo é o
     * lado inverso de um {@code @OneToOne}, que o Hibernate resolve com um SELECT por treino
     * planejado quando não vem na consulta.
     */
    @Query("""
       SELECT DISTINCT ps FROM PlanoSemanal ps
       LEFT JOIN FETCH ps.treinosPlanejados tp
       LEFT JOIN FETCH tp.treinoRealizado tr
       LEFT JOIN FETCH tr.sensacoes
       WHERE ps.atleta.id = :atletaId
         AND ps.assessoria.id = :assessoriaId
         AND ps.semanaFim >= CURRENT_DATE
         AND NOT (ps.reviewStatus = br.com.menthoros.backend.enums.PlanoReviewStatus.REJEITADO
                  AND EXISTS (SELECT 1 FROM PlanoSemanal outro
                              WHERE outro.atleta.id = ps.atleta.id
                                AND outro.assessoria.id = ps.assessoria.id
                                AND outro.semanaInicio = ps.semanaInicio
                                AND outro.reviewStatus <> br.com.menthoros.backend.enums.PlanoReviewStatus.REJEITADO))
       ORDER BY ps.semanaInicio DESC
       LIMIT 1
       """)
    Optional<PlanoSemanal> findMostRecentRelevantPlano(@Param("atletaId") UUID atletaId,
                                                       @Param("assessoriaId") UUID assessoriaId);

    /**
     * Busca PlanoSemanal por id e tenant com JOIN FETCH de atleta e assessoria.
     * Necessário para que o @PrePersist de TreinoPlanejado derive atleta e tenantId
     * sem LazyInitializationException fora da sessão JPA.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Query("""
            SELECT p FROM PlanoSemanal p
            JOIN FETCH p.atleta
            JOIN FETCH p.assessoria
            WHERE p.id = :id
              AND p.assessoria.id = :tenantId
            """)
    Optional<PlanoSemanal> findByIdWithDependenciesAndTenant(@Param("id") UUID id,
                                                             @Param("tenantId") UUID tenantId);

    /**
     * Valida se um PlanoSemanal pertence a um tenant específico.
     * Usado pelo TenantValidationAspect para validação de isolamento.
     */
    @Query("""
       SELECT CASE WHEN COUNT(ps) > 0 THEN true ELSE false END FROM PlanoSemanal ps
       WHERE ps.id = :id AND ps.atleta.assessoria.id = :tenantId
       """)
    boolean existsByIdAndAtleta_TenantId(@Param("id") UUID id, @Param("tenantId") UUID tenantId);
}
