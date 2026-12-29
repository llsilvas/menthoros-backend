package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.repository.projection.DistanciaDiaProjection;
import br.com.menthoros.backend.repository.projection.GpsTraceView;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.PagingAndSortingRepository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface TreinoRealizadoRepository extends PagingAndSortingRepository<TreinoRealizado, UUID> {

    Optional<TreinoRealizado> findById(UUID id);

    Optional<TreinoRealizado> findByIdAndTenantId(UUID id, UUID tenantId);

    /**
     * Trajeto GPS e modelo de um treino do atleta (add-activity-gps-trace, D4): tenant e dono no
     * WHERE, projeção de duas colunas — não carrega a entidade.
     */
    @Query("""
            select t.gpsTrace as gpsTrace, t.deviceName as deviceName
            from TreinoRealizado t
            where t.id = :id and t.tenantId = :tenantId and t.atleta.id = :atletaId
            """)
    Optional<GpsTraceView> findGpsTrace(@Param("id") UUID id, @Param("atletaId") UUID atletaId,
                                        @Param("tenantId") UUID tenantId);

    TreinoRealizado save(TreinoRealizado entity);

    List<TreinoRealizado> findByAtletaIdOrderByDataTreinoAsc(UUID atletaId);

    Optional<TreinoRealizado> findByFonteDadosAndExternalId(FonteDados fonte, String externalId);

    Optional<TreinoRealizado> findByExternalIdAndAtletaId(String externalId, UUID atletaId);

    /**
     * Chave real da constraint {@code uk_treino_realizado_tenant_fonte_external} (V29).
     *
     * <p>{@code @EntityGraph} carrega {@code etapasRealizadas} (LAZY) na mesma query — achado do
     * smoke do Bloco 7 (intervals-icu-activity-ingestion): o passo 0 (dedup) de
     * {@code IntervalsIcuActivityIngestionServiceImpl} chama este método fora de transação
     * (orquestrador deliberadamente não-transacional) e mapeia o resultado direto para DTO; sem o
     * fetch eager, {@code TreinoMapperImpl.toOutputDto} → {@code DecouplingCalculatorService}
     * acessa a coleção lazy e lança {@code LazyInitializationException} sempre que
     * {@code open-in-view=false} (perfil {@code dev}, produção).
     *
     * <p>{@code sensacoes} está na lista pelo mesmo motivo, achado no DoR de
     * {@code athlete-training-loop}: o padrão do Spring Data para {@code @EntityGraph} sem
     * {@code type} explícito é {@code FETCH} (não {@code LOAD}) — nesse modo, todo atributo
     * **fora** da lista volta a LAZY na hora da query, mesmo que o mapeamento da entidade diga
     * EAGER. Marcar {@code sensacoes} como EAGER na entidade não bastou; precisou entrar aqui.
     */
    @EntityGraph(attributePaths = {"etapasRealizadas", "sensacoes"})
    Optional<TreinoRealizado> findByTenantIdAndFonteDadosAndExternalId(UUID tenantId, FonteDados fonteDados, String externalId);

    /**
     * Contagem por delta do scheduler do intervals.icu: {@code syncActivityCount} mede importações
     * NOVAS (antes/depois do lote), não chamadas bem-sucedidas — o import é idempotente e devolve
     * sucesso também para o que já existia (design D2, pre-mortem moderado #4).
     */
    long countByTenantIdAndAtletaIdAndFonteDados(UUID tenantId, UUID atletaId, FonteDados fonteDados);

    /**
     * Treinos de uma fonte externa que ficaram SEM etapas — candidatos ao backfill (D9 da change
     * {@code intervals-icu-activity-laps}).
     *
     * <p>São os importados antes da ingestão de etapas existir. O guard de dedup do import impede
     * corrigi-los reimportando: por isso o backfill atualiza o registro em vez de inserir outro.
     *
     * <p>{@code externalId} não-nulo é obrigatório — sem ele não há o que buscar na fonte.
     */
    @Query("""
            select t from TreinoRealizado t
            where t.tenantId = :tenantId
              and t.atleta.id = :atletaId
              and t.fonteDados = :fonteDados
              and t.externalId is not null
              and not exists (select 1 from EtapaRealizada e where e.treinoRealizado = t)
            order by t.dataTreino desc
            """)
    List<TreinoRealizado> findSemEtapasByAtletaAndFonte(@Param("tenantId") UUID tenantId,
                                                        @Param("atletaId") UUID atletaId,
                                                        @Param("fonteDados") FonteDados fonteDados);

    @Query("select coalesce(sum(t.distanciaKm),0) from TreinoRealizado t where t.planoSemanal.id = :planoSemanalId")
    double sumDistanciaByPlanoSemanalId(@Param("planoSemanalId") UUID planoSemanalId);

    List<TreinoRealizado> findByAtletaIdOrderByDataTreinoDesc(UUID atletaId);

    List<TreinoRealizado> findByAtletaIdAndTenantIdOrderByDataTreinoDesc(UUID atletaId, UUID tenantId);

    /** Treino realizado mais recente do atleta (LIMIT 1 derivado por "Top"). */
    Optional<TreinoRealizado> findTopByAtletaIdOrderByDataTreinoDesc(UUID atletaId);

    /**
     * Busca treinos realizados de um atleta a partir de uma data limite, ordenados pela data decrescente.
     *
     * <p>O {@code treinoPlanejado} vem em fetch join porque os consumidores desta query
     * ({@code TreinoHistoricoProvider}, projeção de prova) resolvem o tipo por
     * {@code TreinoRealizado.getTipoTreinoEfetivo()} — sem o join seria um SELECT por treino.
     * O relacionamento é {@code @OneToOne}, então o LEFT JOIN não multiplica linhas.
     */
    @Query("SELECT tr FROM TreinoRealizado tr LEFT JOIN FETCH tr.treinoPlanejado "
            + "WHERE tr.atleta = :atleta AND tr.dataTreino >= :dataLimite ORDER BY tr.dataTreino DESC")
    List<TreinoRealizado> findByAtletaAndDataTreinoGreaterThanEqualOrderByDataTreinoDesc(
            @Param("atleta") Atleta atleta,
            @Param("dataLimite") LocalDate dataLimite
    );

    List<TreinoRealizado> findByAtletaIdAndDataTreino(UUID atletaId, LocalDate data);

    /**
     * Realizados sem vínculo do atleta na data, que contam na carga ({@code CANCELADO} fora, {@code NULL}
     * dentro): candidatos do "Concluí" a vincular em vez de criar outro (fix-athlete-partial-execution,
     * D22). Tipo e triagem humana ficam em Java, como no {@code CandidateSelector}. Tenant-aware: YES.
     */
    @Query("SELECT t FROM TreinoRealizado t WHERE t.atleta.id = :atletaId AND t.tenantId = :tenantId "
            + "AND t.dataTreino = :data AND t.treinoPlanejado IS NULL "
            + "AND (t.statusSincronizacao IS NULL OR t.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO)")
    List<TreinoRealizado> findAvulsosDoDia(
            @Param("atletaId") UUID atletaId, @Param("tenantId") UUID tenantId, @Param("data") LocalDate data);

    /**
     * Todos os realizados do atleta na data que contam na carga, vinculados ou não: a proposta de parcial
     * só existe quando há um (add-imported-activity-partial-proposal, D1). Tenant-aware: YES.
     */
    @Query("SELECT t FROM TreinoRealizado t WHERE t.atleta.id = :atletaId AND t.tenantId = :tenantId "
            + "AND t.dataTreino = :data "
            + "AND (t.statusSincronizacao IS NULL OR t.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO)")
    List<TreinoRealizado> findDoDiaNaoCancelados(
            @Param("atletaId") UUID atletaId, @Param("tenantId") UUID tenantId, @Param("data") LocalDate data);

    /**
     * Só trava a linha do realizado ({@code FOR NO KEY UPDATE}), sem carregar nada, para o "Concluí"
     * reconferir o vínculo do avulso escolhido depois de {@code EntityManager.refresh}
     * (fix-athlete-partial-execution, D22 sob o lock do D18; mesmo padrão de
     * {@code TreinoPlanejadoRepository.lockRow}). Sem {@code @Transactional}: só trava dentro de uma
     * transação do chamador. Tenant-aware: YES.
     */
    @Query(value = "select id from tb_treino_realizado where id = :id and tenant_id = :tenantId for no key update",
            nativeQuery = true)
    Optional<UUID> lockRow(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * Treino que conta na carga do dia (D8): {@code CANCELADO} nunca conta; {@code NULL} conta
     * — é o estado normal dos caminhos FIT e manual, que não escrevem
     * {@code statusSincronizacao}. Em SQL/JPQL {@code <> CANCELADO} sozinho excluiria o NULL, por
     * isso o {@code OR ... IS NULL} explícito (achado do DoR, Codex #1).
     */
    @Query("SELECT t FROM TreinoRealizado t WHERE t.atleta.id = :atletaId AND t.dataTreino = :data "
            + "AND (t.statusSincronizacao IS NULL OR t.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO)")
    List<TreinoRealizado> findQueContamByAtletaIdAndDataTreino(
            @Param("atletaId") UUID atletaId, @Param("data") LocalDate data);

    /**
     * Existe treino que conta na carga em {@code (de, ate)}, extremos excluídos — mesmo critério de
     * {@link #findQueContamByAtletaIdAndDataTreino} (CANCELADO fora, NULL dentro). Os extremos ficam
     * de fora porque {@code de} já está refletido na linha de métrica usada como seed e {@code ate}
     * é o dia que está sendo calculado.
     */
    @Query("SELECT COUNT(t) > 0 FROM TreinoRealizado t WHERE t.atleta.id = :atletaId "
            + "AND t.dataTreino > :de AND t.dataTreino < :ate "
            + "AND (t.statusSincronizacao IS NULL OR t.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO)")
    boolean existsQueContamEntre(
            @Param("atletaId") UUID atletaId, @Param("de") LocalDate de, @Param("ate") LocalDate ate);

    /**
     * Realizados da janela do sinal de dor (add-pain-attention-signal, D2), com {@code sensacoes} em
     * fetch join: sem ele, a coleção {@code EAGER} vira um select por treino a cada abertura da fila.
     * Mesmo predicado "treino que conta" de {@link #findQueContamByAtletaIdAndDataTreino}:
     * {@code CANCELADO} fora, {@code NULL} dentro.
     */
    @Query("SELECT DISTINCT tr FROM TreinoRealizado tr LEFT JOIN FETCH tr.sensacoes "
            + "WHERE tr.tenantId = :tenantId AND tr.atleta.id = :atletaId "
            + "AND tr.dataTreino BETWEEN :inicio AND :fim "
            + "AND (tr.statusSincronizacao IS NULL OR tr.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO)")
    List<TreinoRealizado> findWithSensacoesForPainWindow(
            @Param("tenantId") UUID tenantId,
            @Param("atletaId") UUID atletaId,
            @Param("inicio") LocalDate inicio,
            @Param("fim") LocalDate fim);

    @Query("SELECT MIN(t.dataTreino) FROM TreinoRealizado t WHERE t.atleta.id = :atletaId")
    LocalDate findDataPrimeiroTreino(@Param("atletaId") UUID atletaId);

    List<TreinoRealizado> findByAtletaIdAndDataTreinoBetween(UUID id, LocalDate semanaInicio, LocalDate semanaFim);

    /**
     * Fetch join de {@code treinoPlanejado} pelo mesmo motivo de
     * {@link #findByAtletaAndDataTreinoGreaterThanEqualOrderByDataTreinoDesc}: a progressão resolve
     * o tipo do treino pelo vínculo com o planejado.
     */
    @Query("SELECT tr FROM TreinoRealizado tr LEFT JOIN FETCH tr.treinoPlanejado WHERE tr.atleta.id = :atletaId AND tr.tenantId = :tenantId AND tr.dataTreino BETWEEN :dataInicio AND :dataFim ORDER BY tr.dataTreino DESC")
    List<TreinoRealizado> findByAtletaIdAndTenantIdAndDataTreinoBetween(
            @Param("atletaId") UUID atletaId,
            @Param("tenantId") UUID tenantId,
            @Param("dataInicio") LocalDate dataInicio,
            @Param("dataFim") LocalDate dataFim);

    /**
     * Km realizados por dia no intervalo, somados no banco. Exclui {@code CANCELADO} mantendo o
     * status {@code NULL} (FIT/manual), como {@link #findQueContamByAtletaIdAndDataTreino}; dias sem
     * distância não aparecem. Tenant-aware: YES.
     */
    @Query("SELECT tr.dataTreino AS dataTreino, SUM(tr.distanciaKm) AS distanciaKm FROM TreinoRealizado tr "
            + "WHERE tr.atleta.id = :atletaId AND tr.tenantId = :tenantId "
            + "AND tr.dataTreino BETWEEN :dataInicio AND :dataFim AND tr.distanciaKm IS NOT NULL "
            + "AND (tr.statusSincronizacao IS NULL OR tr.statusSincronizacao <> br.com.menthoros.backend.enums.StatusSincronizacao.CANCELADO) "
            + "GROUP BY tr.dataTreino")
    List<DistanciaDiaProjection> somarDistanciaPorDia(
            @Param("atletaId") UUID atletaId,
            @Param("tenantId") UUID tenantId,
            @Param("dataInicio") LocalDate dataInicio,
            @Param("dataFim") LocalDate dataFim);

    Optional<PlanoMetaDados> findByPlanoSemanalId(UUID planoSemanalId);

    List<TreinoRealizado> findTreinoRealizadosByAtleta(Atleta atleta);

    List<TreinoRealizado> findTreinoRealizadosByAtletaId(UUID atletaId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE TreinoRealizado t SET t.planoSemanal = null WHERE t.planoSemanal.id = :planoSemanalId")
    void desvinculardePlanoSemanal(@Param("planoSemanalId") UUID planoSemanalId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE TreinoRealizado t SET t.treinoPlanejado = null WHERE t.treinoPlanejado.id IN " +
           "(SELECT tp.id FROM TreinoPlanejado tp WHERE tp.planoSemanal.id = :planoSemanalId)")
    void desvinculardeTreinosPlanejados(@Param("planoSemanalId") UUID planoSemanalId);

    @Query("""
       select t from TreinoRealizado t
       where t.atleta.id = :atletaId
         and t.dataTreino = :dataTreino
         and t.statusSincronizacao = :status
       order by t.dataTreino ASC
       """)
    List<TreinoRealizado> findByAtletaIdAndDataTreinoAndStatusSincronizacao(
            @Param("atletaId") UUID atletaId,
            @Param("dataTreino") LocalDate dataTreino,
            @Param("status") StatusSincronizacao status);

    @Query("""
        select tr from TreinoRealizado tr
        where tr.tenantId = :tenantId
          and tr.atleta.id = :atletaId
          and tr.reconciliationStatus in :statuses
          and (:dataInicio is null or tr.dataTreino >= :dataInicio)
          and (:dataFim is null or tr.dataTreino <= :dataFim)
        order by tr.dataTreino desc
        """)
    Page<TreinoRealizado> findPendentesParaRevisao(
            @Param("tenantId") UUID tenantId,
            @Param("atletaId") UUID atletaId,
            @Param("statuses") List<ReconciliationStatus> statuses,
            @Param("dataInicio") LocalDate dataInicio,
            @Param("dataFim") LocalDate dataFim,
            Pageable pageable);

    /**
     * Busca uma TreinoRealizado com eager fetch de etapasRealizadas.
     * Use quando precisar serializar a entidade (evita LazyInitializationException).
     */
    @Query("""
        select distinct tr from TreinoRealizado tr
        left join fetch tr.etapasRealizadas
        where tr.id = :id
        """)
    Optional<TreinoRealizado> findByIdWithEtapas(@Param("id") UUID id);

    @Query("""
       SELECT COUNT(tr) FROM TreinoRealizado tr
       WHERE tr.atleta.id = :atletaId
         AND tr.dataTreino >= :weekStart
         AND tr.dataTreino <= :weekEnd
       """)
    Integer countRealizedTrainings(@Param("atletaId") UUID atletaId,
                                   @Param("weekStart") LocalDate weekStart,
                                   @Param("weekEnd") LocalDate weekEnd);

    @Query("""
       SELECT tr FROM TreinoRealizado tr
       WHERE tr.atleta.id = :atletaId
         AND tr.dataTreino >= :weekStart
         AND tr.dataTreino <= :weekEnd
       ORDER BY tr.dataTreino ASC
       """)
    List<TreinoRealizado> findRealizedTrainingsByWeek(@Param("atletaId") UUID atletaId,
                                                       @Param("weekStart") LocalDate weekStart,
                                                       @Param("weekEnd") LocalDate weekEnd);

    /**
     * Valida se um TreinoRealizado pertence a um tenant específico.
     * Usado pelo TenantValidationAspect para validação de isolamento.
     */
    @Query("""
       SELECT CASE WHEN COUNT(tr) > 0 THEN true ELSE false END FROM TreinoRealizado tr
       WHERE tr.id = :id AND tr.atleta.assessoria.id = :tenantId
       """)
    boolean existsByIdAndAtleta_TenantId(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    /**
     * Dentre {@code planejadoIds}, devolve os que já estão vinculados a um treino realizado
     * diferente de {@code realizadoId} — o vínculo é 1:1, então esses planejados já têm dono e
     * não podem concorrer na reconciliação automática. Uma consulta para a janela inteira, sem N+1.
     */
    @Query("""
       SELECT tr.treinoPlanejado.id FROM TreinoRealizado tr
       WHERE tr.treinoPlanejado.id IN :planejadoIds AND tr.id <> :realizadoId
       """)
    Set<UUID> findPlanejadoIdsVinculadosAOutroRealizado(@Param("planejadoIds") Collection<UUID> planejadoIds,
                                                        @Param("realizadoId") UUID realizadoId);
}
