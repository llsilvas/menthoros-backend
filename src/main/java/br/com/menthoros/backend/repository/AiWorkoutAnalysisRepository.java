package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.enums.AnaliseStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AiWorkoutAnalysisRepository extends JpaRepository<AnaliseWorkout, UUID> {

    Optional<AnaliseWorkout> findByTreinoRealizadoIdAndTenantId(UUID treinoRealizadoId, UUID tenantId);

    boolean existsByTreinoRealizadoIdAndStatus(UUID treinoRealizadoId, AnaliseStatus status);

    boolean existsByTreinoRealizadoIdAndTenantId(UUID treinoRealizadoId, UUID tenantId);

    /**
     * Carimbo atômico da primeira visualização (analise-ia-treino-atleta, Codex #6/QA): duas
     * leituras concorrentes do primeiro COMPLETED não podem contar duas vezes — só quem
     * transiciona null → agora incrementa a métrica (linhas afetadas == 1).
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(
            "update AnaliseWorkout a set a.atletaPrimeiraVisualizacaoEm = :agora "
                    + "where a.id = :id and a.atletaPrimeiraVisualizacaoEm is null")
    int marcarPrimeiraVisualizacao(@org.springframework.data.repository.query.Param("id") UUID id,
                                   @org.springframework.data.repository.query.Param("agora") java.time.Instant agora);

    /**
     * Análises do atleta concluídas em {@code [inicio, fim)} (fix-analysis-block-reason, D5): base do
     * alerta do teto de custo. Só leitura; tenant por parâmetro nas duas tabelas, sem depender de
     * filtro do Hibernate. {@code analyzed_at} só existe em COMPLETED e FAILED — as que custaram LLM.
     */
    @org.springframework.data.jpa.repository.Query(value = """
            SELECT count(*) FROM tb_analise_workout a
            JOIN tb_treino_realizado t ON t.id = a.treino_realizado_id
            WHERE a.tenant_id = :tenantId AND t.tenant_id = :tenantId AND t.atleta_id = :atletaId
              AND a.analyzed_at >= :inicio AND a.analyzed_at < :fim
            """, nativeQuery = true)
    long contarAnalisesDoAtletaNoPeriodo(@org.springframework.data.repository.query.Param("tenantId") UUID tenantId,
                                         @org.springframework.data.repository.query.Param("atletaId") UUID atletaId,
                                         @org.springframework.data.repository.query.Param("inicio") java.time.Instant inicio,
                                         @org.springframework.data.repository.query.Param("fim") java.time.Instant fim);

    /** Flag `analiseAtletaDisponivel` do plano (analise-ia-treino-atleta): uma consulta por plano, não N. */
    java.util.List<AnaliseWorkout> findByTreinoRealizadoIdInAndTenantId(java.util.Collection<UUID> treinoRealizadoIds, UUID tenantId);
}
