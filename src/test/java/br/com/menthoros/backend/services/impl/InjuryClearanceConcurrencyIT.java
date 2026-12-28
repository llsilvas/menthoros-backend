package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.AthleteInviteAcceptInputDto;
import br.com.menthoros.backend.entity.AthleteInvite;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AthleteInviteRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.security.AuthenticatedPrincipalResolver;
import br.com.menthoros.backend.security.InviteToken;
import br.com.menthoros.backend.services.AthleteInviteService;
import br.com.menthoros.backend.services.AtletaProgressService;
import br.com.menthoros.backend.services.InjuryClearanceService;
import br.com.menthoros.backend.services.KeycloakOrganizationGateway;
import br.com.menthoros.backend.services.UsuarioSyncService;
import br.com.menthoros.backend.services.onboarding.OnboardingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * add-injury-clearance-flow, task 2.5 (D7, ADR-0016): a trava de linha de {@code tb_atleta} no Postgres de
 * verdade. O lock e o {@code READ_COMMITTED} não são reais em H2. Sem {@code @Transactional} na classe: cada
 * lado precisa de transação e conexão próprias.
 *
 * <p>Padrão do duelo: a transação A faz a operação e <strong>segura o commit</strong>; a B começa, e o teste
 * só libera a A depois de ver, em {@code pg_stat_activity}, que a B está esperando a trava. Assim a ordem
 * é a do enunciado e não depende de sleep.</p>
 */
@DisplayName("Concorrência de lesão — trava de linha do atleta")
class InjuryClearanceConcurrencyIT extends AbstractIntegrationTest {

    private static final String TOKEN = "token-de-concorrencia";

    @Autowired private InjuryClearanceService service;
    @Autowired private OnboardingService onboardingService;
    @Autowired private UsuarioSyncService usuarioSyncService;
    @Autowired private AthleteInviteService athleteInviteService;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private InjuryEventRepository eventRepository;
    @Autowired private PerfilOnboardingAtletaRepository perfilRepository;
    @Autowired private AthleteInviteRepository inviteRepository;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private AuthenticatedPrincipalResolver principalResolver;
    @MockitoBean private AtletaProgressService atletaProgressService;
    @MockitoBean private KeycloakOrganizationGateway keycloak;

