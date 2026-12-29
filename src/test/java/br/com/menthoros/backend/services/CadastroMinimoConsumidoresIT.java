package br.com.menthoros.backend.services;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto;
import br.com.menthoros.backend.dto.input.AtletaInputDto;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import br.com.menthoros.backend.security.AuthenticatedAtletaResolver;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ModoGeracaoPlano;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.Sexo;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.helper.PlanGenerationContext;
import br.com.menthoros.backend.services.helper.PlanGenerationContextLoader;
import br.com.menthoros.backend.services.onboarding.OnboardingService;
import br.com.menthoros.backend.services.prompt.PlanoTreinoPromptBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * add-athlete-minimum-registration: quem lê o atleta aguenta o cadastro só com nome e e-mail (CA13), e a
 * liberação não se perde quando corre junto com a conclusão do onboarding (CA9/CA15).
 * Sem {@code @Transactional} na classe: os serviços abrem as próprias transações.
 */
class CadastroMinimoConsumidoresIT extends AbstractIntegrationTest {

    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private PerfilOnboardingAtletaRepository perfilRepository;
    @Autowired private AtletaService atletaService;
    @Autowired private CoachDashboardService coachDashboardService;
    @Autowired private CoachAthleteProfileService coachAthleteProfileService;
    @Autowired private CoachAttentionQueueService coachAttentionQueueService;
    @Autowired private TsbService tsbService;
    @Autowired private OnboardingService onboardingService;
    @Autowired private PlanGenerationContextLoader loader;
    @Autowired private PlanoTreinoPromptBuilder promptBuilder;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private ObjectMapper objectMapper;
    @MockitoBean private AuthenticatedAtletaResolver atletaResolver;

    private Assessoria assessoria;
    private UUID tenantId;

    @BeforeEach
    void preparar() {
        assessoria = new Assessoria();
        assessoria.setNome("Assessoria Mínimo");
        assessoria.setDominio("minimo-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);
        tenantId = assessoria.getId();
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void limpar() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("carteira, perfil, lista e fila de atenção abrem com atleta só com nome e e-mail")
    void telasAbrem() throws Exception {
        Atleta atleta = minimo();

        var carteira = coachDashboardService.getRoster();
        assertThat(carteira).singleElement()
                .satisfies(r -> assertThat(r.registrationBlocked()).isTrue())
                .satisfies(r -> assertThat(r.pendingFields()).contains("objetivo", "pesoKg", "onboarding"));
        var perfil = coachAthleteProfileService.buscarPerfil(atleta.getId());
        var lista = atletaService.getAllAtletas(null, null, null);
        assertThat(lista).hasSize(1);
        objectMapper.writeValueAsString(List.of(carteira, perfil, lista));
        coachAttentionQueueService.getAttentionQueue();
        coachAttentionQueueService.getSinaisParaAtleta(atleta.getId(), 5);
    }

    @Test
    @DisplayName("o cálculo de carga termina sem data de nascimento, sexo, peso nem altura")
    void cargaTermina() {
        Atleta atleta = minimo();
        TreinoRealizado treino = new TreinoRealizado();
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(LocalDate.now().minusDays(3));
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatus(TreinoExecucaoStatus.REALIZADO);
        treino.setFonteDados(FonteDados.MANUAL);
        treinoRealizadoRepository.save(treino);

        tsbService.recalcularHistoricoCompleto(atleta.getId());

        assertThat(coachDashboardService.getRoster()).singleElement()
                .satisfies(r -> assertThat(r.ctl()).isNotNull());
    }

    @Test
    @DisplayName("o prompt é montado para atleta anterior à regra, sem os campos físicos")
    void promptSemCamposFisicos() {
        Atleta atleta = minimo();
        atleta.setRequiresOnboarding(false);
        atleta.setObjetivo("Correr 5km");
        atleta.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SABADO));
        atletaRepository.save(atleta);

        PlanGenerationContext ctx = loader.load(atleta.getId(), ModoGeracaoPlano.PROXIMA_SEMANA);
        var prompt = promptBuilder.buildOptimizedPrompt(
                ctx.atleta(), ctx.metaDados(), ctx.proximaProva(), ctx.semanaInicio(), null);

        assertThat(prompt.user()).contains("Correr 5km");
    }

