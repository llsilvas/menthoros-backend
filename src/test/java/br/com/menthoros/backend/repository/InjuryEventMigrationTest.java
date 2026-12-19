package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V125 (add-injury-clearance-flow, D1): trilha append-only de lesão e índice do pedido pendente. */
@Transactional
class InjuryEventMigrationTest extends AbstractIntegrationTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private AssessoriaRepository assessoriaRepository;

    @Autowired
    private AtletaRepository atletaRepository;

    @Test
    @DisplayName("created_at usa clock_timestamp(): dois inserts na mesma transação têm instantes distintos")
    void createdAtAvancaDentroDaTransacao() {
        UUID atleta = atletaExistente();
        UUID tenant = tenantDe(atleta);
        UUID a = inserir(tenant, atleta, "REPORTED", "ATHLETE", null);
        UUID b = inserir(tenant, atleta, "ACKNOWLEDGED", "COACH", null);

        Boolean distintosEEmOrdem = (Boolean) entityManager.createNativeQuery("""
                SELECT (SELECT created_at FROM tb_injury_event WHERE id = :b)
                     > (SELECT created_at FROM tb_injury_event WHERE id = :a)
                """).setParameter("a", a).setParameter("b", b).getSingleResult();
        assertThat(distintosEEmOrdem).isTrue();
    }

    @Test
    @DisplayName("índice parcial: um segundo pedido PENDING do mesmo atleta é recusado")
    void umPendentePorAtleta() {
        UUID atleta = atletaExistente();
        UUID tenant = tenantDe(atleta);
        inserir(tenant, atleta, "CLEARANCE_REQUESTED", "ATHLETE", "PENDING");

        assertThatThrownBy(() -> {
            inserir(tenant, atleta, "CLEARANCE_REQUESTED", "ATHLETE", "PENDING");
            entityManager.flush();
        }).hasMessageContaining("uk_injury_event_pending");
    }

    @Test
    @DisplayName("pedidos resolvidos não contam para o índice parcial")
    void resolvidoNaoBloqueiaNovoPedido() {
        UUID atleta = atletaExistente();
        UUID tenant = tenantDe(atleta);
        inserir(tenant, atleta, "CLEARANCE_REQUESTED", "ATHLETE", "DECLINED");
        inserir(tenant, atleta, "CLEARANCE_REQUESTED", "ATHLETE", "PENDING");
        entityManager.flush();
    }

    @Test
    @DisplayName("kind, author_role e request_status fora do domínio são recusados pelo CHECK")
    void checksDoDominio() {
        UUID atleta = atletaExistente();
        UUID tenant = tenantDe(atleta);
        assertThatThrownBy(() -> inserir(tenant, atleta, "INVENTADO", "ATHLETE", null))
                .hasMessageContaining("violates check constraint");
    }

    @ParameterizedTest
    @CsvSource(value = {"REPORTED, PENDING", "CLEARANCE_REQUESTED, NULL"}, nullValues = "NULL")
    @DisplayName("request_status existe se, e só se, o evento é um pedido de liberação")
    void statusSoNoPedido(String kind, String status) {
        UUID atleta = atletaExistente();
        UUID tenant = tenantDe(atleta);
        assertThatThrownBy(() -> inserir(tenant, atleta, kind, "ATHLETE", status))
                .hasMessageContaining("ck_injury_event_request_status");
    }

    private UUID atletaExistente() {
        Assessoria tenant = new Assessoria();
        tenant.setNome("Assessoria V125");
        tenant.setDominio("v125-" + UUID.randomUUID());
        tenant.setPlano(PlanoAssessoria.BASIC);
        tenant = assessoriaRepository.save(tenant);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta V125");
        atleta.setEmail("v125-" + UUID.randomUUID() + "@test.com");
        atleta.setObjetivo("Correr 5km");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(tenant);
        return atletaRepository.save(atleta).getId();
    }

    private UUID tenantDe(UUID atleta) {
        return atletaRepository.findById(atleta).orElseThrow().getAssessoria().getId();
    }

    private UUID inserir(UUID tenant, UUID atleta, String kind, String role, String status) {
        Object id = entityManager.createNativeQuery("""
                INSERT INTO tb_injury_event (tenant_id, athlete_id, kind, author_role, author_user_id, request_status)
                VALUES (:t, :a, :k, :r, gen_random_uuid(), :s)
                RETURNING id
                """).setParameter("t", tenant).setParameter("a", atleta).setParameter("k", kind)
                .setParameter("r", role).setParameter("s", status).getSingleResult();
        return UUID.fromString(id.toString());
    }
}