    @Test
    @DisplayName("registrarLiberacaoPeloCadastro sem transação do chamador é recusado")
    void liberacaoPeloCadastroExigeTransacao() {
        assertThatThrownBy(() -> service.registrarLiberacaoPeloCadastro(new Atleta()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private final TransactionTemplate tx() {
        return new TransactionTemplate(txManager);
    }

    private UUID tenant;
    private UUID atleta;
    private final UUID sub = UUID.randomUUID();

    @AfterEach
    void limpa() {
        TenantContext.clear();
    }

    // ---- reporte x liberação ----

    @Test
    @DisplayName("reporte que entra antes: a liberação responde LESAO_REPORTADA_NAO_VISTA e a lesão segue ativa")
    void reporteAntesDaLiberacao() throws Exception {
        novo(true, "lombalgia");

        Throwable b = duelo(() -> service.report(atleta, "dor de novo"), () -> service.confirm(atleta, null));

        assertThat(b).isInstanceOf(DomainConflictCodeException.class);
        assertThat(((DomainConflictCodeException) b).getCode()).isEqualTo("LESAO_REPORTADA_NAO_VISTA");
        assertThat(eventos(InjuryEventKind.CLEARED)).isEmpty();
        assertThat(recarregar().getTemLesao()).isTrue();
    }

    @Test
    @DisplayName("liberação que entra antes: o reporte abre um episódio novo, com a lesão ativa de novo")
    void liberacaoAntesDoReporte() throws Exception {
        novo(true, "lombalgia");

        Throwable b = duelo(() -> service.confirm(atleta, null), () -> service.report(atleta, "dor nova"));

        assertThat(b).isNull();
        Atleta a = recarregar();
        assertThat(a.getTemLesao()).isTrue();
        assertThat(a.getDescricaoLesao()).isEqualTo("dor nova");
        assertThat(eventos(InjuryEventKind.CLEARED)).hasSize(1);
        assertThat(eventRepository.existeReporteEmAberto(tenant, atleta)).isTrue();
    }

    // ---- sinal x liberação ----

    @Test
    @DisplayName("pedido que entra antes: a liberação resolve o PENDING como CONFIRMED")
    void pedidoAntesDaLiberacao() throws Exception {
        novoComLesaoVista();

        Throwable b = duelo(() -> service.requestClearance(atleta, ClearanceSignal.SEM_DOR),
                () -> service.confirm(atleta, null));

        assertThat(b).isNull();
        assertThat(recarregar().getTemLesao()).isFalse();
        assertThat(eventos(InjuryEventKind.CLEARANCE_REQUESTED)).singleElement()
                .satisfies(e -> assertThat(e.getRequestStatus()).isEqualTo(ClearanceRequestStatus.CONFIRMED));
    }

    @Test
    @DisplayName("liberação que entra antes: o pedido responde SEM_LESAO_ATIVA e não sobra PENDING órfão")
    void liberacaoAntesDoPedido() throws Exception {
        novoComLesaoVista();

        Throwable b = duelo(() -> service.confirm(atleta, null),
                () -> service.requestClearance(atleta, ClearanceSignal.SEM_DOR));

        assertThat(codigo(b)).isEqualTo("SEM_LESAO_ATIVA");
        assertThat(eventos(InjuryEventKind.CLEARANCE_REQUESTED)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from tb_injury_event where athlete_id = ? "
                + "and request_status = 'PENDING'", Integer.class, atleta)).isZero();
    }

    // ---- recusa x liberação ----

    @Test
    @DisplayName("recusa que commita primeiro (CA34, CA35): a liberação responde SEM_PEDIDO_PENDENTE e não grava CLEARED")
    void recusaAntesDaLiberacao() throws Exception {
        novoComPedidoPendente();

        Throwable b = duelo(() -> service.decline(atleta, "mais uma semana"), () -> service.confirm(atleta, null));

        assertThat(codigo(b)).isEqualTo("SEM_PEDIDO_PENDENTE");
        assertThat(eventos(InjuryEventKind.CLEARED)).isEmpty();
        assertThat(recarregar().getTemLesao()).isTrue();
    }

    @Test
    @DisplayName("liberação que commita primeiro (CA35): a recusa responde SEM_PEDIDO_PENDENTE")
    void liberacaoAntesDaRecusa() throws Exception {
        novoComPedidoPendente();

        Throwable b = duelo(() -> service.confirm(atleta, null), () -> service.decline(atleta, null));

        assertThat(codigo(b)).isEqualTo("SEM_PEDIDO_PENDENTE");
        assertThat(eventos(InjuryEventKind.CLEARANCE_DECLINED)).isEmpty();
        assertThat(recarregar().getTemLesao()).isFalse();
    }

    // ---- concluirOnboarding x reporte (uma única transação que lê, recebe o reporte commitado e conclui) ----

    @Test
    @DisplayName("concluirOnboarding com o Atleta já no contexto: o reporte commitado no meio sobrevive")
    void concluirComAtletaNoContexto() throws Exception {
        novoComRascunho();
        when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atleta);

        concluirDepoisDeUmReporte(true);

        Atleta a = recarregar();
        assertThat(a.getTemLesao()).isTrue();
        assertThat(a.getDescricaoLesao()).isEqualTo("dor durante o onboarding");
        assertThat(a.getObjetivo()).isEqualTo("Maratona sub 4");
    }

    @Test
    @DisplayName("concluirOnboarding sem o Atleta no contexto: o reporte commitado no meio sobrevive")
    void concluirSemAtletaNoContexto() throws Exception {
        novoComRascunho();
        when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atleta);

        concluirDepoisDeUmReporte(false);

        Atleta a = recarregar();
        assertThat(a.getTemLesao()).isTrue();
        assertThat(a.getDescricaoLesao()).isEqualTo("dor durante o onboarding");
        assertThat(a.getObjetivo()).isEqualTo("Maratona sub 4");
    }

    // ---- vínculo de usuário no primeiro acesso e aceite de convite ----

    @Test
    @DisplayName("vínculo de usuário no primeiro acesso (usuario == null) não sobrescreve o reporte concorrente (CA36)")
    void vinculoDeUsuario() throws Exception {
        novo(false, null);

        Throwable b = duelo(() -> service.report(atleta, "dor antes do vínculo"),
                () -> usuarioSyncService.syncUsuarioFromJwt(jwtAtleta(), tenant));

        assertThat(b).isNull();
        Atleta a = recarregar();
        assertThat(a.getUsuario()).isNotNull();
        assertThat(a.getTemLesao()).isTrue();
        assertThat(a.getDescricaoLesao()).isEqualTo("dor antes do vínculo");
    }

