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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * add-injury-clearance-flow, task 1.2 (D7, ADR-0016): {@code findByIdAndTenantIdForUpdate} trava a linha
 * de {@code tb_atleta} de verdade. Sem {@code @Transactional} na classe: precisa de duas transações
 * reais, em conexões diferentes.
 */
class AtletaRowLockIT extends AbstractIntegrationTest {

    @Autowired private AtletaRepository atletaRepository;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private PlatformTransactionManager txManager;
    @PersistenceContext private EntityManager entityManager;

    @Test
    @DisplayName("a segunda transação espera a trava da primeira e só passa depois do commit")
    void segundaTransacaoEspera() throws Exception {
        Fixture f = fixture();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch travou = new CountDownLatch(1);
        CountDownLatch liberar = new CountDownLatch(1);

        CompletableFuture<Void> primeira = CompletableFuture.runAsync(() -> tx.executeWithoutResult(s -> {
            atletaRepository.findByIdAndTenantIdForUpdate(f.atleta, f.tenant).orElseThrow();
            travou.countDown();
            await(liberar);
        }));
        assertThat(travou.await(10, TimeUnit.SECONDS)).isTrue();

        // enquanto a primeira segura a linha, a segunda estoura o lock_timeout
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            entityManager.createNativeQuery("SET LOCAL lock_timeout = '400ms'").executeUpdate();
            atletaRepository.findByIdAndTenantIdForUpdate(f.atleta, f.tenant);
        })).isInstanceOf(PessimisticLockingFailureException.class)
                .hasStackTraceContaining("lock timeout");

        liberar.countDown();
        primeira.get(10, TimeUnit.SECONDS);

        // depois do commit da primeira, a trava é liberada
        Boolean leu = tx.execute(s -> atletaRepository.findByIdAndTenantIdForUpdate(f.atleta, f.tenant).isPresent());
        assertThat(leu).isTrue();
    }

    @Test
    @DisplayName("outro tenant não obtém a linha, nem para travar")
    void tenantErradoNaoTrava() {
        Fixture f = fixture();
        TransactionTemplate tx = new TransactionTemplate(txManager);

        Boolean achou = tx.execute(s ->
                atletaRepository.findByIdAndTenantIdForUpdate(f.atleta, UUID.randomUUID()).isPresent());

        assertThat(achou).isFalse();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch não liberado");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Fixture fixture() {
        Assessoria t = new Assessoria();
        t.setNome("Assessoria Lock");
        t.setDominio("lock-" + UUID.randomUUID());
        t.setPlano(PlanoAssessoria.BASIC);
        UUID tenant = assessoriaRepository.save(t).getId();

        Atleta a = new Atleta();
        a.setNome("Atleta Lock");
        a.setEmail("lock-" + UUID.randomUUID() + "@test.com");
        a.setObjetivo("Correr 5km");
        a.setNivelExperiencia(NivelExperiencia.INICIANTE);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setAssessoria(assessoriaRepository.getReferenceById(tenant));
        return new Fixture(tenant, atletaRepository.save(a).getId());
    }

    private record Fixture(UUID tenant, UUID atleta) { }
}
