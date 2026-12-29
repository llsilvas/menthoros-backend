package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TreinoPlanejadoRepository extends BaseRepository<TreinoPlanejado, UUID>{

    /**
     * Treino em revisão não chega ao atleta (add-reopened-plan-workout-freeze, D4). Complementa
     * {@link PlanoSemanalRepository#VISIVEL_AO_ATLETA}, que decide pelo plano; esta decide pelo treino.
     * Alias obrigatório: {@code tp}.
     */
    String TREINO_VISIVEL_AO_ATLETA = " tp.revisaoPendente = false ";

    /**
     * Dos planejados informados, os do atleta que passam nos dois níveis de visibilidade, qualquer que
     * seja a data (fix-athlete-activity-link-visibility, D6 (a)). Projeção de id: carregar a entidade
     * dispararia um select por planejado pelo inverso {@code @OneToOne} LAZY.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra pela assessoria do plano
     */
    @Query("""
       select tp.id from TreinoPlanejado tp
       join tp.planoSemanal ps
       where tp.id in :ids
         and tp.atleta.id = :atletaId
         and ps.assessoria.id = :tenantId
         and """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         and """ + TREINO_VISIVEL_AO_ATLETA + """
       """)
    List<UUID> findIdsVisiveisAoAtleta(@Param("atletaId") UUID atletaId,
                                       @Param("tenantId") UUID tenantId,
                                       @Param("ids") Collection<UUID> ids);

    /**
     * Dias da janela com planejado do atleta visível nos dois níveis, devido (tipo diferente de
     * {@code DESCANSO}) e sem nenhum realizado vinculado, cancelado inclusive (D6 (b), D7 passo 4, Q12).
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra pela assessoria do plano
     */
    @Query("""
       select distinct tp.dataTreino from TreinoPlanejado tp
       join tp.planoSemanal ps
       where tp.atleta.id = :atletaId
         and ps.assessoria.id = :tenantId
         and tp.dataTreino between :dataInicio and :dataFim
         and tp.tipoTreino <> br.com.menthoros.backend.enums.TipoTreino.DESCANSO
         and not exists (select 1 from TreinoRealizado tr where tr.treinoPlanejado = tp)
         and """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         and """ + TREINO_VISIVEL_AO_ATLETA + """
       """)
    List<LocalDate> findDiasComPlanejadoLivreVisivel(@Param("atletaId") UUID atletaId,
                                                     @Param("tenantId") UUID tenantId,
                                                     @Param("dataInicio") LocalDate dataInicio,
                                                     @Param("dataFim") LocalDate dataFim);
    List<TreinoPlanejado> findByAtletaId(UUID atletaId);

    @Query("SELECT COUNT(tp) FROM TreinoPlanejado tp WHERE tp.planoSemanal.id = :planoId AND tp.tenantId = :tenantId")
    long countByPlanoSemanalIdAndTenantId(@Param("planoId") UUID planoId, @Param("tenantId") UUID tenantId);

    Optional<TreinoPlanejado> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<TreinoPlanejado> findByIdAndPlanoSemanalIdAndTenantId(UUID id, UUID planoSemanalId, UUID tenantId);

    @Query("""
       SELECT tp FROM TreinoPlanejado tp
       WHERE tp.planoSemanal.id = :planoId
         AND tp.tenantId = :tenantId
         AND tp.statusTreino = br.com.menthoros.backend.enums.TreinoExecucaoStatus.PENDENTE
         AND tp.dataTreino <= :hoje
       """)
    List<TreinoPlanejado> findPendentesAteHojeDoPlano(@Param("planoId") UUID planoId,
                                                      @Param("tenantId") UUID tenantId,
                                                      @Param("hoje") LocalDate hoje);

    @Query("""
       select tp from TreinoPlanejado tp
       where tp.atleta.id = :atletaId
         and tp.dataTreino = :data
         and (:tipoTreino is null or tp.tipoTreino = :tipoTreino)
       """)
    Optional<TreinoPlanejado> matchByAtletaAndDateAndType(@Param("atletaId") UUID atletaId,
                                                          @Param("data") LocalDate data,
                                                          @Param("tipoTreino") TipoTreino tipoTreino);

    /**
     * Sem predicado de aprovação do plano — não usar em superfície do atleta (use
     * {@link #findVisiveisParaAtletaNoPeriodo}). Serve ao treinador e aos processos do sistema.
     */
    @Query("""
       select tp from TreinoPlanejado tp
       where tp.atleta.id = :atletaId
         and tp.dataTreino between :dataInicio and :dataFim
       order by tp.dataTreino ASC, tp.criadoEm ASC, tp.id ASC
       """)
    List<TreinoPlanejado> findByAtletaIdAndDataBetween(@Param("atletaId") UUID atletaId,
                                                        @Param("dataInicio") LocalDate dataInicio,
                                                        @Param("dataFim") LocalDate dataFim);

    /**
     * Treinos do atleta no período cujo plano é visível a ele
     * ({@link PlanoSemanalRepository#VISIVEL_AO_ATLETA}). Mesma ordenação de
     * {@link #findByAtletaIdAndDataBetween}, para não mudar qual treino é "o primeiro".
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria do plano explicitamente
     */
    @Query("""
       select tp from TreinoPlanejado tp
       join tp.planoSemanal ps
       where tp.atleta.id = :atletaId
         and ps.assessoria.id = :tenantId
         and tp.dataTreino between :dataInicio and :dataFim
         and """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         and """ + TREINO_VISIVEL_AO_ATLETA + """
       order by tp.dataTreino ASC, tp.criadoEm ASC, tp.id ASC
       """)
    List<TreinoPlanejado> findVisiveisParaAtletaNoPeriodo(@Param("atletaId") UUID atletaId,
                                                          @Param("tenantId") UUID tenantId,
                                                          @Param("dataInicio") LocalDate dataInicio,
                                                          @Param("dataFim") LocalDate dataFim);

    /**
     * Treino do atleta por id, só se o plano é visível a ele e o treino não está congelado (mesmos
     * predicados de {@link #findVisiveisParaAtletaNoPeriodo}). Vazio não diz se o treino existe.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria do plano explicitamente
     */
    @Query("""
       select tp from TreinoPlanejado tp
       join fetch tp.planoSemanal ps
       where tp.id = :treinoId
         and tp.atleta.id = :atletaId
         and ps.assessoria.id = :tenantId
         and """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         and """ + TREINO_VISIVEL_AO_ATLETA + """
       """)
    Optional<TreinoPlanejado> findVisivelParaAtleta(@Param("treinoId") UUID treinoId,
                                                    @Param("atletaId") UUID atletaId,
                                                    @Param("tenantId") UUID tenantId);

    /**
     * Só trava a linha do planejado ({@code FOR NO KEY UPDATE}), sem carregar nada, para quem já tem
     * o {@code TreinoPlanejado} no contexto e precisa relê-lo depois da trava com
     * {@code EntityManager.refresh(tp)} (fix-athlete-partial-execution, D18; mesmo padrão de
     * {@code AtletaRepository.lockRow}). A ordem é o ponto: trava, e só então o refresh lê o estado
     * commitado. Sem {@code @Transactional}: só trava dentro de uma transação do chamador.
     * Tenant-aware: YES.
     */
    @Query(value = "select id from tb_treino_planejado where id = :id and tenant_id = :tenantId for no key update",
            nativeQuery = true)
    Optional<UUID> lockRow(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * {@code true} se o treino existe no tenant e o plano dele é visível ao atleta
     * ({@link PlanoSemanalRepository#VISIVEL_AO_ATLETA}). Gate das escritas por ID de quem não é
     * treinador (fix-athlete-visibility-predicate D6).
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES — filtra por assessoria do plano explicitamente
     */
    @Query("""
       select count(tp) > 0 from TreinoPlanejado tp
       join tp.planoSemanal ps
       where tp.id = :treinoId
         and ps.assessoria.id = :tenantId
         and """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         and """ + TREINO_VISIVEL_AO_ATLETA + """
       """)
    boolean existsVisivelParaAtleta(@Param("treinoId") UUID treinoId, @Param("tenantId") UUID tenantId);

    /** Treinos planejados de todos os atletas de um tenant num intervalo (calendário do coach). */
    @Query("""
       select tp from TreinoPlanejado tp
       join fetch tp.atleta a
       where a.assessoria.id = :tenantId
         and tp.dataTreino between :dataInicio and :dataFim
       order by tp.dataTreino ASC
       """)
    List<TreinoPlanejado> findByTenantAndDataBetween(@Param("tenantId") UUID tenantId,
                                                      @Param("dataInicio") LocalDate dataInicio,
                                                      @Param("dataFim") LocalDate dataFim);

    @Query("""
       SELECT COUNT(tp) FROM TreinoPlanejado tp
       WHERE tp.atleta.id = :atletaId
         AND tp.dataTreino >= :weekStart
         AND tp.dataTreino <= :weekEnd
       """)
    Integer countPlannedTrainings(@Param("atletaId") UUID atletaId,
                                  @Param("weekStart") LocalDate weekStart,
                                  @Param("weekEnd") LocalDate weekEnd);

    /**
     * Busca o primeiro TreinoPlanejado sem realizado vinculado para best-effort match no registro manual.
     * Filtra por atleta, data, tipo e status elegível (PENDENTE ou PERDIDO).
     *
     * <p>Ordena {@code prova IS NOT NULL} primeiro (prova-no-plano-semanal, 4.3): quando o atleta
     * registra tipo {@code PROVA} e o coach também adicionou um treino {@code PROVA} simulado no
     * mesmo dia (sem prova vinculada), o vínculo real da prova não pode perder para o simulado só
     * por ter sido criado antes. Dentro de cada grupo, o mais antigo primeiro.
     *
     * <p>Só casa treino de plano visível ao atleta ({@link PlanoSemanalRepository#VISIVEL_AO_ATLETA},
     * fix-athlete-visibility-predicate D7): o filtro age antes da ordenação, então um planejado de plano
     * em revisão nunca é vinculado, nem quando é o {@code PROVA} vinculado ou o mais antigo.
     */
    @Query("""
       SELECT tp FROM TreinoPlanejado tp
       JOIN tp.planoSemanal ps
       WHERE tp.atleta.id = :atletaId
         AND tp.atleta.assessoria.id = :tenantId
         AND tp.dataTreino = :data
         AND tp.tipoTreino = :tipo
         AND tp.treinoRealizado IS NULL
         AND tp.statusTreino IN :statuses
         AND """ + PlanoSemanalRepository.VISIVEL_AO_ATLETA + """
         AND """ + TREINO_VISIVEL_AO_ATLETA + """
       ORDER BY (CASE WHEN tp.prova IS NOT NULL THEN 0 ELSE 1 END) ASC, tp.criadoEm ASC
       LIMIT 1
       """)
    Optional<TreinoPlanejado> findFirstForManualMatch(@Param("atletaId") UUID atletaId,
                                                       @Param("tenantId") UUID tenantId,
                                                       @Param("data") LocalDate data,
                                                       @Param("tipo") TipoTreino tipo,
                                                       @Param("statuses") List<TreinoExecucaoStatus> statuses);

    /**
     * Busca treinos planejados de um atleta a partir de uma data, com treinoRealizado em JOIN FETCH
     * para evitar N+1 no cálculo de aderência semanal.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE.
     * Tenant-aware: YES — filtra por tenantId direto no TreinoPlanejado (herdado de TreinoBase).
     */
    @Query("""
       SELECT tp FROM TreinoPlanejado tp
       LEFT JOIN FETCH tp.treinoRealizado
       WHERE tp.atleta.id = :atletaId
         AND tp.tenantId = :tenantId
         AND tp.dataTreino >= :dataInicio
       ORDER BY tp.dataTreino ASC
       """)
    List<TreinoPlanejado> findComRealizadoByAtletaAndPeriodo(@Param("atletaId") UUID atletaId,
                                                              @Param("tenantId") UUID tenantId,
                                                              @Param("dataInicio") LocalDate dataInicio);

    /**
     * Mesma consulta de {@link #findComRealizadoByAtletaAndPeriodo}, com limite superior explícito
     * em {@code dataTreino}. Usar quando o período inclui a semana corrente (ainda em andamento):
     * sem o limite, treinos planejados para dias futuros da semana entram no denominador da
     * aderência antes de o atleta ter tido a chance de realizá-los, deflacionando o percentual.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE.
     * Tenant-aware: YES — filtra por tenantId direto no TreinoPlanejado (herdado de TreinoBase).
     */
    @Query("""
       SELECT tp FROM TreinoPlanejado tp
       LEFT JOIN FETCH tp.treinoRealizado
       WHERE tp.atleta.id = :atletaId
         AND tp.tenantId = :tenantId
         AND tp.dataTreino >= :dataInicio
         AND tp.dataTreino <= :dataFim
       ORDER BY tp.dataTreino ASC
       """)
    List<TreinoPlanejado> findComRealizadoByAtletaAndPeriodoAteData(@Param("atletaId") UUID atletaId,
                                                                     @Param("tenantId") UUID tenantId,
                                                                     @Param("dataInicio") LocalDate dataInicio,
                                                                     @Param("dataFim") LocalDate dataFim);

    /**
     * Valida se um TreinoPlanejado pertence a um tenant específico.
     * Usado pelo TenantValidationAspect para validação de isolamento.
     *
     * Porquê usar query customizada?
     * - Evita N+1 queries
     * - Usa índices do banco
     * - Retorna apenas booleano (leve)
     */
    @Query("""
       SELECT CASE WHEN COUNT(tp) > 0 THEN true ELSE false END FROM TreinoPlanejado tp
       WHERE tp.id = :id AND tp.atleta.assessoria.id = :tenantId
       """)
    boolean existsByIdAndAtleta_TenantId(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * Treinos planejados aguardando retry do push para o intervals.icu. NUNCA inclui
     * {@code SINCRONIZANDO} (treino sendo processado agora pelo listener ou por outro worker
     * deste scheduler) nem {@code PENDENTE}/{@code NAO_SINCRONIZADO} (treino recém-aprovado ainda
     * não tocado pelo listener) — a precedência do listener sobre o retry é uma invariante de
     * segurança do fluxo de push (spec 3.3 + 8.2): tocar esses estados aqui duplicaria o
     * processamento de um treino que outro worker já reclamou.
     */
    @Query("""
        SELECT t FROM TreinoPlanejado t
        JOIN FETCH t.atleta a
        JOIN FETCH a.assessoria
        JOIN FETCH t.planoSemanal
        WHERE t.statusSincronizacao IN (br.com.menthoros.backend.enums.StatusSincronizacao.AGUARDANDO_RETRY,
                                        br.com.menthoros.backend.enums.StatusSincronizacao.ERRO_TEMPORARIO,
                                        br.com.menthoros.backend.enums.StatusSincronizacao.ERRO_LIMITE_RATE)
          AND t.revisaoPendente = false
        """)
    List<TreinoPlanejado> findAllAguardandoRetryIntervalsIcu();

    /**
     * Treinos de um plano semanal, tenant-scoped — usado pelo listener de push do intervals.icu
     * para orquestrar sem percorrer a coleção lazy do plano fora de sessão (o reload fresco de
     * cada treino acontece na TX própria do IntervalsIcuPushProcessor).
     */
    List<TreinoPlanejado> findAllByPlanoSemanalIdAndTenantId(UUID planoSemanalId, UUID tenantId);
}