    @Test
    @DisplayName("atleta já vinculado não toma a trava: o sync termina enquanto outra transação segura a linha")
    void atletaVinculadoNaoTomaTrava() throws Exception {
        novo(false, null);
        usuarioSyncService.syncUsuarioFromJwt(jwtAtleta(), tenant);
        CountDownLatch travou = new CountDownLatch(1);
        CountDownLatch liberar = new CountDownLatch(1);
        CompletableFuture<Void> a = CompletableFuture.runAsync(() -> comTenant(() ->
                tx().executeWithoutResult(s -> {
                    service.report(atleta, "segurando a linha");
                    travou.countDown();
                    esperar(liberar);
                })));
        assertThat(travou.await(15, TimeUnit.SECONDS)).isTrue();

        try {
            CompletableFuture.runAsync(() -> comTenant(() ->
                    usuarioSyncService.syncUsuarioFromJwt(jwtAtleta(), tenant))).get(10, TimeUnit.SECONDS);
        } finally {
            liberar.countDown();
            a.get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("aceite de convite não sobrescreve o reporte feito durante a chamada ao Keycloak (CA36)")
    void aceiteDeConvite() throws Exception {
        novo(false, null);
        UUID usuarioKeycloak = UUID.randomUUID();
        Assessoria ass = assessoriaRepository.findById(tenant).orElseThrow();
        ass.setKeycloakOrganizationId("org-concorrencia");
        assessoriaRepository.save(ass);
        String email = atletaRepository.findById(atleta).orElseThrow().getEmail();
        inviteRepository.save(AthleteInvite.builder().atletaId(atleta).tenantId(tenant)
                .tokenHash(InviteToken.hashOf(TOKEN)).emailEnviado(email)
                .expiresAt(OffsetDateTime.now().plusDays(3)).build());
        when(keycloak.buscarUsuarioIdPorEmail(anyString())).thenReturn(Optional.empty());
        when(keycloak.criarUsuario(any())).thenReturn(usuarioKeycloak.toString());

        Throwable b = duelo(() -> service.report(atleta, "dor durante o convite"),
                () -> athleteInviteService.aceitar(new AthleteInviteAcceptInputDto(TOKEN, "Ana", "senha-muito-segura", null)));

        assertThat(b).isNull();
        Atleta a = recarregar();
        assertThat(a.getUsuario()).isNotNull();
        assertThat(a.getTemLesao()).isTrue();
        assertThat(a.getDescricaoLesao()).isEqualTo("dor durante o convite");
    }

    // ---- harness ----

    /**
     * A faz a operação e segura o commit; B começa; só quando B está esperando a trava o teste libera A.
     * Devolve o que B lançou, ou {@code null}. B roda como foi passada (sem transação em volta): o
     * {@code aceitar} é deliberadamente não transacional.
     */
    private Throwable duelo(Runnable a, Runnable b) throws Exception {
        CountDownLatch aTemTrava = new CountDownLatch(1);
        CountDownLatch liberarA = new CountDownLatch(1);
        CompletableFuture<Void> fa = CompletableFuture.runAsync(() -> comTenant(() ->
                tx().executeWithoutResult(s -> {
                    a.run();
                    aTemTrava.countDown();
                    esperar(liberarA);
                })));
        assertThat(aTemTrava.await(15, TimeUnit.SECONDS)).as("A obteve a trava").isTrue();

        CompletableFuture<Void> fb = CompletableFuture.runAsync(() -> comTenant(b));
        try {
            assertThat(esperandoTrava()).as("B ficou esperando a trava de A (B: %s)", situacao(fb)).isTrue();
            assertThat(fb).as("B não termina enquanto A segura a linha").isNotDone();
        } finally {
            liberarA.countDown();
        }
        fa.get(15, TimeUnit.SECONDS);
        try {
            fb.get(15, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (TimeoutException e) {
            throw new AssertionError("B não terminou depois que A liberou a trava", e);
        }
    }

    private static String situacao(CompletableFuture<Void> f) {
        if (!f.isDone()) {
            return "ainda rodando";
        }
        try {
            f.get();
            return "terminou sem erro";
        } catch (Exception e) {
            return "falhou: " + e.getCause();
        }
    }

    private boolean esperandoTrava() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer n = jdbc.queryForObject("select count(*) from pg_stat_activity "
                    + "where datname = current_database() and wait_event_type = 'Lock'", Integer.class);
            if (n != null && n > 0) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    /** Conclui o onboarding numa transação que já leu o atleta, depois de um reporte commitado por outra. */
    private void concluirDepoisDeUmReporte(boolean preCarregaAtleta) throws Exception {
        CountDownLatch leu = new CountDownLatch(1);
        CountDownLatch reportou = new CountDownLatch(1);
        CompletableFuture<Void> conclusao = CompletableFuture.runAsync(() -> comTenant(() ->
                tx().executeWithoutResult(s -> {
                    if (preCarregaAtleta) {
                        // o que o resolver do chamador atleta faz: o Atleta entra no contexto antes da trava
                        assertThat(atletaRepository.findById(atleta).orElseThrow().getTemLesao()).isFalse();
                    }
                    leu.countDown();
                    esperar(reportou);
                    onboardingService.concluirOnboarding(atleta, tenant, null, null, null, null, null);
                })));
        assertThat(leu.await(15, TimeUnit.SECONDS)).isTrue();

        comTenant(() -> service.report(atleta, "dor durante o onboarding"));
        // o rascunho precisa ser mais novo que o atleta, senão a conclusão recusa por "atleta editado depois"
        PerfilOnboardingAtleta p = perfilRepository.findByAtletaIdAndTenantId(atleta, tenant).orElseThrow();
        p.setRestricoes("toque");
        perfilRepository.save(p);
        reportou.countDown();
        conclusao.get(30, TimeUnit.SECONDS);
    }

    private void comTenant(Runnable r) {
        TenantContext.setTenantId(tenant);
        try {
            r.run();
        } finally {
            TenantContext.clear();
        }
    }

    private static void esperar(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch não liberado");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String codigo(Throwable t) {
        assertThat(t).isInstanceOf(DomainConflictCodeException.class);
        return ((DomainConflictCodeException) t).getCode();
    }

    private Jwt jwtAtleta() {
        Atleta a = atletaRepository.findById(atleta).orElseThrow();
        return Jwt.withTokenValue("t").header("alg", "none").subject(sub.toString())
                .claim("email", a.getEmail()).claim("given_name", "Ana").claim("family_name", "Atleta")
                .claim("email_verified", true).claim("realm_access", Map.of("roles", List.of("ATLETA")))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
    }

    // ---- fixtures ----

    private void novo(boolean temLesao, String descricao) {
        Assessoria t = new Assessoria();
        t.setNome("Assessoria Concorrência");
        t.setDominio("conc-" + UUID.randomUUID());
        t.setPlano(PlanoAssessoria.BASIC);
        tenant = assessoriaRepository.save(t).getId();

        Atleta a = new Atleta();
        a.setNome("Atleta Concorrência");
        a.setEmail("conc-" + UUID.randomUUID() + "@test.com");
        a.setObjetivo("Correr 5km");
        a.setNivelExperiencia(NivelExperiencia.INICIANTE);
        a.setAtivo(AtletaStatus.ATIVO);
        a.setTemLesao(temLesao);
        a.setDescricaoLesao(descricao);
        a.setAssessoria(assessoriaRepository.getReferenceById(tenant));
        atleta = atletaRepository.save(a).getId();
        when(principalResolver.getCurrentSubject()).thenReturn(sub.toString());
    }

    /** Lesão reportada e já vista pelo treinador: a liberação passa pela ciência. */
    private void novoComLesaoVista() {
        novo(false, null);
        comTenant(() -> {
            service.report(atleta, "dor no joelho");
            service.acknowledge(atleta);
        });
    }

    private void novoComPedidoPendente() {
        novoComLesaoVista();
        comTenant(() -> service.requestClearance(atleta, ClearanceSignal.SEM_DOR));
    }

    private void novoComRascunho() {
        novo(false, null);
        PerfilOnboardingAtleta p = new PerfilOnboardingAtleta();
        p.setAtleta(atletaRepository.findById(atleta).orElseThrow());
        p.setTenantId(tenant);
        p.setObjetivo("Maratona sub 4");
        p.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        p.setDiasDisponiveis(new java.util.ArrayList<>(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA)));
        p.setVolumeSemanalMax(40);
        p.setTemLesao(false);
        p.setDispositivoMarca(DispositivoMarca.GARMIN);
        perfilRepository.save(p);
    }

    private Atleta recarregar() {
        return atletaRepository.findById(atleta).orElseThrow();
    }

    private List<InjuryEvent> eventos(InjuryEventKind kind) {
        return jdbc.queryForList("select id from tb_injury_event where athlete_id = ? and kind = ?", atleta, kind.name())
                .stream().map(r -> eventRepository.findById((UUID) r.get("id")).orElseThrow()).toList();
    }
}
