package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.services.AtletaService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** add-injury-clearance-flow, task 2.2c (CA31, CA33): a exclusão anula os textos de lesão nas três tabelas. */
@Transactional
@DisplayName("deleteAtleta — anonimização dos textos de lesão")
class AtletaDeleteAnonimizacaoLesaoTest extends AbstractIntegrationTest {

    @Autowired private AtletaService atletaService;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private InjuryEventRepository eventRepository;
    @Autowired private PerfilOnboardingAtletaRepository perfilRepository;
    @PersistenceContext private EntityManager entityManager;

    private UUID tenant;
    private UUID atleta;

    @BeforeEach
    void setUp() {
        Assessoria t = new Assessoria();
        t.setNome("Assessoria Delete");
        t.setDominio("delete-" + UUID.randomUUID());
        t.setPlano(PlanoAssessoria.BASIC);
        tenant = assessoriaRepository.save(t).getId();

        Atleta a = new Atleta();
        a.setNome("Atleta Delete");
        a.setEmail("delete-" + UUID.randomUUID() + "@test.com");
        a.setObjetivo("Correr 5km");
        a.setNivelExperiencia(NivelExperiencia.INICIANTE);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setTemLesao(true);
        a.setDescricaoLesao("dor no joelho");
        a.setHistoricoLesoes("2025-03-01 — liberada");
        a.setAssessoria(assessoriaRepository.getReferenceById(tenant));
        atleta = atletaRepository.save(a).getId();

        PerfilOnboardingAtleta p = new PerfilOnboardingAtleta();
        p.setAtleta(atletaRepository.findById(atleta).orElseThrow());
        p.setTenantId(tenant);
        p.setDescricaoLesao("rascunho: dor no joelho");
        p.setHistoricoLesoes("rascunho: histórico");
        perfilRepository.save(p);

        for (InjuryEventKind k : List.of(InjuryEventKind.REPORTED, InjuryEventKind.CLEARED)) {
            eventRepository.save(InjuryEvent.builder().tenantId(tenant).athleteId(atleta).kind(k)
                    .authorRole(k == InjuryEventKind.REPORTED ? InjuryAuthorRole.ATHLETE : InjuryAuthorRole.COACH)
                    .authorUserId(UUID.randomUUID()).text("texto de " + k).build());
        }
        entityManager.flush();
        TenantContext.setTenantId(tenant);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("anula os textos em tb_atleta, tb_injury_event e no rascunho; o atleta fica INATIVO e o rascunho continua")
    void anulaOsTextosNasTresTabelas() {
        atletaService.deleteAtleta(atleta);
        entityManager.flush();
        entityManager.clear();

        Atleta a = atletaRepository.findById(atleta).orElseThrow();
        assertThat(a.getAtivo()).isEqualTo(AtletaStatus.INATIVO);
        assertThat(a.getDescricaoLesao()).isNull();
        assertThat(a.getHistoricoLesoes()).isNull();
        PerfilOnboardingAtleta p = perfilRepository.findByAtletaIdAndTenantId(atleta, tenant).orElseThrow();
        assertThat(p.getDescricaoLesao()).isNull();
        assertThat(p.getHistoricoLesoes()).isNull();
        List<InjuryEvent> eventos = entityManager.createQuery(
                "select e from InjuryEvent e where e.athleteId = :a", InjuryEvent.class)
                .setParameter("a", atleta).getResultList();
        assertThat(eventos).hasSize(2).allSatisfy(e -> {
            assertThat(e.getText()).isNull();
            assertThat(e.getAuthorUserId()).isNotNull();
        });
    }

    @Test
    @DisplayName("repetir a exclusão é seguro e não muda nada")
    void idempotente() {
        atletaService.deleteAtleta(atleta);
        atletaService.deleteAtleta(atleta);
        entityManager.flush();
        entityManager.clear();

        assertThat(atletaRepository.findById(atleta).orElseThrow().getDescricaoLesao()).isNull();
        assertThat(perfilRepository.findByAtletaIdAndTenantId(atleta, tenant).orElseThrow().getDescricaoLesao()).isNull();
    }
}
