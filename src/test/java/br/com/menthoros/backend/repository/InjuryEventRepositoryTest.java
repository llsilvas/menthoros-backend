package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** add-injury-clearance-flow, task 1.2: os três predicados do episódio aberto e o isolamento por tenant. */
@Transactional
class InjuryEventRepositoryTest extends AbstractIntegrationTest {

    @Autowired private InjuryEventRepository repository;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @PersistenceContext private EntityManager entityManager;

    private UUID tenant;
    private UUID outroTenant;
    private UUID atleta;

    @BeforeEach
    void setup() {
        tenant = novoTenant();
        outroTenant = novoTenant();
        atleta = novoAtleta(tenant);
    }

    // ---- (a) reporte em aberto ----

    @Test
    @DisplayName("(a) reporte sem fechamento do treinador está em aberto")
    void reporteSemFechamento() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);

        assertThat(repository.existeReporteEmAberto(tenant, atleta)).isTrue();
    }

    @Test
    @DisplayName("(a) ciência, liberação ou recusa do treinador depois do reporte fecham")
    void fechamentoDoTreinador() {
        for (InjuryEventKind fechamento : List.of(InjuryEventKind.ACKNOWLEDGED, InjuryEventKind.CLEARED,
                InjuryEventKind.CLEARANCE_DECLINED)) {
            UUID a = novoAtleta(tenant);
            evento(a, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
            evento(a, fechamento, InjuryAuthorRole.COACH, null);

            assertThat(repository.existeReporteEmAberto(tenant, a)).as(fechamento.name()).isFalse();
        }
    }

    @Test
    @DisplayName("(a) novo reporte depois do CLEARED abre um episódio novo")
    void reporteDepoisDaLiberacao() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        evento(InjuryEventKind.CLEARED, InjuryAuthorRole.COACH, null);
        assertThat(repository.existeReporteEmAberto(tenant, atleta)).isFalse();

        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);

        assertThat(repository.existeReporteEmAberto(tenant, atleta)).isTrue();
    }

    @Test
    @DisplayName("(a) fechamento escrito pelo atleta não fecha o reporte")
    void fechamentoDoAtletaNaoConta() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        evento(InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.ATHLETE, null);

        assertThat(repository.existeReporteEmAberto(tenant, atleta)).isTrue();
    }

    @Test
    @DisplayName("(a) outro tenant não enxerga o reporte")
    void reporteIsoladoPorTenant() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);

        assertThat(repository.existeReporteEmAberto(outroTenant, atleta)).isFalse();
    }

    // ---- (c) eventos do episódio aberto ----

    @Test
    @DisplayName("(c) sem CLEARED, todos os eventos, em ordem de criação")
    void episodioSemLiberacao() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.PENDING);
        evento(InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.COACH, null);

        assertThat(repository.findEventosDoEpisodioAberto(tenant, atleta)).extracting(InjuryEvent::getKind)
                .containsExactly(InjuryEventKind.REPORTED, InjuryEventKind.CLEARANCE_REQUESTED,
                        InjuryEventKind.ACKNOWLEDGED);
    }

    @Test
    @DisplayName("(c) com CLEARED, só o que veio depois (a ordem sobrevive a eventos na mesma transação)")
    void episodioDepoisDaLiberacao() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        evento(InjuryEventKind.CLEARED, InjuryAuthorRole.COACH, null);
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        evento(InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.COACH, null);

        assertThat(repository.findEventosDoEpisodioAberto(tenant, atleta)).extracting(InjuryEvent::getKind)
                .containsExactly(InjuryEventKind.REPORTED, InjuryEventKind.ACKNOWLEDGED);
    }

    @Test
    @DisplayName("(c) outro tenant recebe lista vazia")
    void episodioIsoladoPorTenant() {
        evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);

        assertThat(repository.findEventosDoEpisodioAberto(outroTenant, atleta)).isEmpty();
    }

    // ---- (b) último pedido do episódio ----

    @Test
    @DisplayName("(b) devolve o último pedido do episódio com o status")
    void ultimoPedido() {
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.DECLINED);
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.PENDING);

        assertThat(repository.ultimoPedidoDoEpisodio(tenant, atleta))
                .get().extracting(InjuryEvent::getRequestStatus).isEqualTo(ClearanceRequestStatus.PENDING);
    }

    @Test
    @DisplayName("(b) pedido de antes do CLEARED não conta para o episódio novo")
    void pedidoDeEpisodioAnterior() {
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.DECLINED);
        evento(InjuryEventKind.CLEARED, InjuryAuthorRole.COACH, null);

        assertThat(repository.ultimoPedidoDoEpisodio(tenant, atleta)).isEmpty();
    }

    @Test
    @DisplayName("(b) outro tenant não vê o pedido")
    void pedidoIsoladoPorTenant() {
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.PENDING);

        assertThat(repository.ultimoPedidoDoEpisodio(outroTenant, atleta)).isEmpty();
    }

    // ---- índice e created_at ----

    @Test
    @DisplayName("índice parcial: dois PENDING do mesmo atleta violam uk_injury_event_pending")
    void doisPendentes() {
        evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, ClearanceRequestStatus.PENDING);

        assertThatThrownBy(() -> evento(InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE,
                ClearanceRequestStatus.PENDING))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_injury_event_pending");
    }

    @Test
    @DisplayName("created_at vem do banco: dois inserts na mesma transação têm instantes distintos e ordenados")
    void createdAtDoBanco() {
        InjuryEvent a = evento(InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, null);
        InjuryEvent b = evento(InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.COACH, null);
        entityManager.refresh(a);
        entityManager.refresh(b);

        assertThat(a.getCreatedAt()).isNotNull();
        assertThat(b.getCreatedAt()).isAfter(a.getCreatedAt());
    }

    // ---- helpers ----

    private InjuryEvent evento(InjuryEventKind kind, InjuryAuthorRole role, ClearanceRequestStatus status) {
        return evento(atleta, kind, role, status);
    }

    private InjuryEvent evento(UUID atletaId, InjuryEventKind kind, InjuryAuthorRole role,
                               ClearanceRequestStatus status) {
        InjuryEvent e = repository.saveAndFlush(InjuryEvent.builder()
                .tenantId(tenant).athleteId(atletaId).kind(kind).authorRole(role)
                .authorUserId(UUID.randomUUID()).requestStatus(status).build());
        return e;
    }

    private UUID novoTenant() {
        Assessoria t = new Assessoria();
        t.setNome("Assessoria Injury");
        t.setDominio("injury-" + UUID.randomUUID());
        t.setPlano(PlanoAssessoria.BASIC);
        return assessoriaRepository.save(t).getId();
    }

    private UUID novoAtleta(UUID tenantId) {
        Atleta a = new Atleta();
        a.setNome("Atleta Injury");
        a.setEmail("injury-" + UUID.randomUUID() + "@test.com");
        a.setObjetivo("Correr 5km");
        a.setNivelExperiencia(NivelExperiencia.INICIANTE);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setAssessoria(assessoriaRepository.getReferenceById(tenantId));
        return atletaRepository.save(a).getId();
    }
}
