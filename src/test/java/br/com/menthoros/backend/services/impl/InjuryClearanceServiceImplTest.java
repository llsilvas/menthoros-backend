package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.output.ReporteLesaoOutputDto;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.exception.SubjectInvalidoException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.security.AuthenticatedPrincipalResolver;
import br.com.menthoros.backend.services.InjuryClearanceService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * add-injury-clearance-flow, tasks 2.1/2.3: reporte, pedido, confirmação, recusa e ciência contra o banco real
 * (a trava de linha e o índice parcial só existem lá). A concorrência entre duas transações é a task 2.5.
 */
@Transactional
class InjuryClearanceServiceImplTest extends AbstractIntegrationTest {

    @Autowired private InjuryClearanceService service;
    @Autowired private InjuryEventRepository eventRepository;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private Clock clock;
    @PersistenceContext private EntityManager entityManager;
    @MockitoBean private AuthenticatedPrincipalResolver principalResolver;

    private UUID tenant;
    private UUID atleta;
    private UUID sub;

    @BeforeEach
    void setUp() {
        tenant = novoTenant();
        atleta = novoAtleta(tenant, false, null);
        sub = UUID.randomUUID();
        when(principalResolver.getCurrentSubject()).thenReturn(sub.toString());
        TenantContext.setTenantId(tenant);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("report")
    class Report {

        @Test
        @DisplayName("sem lesão ativa grava a lesão e o evento REPORTED do atleta com o sub do token (CA1)")
        void semLesaoAtiva() {
            ReporteLesaoOutputDto out = service.report(atleta, "  dor no joelho ");

            assertThat(out.temLesao()).isTrue();
            assertThat(out.descricaoLesao()).isEqualTo("dor no joelho");
            InjuryEvent e = unico(InjuryEventKind.REPORTED);
            assertThat(e.getAuthorRole()).isEqualTo(InjuryAuthorRole.ATHLETE);
            assertThat(e.getAuthorUserId()).isEqualTo(sub);
            assertThat(e.getText()).isEqualTo("dor no joelho");
            assertThat(recarregar().getTemLesao()).isTrue();
        }

        @Test
        @DisplayName("sem lesão ativa e sem descrição é rejeitado e nada é gravado (CA4)")
        void semDescricao() {
            assertThatThrownBy(() -> service.report(atleta, "   ")).isInstanceOf(IllegalArgumentException.class);

            assertThat(eventos()).isEmpty();
            assertThat(recarregar().getTemLesao()).isFalse();
        }

        @Test
        @DisplayName("descrição de 501 caracteres é rejeitada, e a de 500 é aceita")
        void limiteDe500() {
            assertThatThrownBy(() -> service.report(atleta, "x".repeat(501)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(eventos()).isEmpty();

            assertThat(service.report(atleta, "x".repeat(500)).temLesao()).isTrue();
        }

        @Test
        @DisplayName("com lesão ativa não troca a descrição: o novo texto fica só no evento (CA5)")
        void comLesaoAtivaNaoTrocaDescricao() {
            service.report(atleta, "dor no joelho");

            ReporteLesaoOutputDto out = service.report(atleta, "torção no tornozelo");

            assertThat(out.descricaoLesao()).isEqualTo("dor no joelho");
            assertThat(recarregar().getDescricaoLesao()).isEqualTo("dor no joelho");
            assertThat(eventos()).extracting(InjuryEvent::getText).contains("dor no joelho", "torção no tornozelo");
        }

        @Test
        @DisplayName("com lesão ativa e sem descrição é aceito")
        void comLesaoAtivaSemDescricao() {
            service.report(atleta, "dor no joelho");

            assertThat(service.report(atleta, null).temLesao()).isTrue();
            assertThat(eventos(InjuryEventKind.REPORTED)).hasSize(2);
        }

        @Test
        @DisplayName("com pedido PENDING, o pedido vira CANCELLED e o REPORTED é o evento mais recente (CA6)")
        void cancelaPedidoPendente() {
            service.report(atleta, "dor no joelho");
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);

            service.report(atleta, "a dor voltou");

            InjuryEvent pedido = unico(InjuryEventKind.CLEARANCE_REQUESTED);
            entityManager.refresh(pedido);
            assertThat(pedido.getRequestStatus()).isEqualTo(ClearanceRequestStatus.CANCELLED);
            assertThat(pedido.getResolvedAt()).isNotNull();
            InjuryEvent ultimoReporte = eventos(InjuryEventKind.REPORTED).get(1);
            entityManager.refresh(ultimoReporte);
            assertThat(ultimoReporte.getCreatedAt()).isAfter(pedido.getCreatedAt());
        }

        @Test
        @DisplayName("sub que não é UUID falha com SubjectInvalidoException e não grava nada")
        void subInvalido() {
            when(principalResolver.getCurrentSubject()).thenReturn("não-é-uuid");

            assertThatThrownBy(() -> service.report(atleta, "dor"))
                    .isInstanceOf(SubjectInvalidoException.class)
                    .hasMessageNotContaining("não-é-uuid");

            assertThat(eventos()).isEmpty();
            assertThat(recarregar().getTemLesao()).isFalse();
        }

        @Test
        @DisplayName("atleta de outro tenant responde not found e não grava nada (CA11)")
        void outroTenant() {
            TenantContext.setTenantId(novoTenant());

            assertThatThrownBy(() -> service.report(atleta, "dor")).isInstanceOf(ResourceNotFoundException.class);

            assertThat(eventos()).isEmpty();
        }
    }

    @Nested
    @DisplayName("requestClearance")
    class RequestClearance {

        @Test
        @DisplayName("com lesão ativa cria o pedido PENDING e não altera a lesão (CA7)")
        void criaPedido() {
            service.report(atleta, "dor no joelho");

            service.requestClearance(atleta, ClearanceSignal.LIBERADO_MEDICO);

            InjuryEvent e = unico(InjuryEventKind.CLEARANCE_REQUESTED);
            assertThat(e.getRequestStatus()).isEqualTo(ClearanceRequestStatus.PENDING);
            assertThat(e.getSignal()).isEqualTo(ClearanceSignal.LIBERADO_MEDICO);
            assertThat(e.getText()).isNull();
            assertThat(e.getAuthorRole()).isEqualTo(InjuryAuthorRole.ATHLETE);
            assertThat(recarregar().getTemLesao()).isTrue();
        }

        @Test
        @DisplayName("sem lesão ativa responde SEM_LESAO_ATIVA e não grava")
        void semLesao() {
            assertThatThrownBy(() -> service.requestClearance(atleta, ClearanceSignal.SEM_DOR))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("SEM_LESAO_ATIVA");
            assertThat(eventos()).isEmpty();
        }

        @Test
        @DisplayName("com pedido PENDING responde PEDIDO_JA_PENDENTE e o pedido segue o mesmo")
        void jaPendente() {
            service.report(atleta, "dor");
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);

            assertThatThrownBy(() -> service.requestClearance(atleta, ClearanceSignal.LIBERADO_MEDICO))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("PEDIDO_JA_PENDENTE");
            assertThat(eventos(InjuryEventKind.CLEARANCE_REQUESTED)).hasSize(1);
        }
    }

    @Nested
    @DisplayName("confirm")
    class Confirm {

        @Test
        @DisplayName("confirma o pedido pendente: libera, grava CLEARED do treinador e o pedido vira CONFIRMED (CA8)")
        void confirmaPedido() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);

            service.confirm(atleta, "retorno gradual");

            Atleta a = recarregar();
            assertThat(a.getTemLesao()).isFalse();
            assertThat(a.getDataUltimaLesao()).isEqualTo(LocalDate.now(clock));
            assertThat(a.getDescricaoLesao()).isNull();
            assertThat(a.getHistoricoLesoes()).endsWith("— liberada").doesNotContain("joelho");
            InjuryEvent pedido = unico(InjuryEventKind.CLEARANCE_REQUESTED);
            entityManager.refresh(pedido);
            assertThat(pedido.getRequestStatus()).isEqualTo(ClearanceRequestStatus.CONFIRMED);
            InjuryEvent cleared = unico(InjuryEventKind.CLEARED);
            assertThat(cleared.getAuthorRole()).isEqualTo(InjuryAuthorRole.COACH);
            assertThat(cleared.getAuthorUserId()).isEqualTo(sub);
            assertThat(cleared.getText()).isEqualTo("retorno gradual");
        }