    @Test
    @DisplayName("a conclusão do onboarding espera a liberação e não apaga a lesão que o treinador informou")
    void liberacaoContraConclusao() throws Exception {
        Atleta atleta = comSeteCampos();
        rascunho(atleta);

        CountDownLatch liberou = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        CompletableFuture<Void> liberacao = noTenant(() -> new TransactionTemplate(txManager)
                .executeWithoutResult(s -> {
                    atletaService.liberarParaTreino(atleta.getId(), new LiberacaoTreinoInputDto(true, "joelho"));
                    liberou.countDown();
                    aguardar(commit);
                }));
        assertThat(liberou.await(10, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> conclusao = noTenant(() -> onboardingService.concluirOnboarding(
                atleta.getId(), tenantId, null, null, null, null, null));
        assertThatThrownBy(() -> conclusao.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
        commit.countDown();
        liberacao.get(10, TimeUnit.SECONDS);
        conclusao.get(10, TimeUnit.SECONDS);

        Atleta salvo = atletaRepository.findByIdAndTenantId(atleta.getId(), tenantId).orElseThrow();
        assertThat(salvo.getTemLesao()).isTrue();
        assertThat(salvo.getDescricaoLesao()).isEqualTo("joelho");
        assertThat(salvo.getRegistrationCompletedAt()).isNotNull();
    }

    @Test
    @DisplayName("sete campos preenchidos: a conclusão do onboarding pelo atleta encerra a pendência (CA7)")
    void conclusaoEncerra() {
        Atleta atleta = comSeteCampos();
        rascunho(atleta);

        onboardingService.concluirOnboarding(atleta.getId(), tenantId, null, null, null, null, null);

        assertThat(recarregar(atleta).getRegistrationCompletedAt()).isNotNull();
    }

    @Test
    @DisplayName("onboarding antes dos campos: a edição que completa encerra, e apagar o dia longo não reabre (CA7, CA8)")
    void edicaoEncerraENaoReabre() throws Exception {
        Atleta atleta = minimo();
        rascunho(atleta);
        onboardingService.concluirOnboarding(atleta.getId(), tenantId, null, null, null, null, null);
        assertThat(recarregar(atleta).getRegistrationCompletedAt()).isNull();

        editar(atleta, """
                "objetivo":"Correr 5km","diasDisponiveis":["SEGUNDA","SABADO"],"diaPreferidoLongo":"SABADO",
                "dataNascimento":"1990-01-01","sexo":"FEMININO","pesoKg":60,"alturaCm":165""");
        Instant encerradoEm = recarregar(atleta).getRegistrationCompletedAt();
        assertThat(encerradoEm).isNotNull();

        editar(atleta, "\"diasDisponiveis\":[\"SEGUNDA\"]");

        Atleta salvo = recarregar(atleta);
        assertThat(salvo.getDiaPreferidoLongo()).isNull();
        assertThat(salvo.getRegistrationCompletedAt()).isEqualTo(encerradoEm);
    }

    private void editar(Atleta atleta, String campos) throws Exception {
        String json = "{\"nome\":\"Atleta Mínimo\",\"email\":\"" + atleta.getEmail() + "\"," + campos + "}";
        atletaService.updateAtleta(atleta.getId(), objectMapper.readValue(json, AtletaInputDto.class));
    }

    private Atleta recarregar(Atleta atleta) {
        return atletaRepository.findByIdAndTenantId(atleta.getId(), tenantId).orElseThrow();
    }

    private void rascunho(Atleta atleta) {
        PerfilOnboardingAtleta rascunho = new PerfilOnboardingAtleta();
        rascunho.setAtleta(atleta);
        rascunho.setTenantId(tenantId);
        rascunho.setDispositivoMarca(DispositivoMarca.GARMIN);
        rascunho.setTemLesao(false);
        perfilRepository.save(rascunho);
        when(atletaResolver.resolverAtletaIdAtual()).thenReturn(atleta.getId());
    }

    private Atleta comSeteCampos() {
        Atleta atleta = minimo();
        atleta.setObjetivo("Correr 5km");
        atleta.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.SABADO));
        atleta.setDiaPreferidoLongo(DiaSemana.SABADO);
        atleta.setDataNascimento(LocalDate.of(1990, 1, 1));
        atleta.setSexo(Sexo.FEMININO);
        atleta.setPesoKg(new BigDecimal("60"));
        atleta.setAlturaCm(new BigDecimal("165"));
        return atletaRepository.save(atleta);
    }

    private Atleta minimo() {
        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Mínimo");
        atleta.setEmail("minimo-" + UUID.randomUUID() + "@test.com");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setRequiresOnboarding(true);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private CompletableFuture<Void> noTenant(Runnable acao) {
        return CompletableFuture.runAsync(() -> {
            TenantContext.setTenantId(tenantId);
            try {
                acao.run();
            } finally {
                TenantContext.clear();
            }
        });
    }

    private static void aguardar(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch não liberado");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
