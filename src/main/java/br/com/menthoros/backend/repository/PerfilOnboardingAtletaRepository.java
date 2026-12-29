package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface PerfilOnboardingAtletaRepository extends CrudRepository<PerfilOnboardingAtleta, UUID> {

    Optional<PerfilOnboardingAtleta> findByAtletaIdAndTenantId(UUID atletaId, UUID tenantId);

    @Query("select p.atleta.id from PerfilOnboardingAtleta p "
            + "where p.tenantId = :tenantId and p.status = 'COMPLETO' and p.atleta.id in :atletaIds")
    Set<UUID> findAtletaIdsComOnboardingConcluido(@Param("tenantId") UUID tenantId,
                                                  @Param("atletaIds") Collection<UUID> atletaIds);
}
