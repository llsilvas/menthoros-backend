package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.entity.InjuryEvent;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Trilha de lesão. Todas as leituras filtram por {@code tenantId}; a ordem é sempre por
 * {@code createdAt}, que vem do banco ({@code clock_timestamp()}).
 *
 * <p>Episódio aberto = eventos depois do {@code CLEARED} mais recente do atleta; sem {@code CLEARED},
 * todos os eventos (design D2).</p>
 */
public interface InjuryEventRepository extends JpaRepository<InjuryEvent, UUID> {

    /**
     * (a) Há {@code REPORTED} do atleta sem {@code ACKNOWLEDGED}, {@code CLEARED} ou
     * {@code CLEARANCE_DECLINED} do treinador depois dele. Um {@code CLEARED} fecha o episódio, então
     * reportes anteriores a ele já têm fechamento posterior.
     * Idempotent: SIM — leitura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
        SELECT COUNT(r) > 0 FROM InjuryEvent r
        WHERE r.tenantId = :tenantId AND r.athleteId = :athleteId
          AND r.kind = br.com.menthoros.backend.enums.InjuryEventKind.REPORTED
          AND r.authorRole = br.com.menthoros.backend.enums.InjuryAuthorRole.ATHLETE
          AND NOT EXISTS (
              SELECT 1 FROM InjuryEvent x
              WHERE x.tenantId = :tenantId AND x.athleteId = :athleteId
                AND x.authorRole = br.com.menthoros.backend.enums.InjuryAuthorRole.COACH
                AND x.kind IN (br.com.menthoros.backend.enums.InjuryEventKind.ACKNOWLEDGED,
                               br.com.menthoros.backend.enums.InjuryEventKind.CLEARED,
                               br.com.menthoros.backend.enums.InjuryEventKind.CLEARANCE_DECLINED)
                AND x.createdAt > r.createdAt)
        """)
    boolean existeReporteEmAberto(@Param("tenantId") UUID tenantId, @Param("athleteId") UUID athleteId);

    /**
     * (c) Eventos do episódio aberto, do mais antigo ao mais novo, sem limite de idade.
     * Idempotent: SIM — leitura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
        SELECT e FROM InjuryEvent e
        WHERE e.tenantId = :tenantId AND e.athleteId = :athleteId
          AND (NOT EXISTS (
                   SELECT 1 FROM InjuryEvent c
                   WHERE c.tenantId = :tenantId AND c.athleteId = :athleteId
                     AND c.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED)
               OR e.createdAt > (
                   SELECT MAX(c2.createdAt) FROM InjuryEvent c2
                   WHERE c2.tenantId = :tenantId AND c2.athleteId = :athleteId
                     AND c2.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED))
        ORDER BY e.createdAt ASC
        """)
    List<InjuryEvent> findEventosDoEpisodioAberto(@Param("tenantId") UUID tenantId,
                                                  @Param("athleteId") UUID athleteId);

    /**
     * Eventos do episódio aberto de todos os atletas do tenant, numa consulta só (a fila agrupa por
     * {@code athleteId} fora do laço). Mesmo recorte de {@link #findEventosDoEpisodioAberto}.
     * Idempotent: SIM — leitura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Query("""
        SELECT e FROM InjuryEvent e
        WHERE e.tenantId = :tenantId
          AND (NOT EXISTS (
                   SELECT 1 FROM InjuryEvent c
                   WHERE c.tenantId = :tenantId AND c.athleteId = e.athleteId
                     AND c.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED)
               OR e.createdAt > (
                   SELECT MAX(c2.createdAt) FROM InjuryEvent c2
                   WHERE c2.tenantId = :tenantId AND c2.athleteId = e.athleteId
                     AND c2.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED))
        ORDER BY e.createdAt ASC
        """)
    List<InjuryEvent> findEventosDoEpisodioAbertoByTenant(@Param("tenantId") UUID tenantId);

    /** Pedidos do episódio aberto, do mais novo ao mais antigo. Use {@link #ultimoPedidoDoEpisodio}. */
    @Query("""
        SELECT e FROM InjuryEvent e
        WHERE e.tenantId = :tenantId AND e.athleteId = :athleteId
          AND e.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARANCE_REQUESTED
          AND (NOT EXISTS (
                   SELECT 1 FROM InjuryEvent c
                   WHERE c.tenantId = :tenantId AND c.athleteId = :athleteId
                     AND c.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED)
               OR e.createdAt > (
                   SELECT MAX(c2.createdAt) FROM InjuryEvent c2
                   WHERE c2.tenantId = :tenantId AND c2.athleteId = :athleteId
                     AND c2.kind = br.com.menthoros.backend.enums.InjuryEventKind.CLEARED))
        ORDER BY e.createdAt DESC
        """)
    List<InjuryEvent> findPedidosDoEpisodioAberto(@Param("tenantId") UUID tenantId,
                                                  @Param("athleteId") UUID athleteId,
                                                  Pageable pageable);

    /**
     * (b) Último pedido do episódio aberto, com o {@code requestStatus}: base do
     * {@code 409 SEM_PEDIDO_PENDENTE} da liberação depois de uma recusa.
     * Idempotent: SIM — leitura. Side Effects: NONE. Tenant-aware: YES.
     */
    default Optional<InjuryEvent> ultimoPedidoDoEpisodio(UUID tenantId, UUID athleteId) {
        return findPedidosDoEpisodioAberto(tenantId, athleteId, PageRequest.of(0, 1)).stream().findFirst();
    }

    /**
     * Anula o texto livre dos eventos do atleta (exclusão do atleta, padrão do ledger). O evento fica: quem,
     * quando e o tipo seguem sendo trilha. Idempotent: SIM — só toca linhas com texto.
     * Side Effects: {@code tb_injury_event.text}. Tenant-aware: YES.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE InjuryEvent e SET e.text = NULL "
            + "WHERE e.tenantId = :tenantId AND e.athleteId = :athleteId AND e.text IS NOT NULL")
    int anonimizarTextos(@Param("tenantId") UUID tenantId, @Param("athleteId") UUID athleteId);
}