        @Test
        @DisplayName("libera sem pedido do atleta e não mexe em nenhum pedido (CA9)")
        void semPedido() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);

            service.confirm(atleta, null);

            assertThat(recarregar().getTemLesao()).isFalse();
            assertThat(eventos(InjuryEventKind.CLEARANCE_REQUESTED)).isEmpty();
            assertThat(unico(InjuryEventKind.CLEARED).getText()).isNull();
        }

        @Test
        @DisplayName("lesão que veio do cadastro, sem nenhum evento, libera normalmente")
        void lesaoDoCadastro() {
            UUID doCadastro = novoAtleta(tenant, true, "lombalgia antiga");

            service.confirm(doCadastro, null);

            assertThat(atletaRepository.findById(doCadastro).orElseThrow().getTemLesao()).isFalse();
            assertThat(eventRepository.findEventosDoEpisodioAberto(tenant, doCadastro)).isEmpty();
            assertThat(clearedDe(doCadastro)).isEqualTo(1L);
        }

        @Test
        @DisplayName("sem lesão ativa responde SEM_LESAO_ATIVA e não grava")
        void semLesao() {
            assertThatThrownBy(() -> service.confirm(atleta, null))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("SEM_LESAO_ATIVA");
            assertThat(eventos()).isEmpty();
        }

        @Test
        @DisplayName("com reporte sem ciência responde LESAO_REPORTADA_NAO_VISTA, não grava e a lesão segue ativa (CA15)")
        void reporteNaoVisto() {
            service.report(atleta, "dor no joelho");

            assertThatThrownBy(() -> service.confirm(atleta, null))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("LESAO_REPORTADA_NAO_VISTA");

            assertThat(eventos(InjuryEventKind.CLEARED)).isEmpty();
            assertThat(recarregar().getTemLesao()).isTrue();
        }

        @Test
        @DisplayName("depois da ciência, a mesma chamada libera")
        void depoisDaCiencia() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);

            service.confirm(atleta, null);

            assertThat(recarregar().getTemLesao()).isFalse();
        }

        @Test
        @DisplayName("depois de uma recusa do episódio responde SEM_PEDIDO_PENDENTE e não grava CLEARED (CA34)")
        void depoisDeRecusa() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);
            service.decline(atleta, "mais uma semana");

            assertThatThrownBy(() -> service.confirm(atleta, null))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("SEM_PEDIDO_PENDENTE");

            assertThat(eventos(InjuryEventKind.CLEARED)).isEmpty();
            assertThat(recarregar().getTemLesao()).isTrue();
        }
    }

    @Nested
    @DisplayName("decline")
    class Decline {

        @Test
        @DisplayName("recusa o pedido, mantém a lesão e guarda a observação só no evento (CA10)")
        void recusa() {
            service.report(atleta, "dor no joelho");
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);

            service.decline(atleta, "mais uma semana");

            InjuryEvent pedido = unico(InjuryEventKind.CLEARANCE_REQUESTED);
            entityManager.refresh(pedido);
            assertThat(pedido.getRequestStatus()).isEqualTo(ClearanceRequestStatus.DECLINED);
            InjuryEvent recusa = unico(InjuryEventKind.CLEARANCE_DECLINED);
            assertThat(recusa.getText()).isEqualTo("mais uma semana");
            assertThat(recusa.getAuthorRole()).isEqualTo(InjuryAuthorRole.COACH);
            assertThat(recarregar().getTemLesao()).isTrue();
        }

        @Test
        @DisplayName("sem pedido pendente responde SEM_PEDIDO_PENDENTE e não grava")
        void semPedido() {
            service.report(atleta, "dor");

            assertThatThrownBy(() -> service.decline(atleta, null))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("SEM_PEDIDO_PENDENTE");
            assertThat(eventos(InjuryEventKind.CLEARANCE_DECLINED)).isEmpty();
        }
    }

    @Nested
    @DisplayName("acknowledge")
    class Acknowledge {

        @Test
        @DisplayName("uma ciência cobre todos os reportes pendentes e não altera a lesão")
        void umaCienciaCobreTodos() {
            service.report(atleta, "dor no joelho");
            service.report(atleta, "a dor voltou");

            service.acknowledge(atleta);

            assertThat(eventos(InjuryEventKind.ACKNOWLEDGED)).hasSize(1);
            assertThat(eventRepository.existeReporteEmAberto(tenant, atleta)).isFalse();
            assertThat(recarregar().getDescricaoLesao()).isEqualTo("dor no joelho");
        }

        @Test
        @DisplayName("repetida, sem reporte em aberto, não grava evento")
        void idempotente() {
            service.report(atleta, "dor");
            service.acknowledge(atleta);

            service.acknowledge(atleta);

            assertThat(eventos(InjuryEventKind.ACKNOWLEDGED)).hasSize(1);
        }

        @Test
        @DisplayName("atleta sem nenhum reporte: não grava evento")
        void semReporte() {
            service.acknowledge(atleta);

            assertThat(eventos()).isEmpty();
        }
    }

    @Nested
    @DisplayName("registrarLiberacaoPeloCadastro")
    class LiberacaoPeloCadastro {

        @Test
        @DisplayName("com reporte sem ciência responde LESAO_REPORTADA_NAO_VISTA e não grava (CA15)")
        void bloqueiaSemCiencia() {
            service.report(atleta, "dor no joelho");

            assertThatThrownBy(() -> service.registrarLiberacaoPeloCadastro(atletaEntidade()))
                    .isInstanceOf(DomainConflictCodeException.class)
                    .extracting("code").isEqualTo("LESAO_REPORTADA_NAO_VISTA");
            assertThat(eventos(InjuryEventKind.CLEARED)).isEmpty();
        }

        @Test
        @DisplayName("depois da ciência grava CLEARED do treinador e o pedido pendente vira CONFIRMED (CA16)")
        void liberaEResolvePedido() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);

            service.registrarLiberacaoPeloCadastro(atletaEntidade());

            InjuryEvent pedido = unico(InjuryEventKind.CLEARANCE_REQUESTED);
            entityManager.refresh(pedido);
            assertThat(pedido.getRequestStatus()).isEqualTo(ClearanceRequestStatus.CONFIRMED);
            InjuryEvent cleared = unico(InjuryEventKind.CLEARED);
            assertThat(cleared.getAuthorRole()).isEqualTo(InjuryAuthorRole.COACH);
            assertThat(cleared.getAuthorUserId()).isEqualTo(sub);
        }

        @Test
        @DisplayName("depois de uma recusa, o cadastro libera: é o caminho que o SEM_PEDIDO_PENDENTE indica (CA34)")
        void depoisDeRecusaLibera() {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);
            service.requestClearance(atleta, ClearanceSignal.SEM_DOR);
            service.decline(atleta, null);

            service.registrarLiberacaoPeloCadastro(atletaEntidade());

            assertThat(eventos(InjuryEventKind.CLEARED)).hasSize(1);
        }

        private Atleta atletaEntidade() {
            return atletaRepository.findById(atleta).orElseThrow();
        }
    }

    @Test
    @DisplayName("as cinco escritas fazem @CacheEvict de atletas, atletas-list e metadados-atleta (D5)")
    void cacheEvictNasCincoEscritas() {
        Set<String> esperado = Set.of("atletas", "atletas-list", "metadados-atleta");
        List<String> escritas = List.of("report", "requestClearance", "confirm", "decline", "acknowledge");

        for (String nome : escritas) {
            Method m = java.util.Arrays.stream(InjuryClearanceServiceImpl.class.getDeclaredMethods())
                    .filter(x -> x.getName().equals(nome)).findFirst().orElseThrow();
            Caching caching = m.getAnnotation(Caching.class);
            Set<String> caches = java.util.Arrays.stream(caching.evict())
                    .map(CacheEvict::value).flatMap(java.util.Arrays::stream).collect(Collectors.toSet());
            assertThat(caches).as(nome).isEqualTo(esperado);
        }
    }

    // ---- helpers ----

    private List<InjuryEvent> eventos() {
        entityManager.flush();
        return entityManager.createQuery(
                "select e from InjuryEvent e where e.athleteId = :a order by e.createdAt", InjuryEvent.class)
                .setParameter("a", atleta).getResultList();
    }

    private List<InjuryEvent> eventos(InjuryEventKind kind) {
        return eventos().stream().filter(e -> e.getKind() == kind).toList();
    }

    private long clearedDe(UUID id) {
        return entityManager.createQuery(
                "select count(e) from InjuryEvent e where e.athleteId = :a and e.kind = :k", Long.class)
                .setParameter("a", id).setParameter("k", InjuryEventKind.CLEARED).getSingleResult();
    }

    private InjuryEvent unico(InjuryEventKind kind) {
        List<InjuryEvent> e = eventos(kind);
        assertThat(e).as(kind.name()).hasSize(1);
        return e.get(0);
    }

    private Atleta recarregar() {
        entityManager.flush();
        Atleta a = atletaRepository.findById(atleta).orElseThrow();
        entityManager.refresh(a);
        return a;
    }

    private UUID novoTenant() {
        Assessoria t = new Assessoria();
        t.setNome("Assessoria Clearance");
        t.setDominio("clearance-" + UUID.randomUUID());
        t.setPlano(PlanoAssessoria.BASIC);
        return assessoriaRepository.save(t).getId();
    }

    @Nested
    @DisplayName("atleta INATIVO (CA37)")
    class AtletaInativo {

        private void inativar() {
            Atleta a = recarregar();
            a.setAtivo(AtletaStatus.INATIVO);
            atletaRepository.save(a);
            entityManager.flush();
            entityManager.clear();
        }

        @Test
        @DisplayName("report responde 404 e não grava evento nem lesão")
        void reportNaoEncontra() {
            inativar();

            assertThatThrownBy(() -> service.report(atleta, "dor no joelho"))
                    .isInstanceOf(ResourceNotFoundException.class);

            assertThat(eventos()).isEmpty();
            assertThat(recarregar().getTemLesao()).isFalse();
            assertThat(recarregar().getDescricaoLesao()).isNull();
        }

        @Test
        @DisplayName("requestClearance responde 404 mesmo com lesão ativa e não grava pedido")
        void pedidoNaoEncontra() {
            service.report(atleta, "dor no joelho");
            inativar();

            assertThatThrownBy(() -> service.requestClearance(atleta, ClearanceSignal.LIBERADO_MEDICO))
                    .isInstanceOf(ResourceNotFoundException.class);

            assertThat(eventos()).hasSize(1);
        }
    }

    private UUID novoAtleta(UUID tenantId, boolean temLesao, String descricao) {
        Atleta a = new Atleta();
        a.setNome("Atleta Clearance");
        a.setEmail("clearance-" + UUID.randomUUID() + "@test.com");
        a.setObjetivo("Correr 5km");
        a.setNivelExperiencia(NivelExperiencia.INICIANTE);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setTemLesao(temLesao);
        a.setDescricaoLesao(descricao);
        a.setAssessoria(assessoriaRepository.getReferenceById(tenantId));
        return atletaRepository.save(a).getId();
    }
}
