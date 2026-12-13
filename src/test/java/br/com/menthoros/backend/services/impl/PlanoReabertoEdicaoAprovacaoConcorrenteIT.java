package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.PlanoReviewService;
import br.com.menthoros.backend.services.TreinoPlanejadoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * add-reopened-plan-workout-freeze, D7 / N7h: edição e aprovação do mesmo plano reaberto, nas duas
 * ordens, contra Postgres real. A primeira operação roda numa transação que segura o lock do plano
 * por um instante depois de agir; a segunda começa nesse intervalo e tem de esperar.
 *
 * <ul>
 *   <li>Aprovação primeiro: a edição lê o plano já {@code APROVADO} e não liga o marcador. Sem o
 *       lock, leria {@code AGUARDANDO_REVISAO} e deixaria um treino em revisão num plano aprovado,
 *       invisível ao atleta para sempre.</li>
 *   <li>Edição primeiro: a aprovação vê o marcador ligado e o limpa.</li>
 * </ul>
 *
 * <p>Sem {@code @Transactional} de propósito: cada thread precisa da sua transação.
 */
@DisplayName("Plano reaberto — edição × aprovação concorrentes")
@TestPropertySource(properties = "onboarding.migrate-existing.enabled=false")
class PlanoReabertoEdicaoAprovacaoConcorrenteIT extends AbstractIntegrationTest {

    private static final long SEGURA_LOCK_MS = 700;

    @Autowired private TreinoPlanejadoService treinoService;
    @Autowired private PlanoReviewService reviewService;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private PlanoMetadadosRepository metadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private Assessoria assessoria;
    private PlanoMetaDados metadados;
    private PlanoSemanal plano;
    private UUID treinoId;

    @BeforeEach
    void preparar() {
        assessoria = new Assessoria();
        assessoria.setNome("Assessoria Reaberto");
        assessoria.setDominio("reaberto-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta novo = new Atleta();
        novo.setNome("Atleta Reaberto");
        novo.setObjetivo("Terminar os 10k");
        novo.setNivelExperiencia(NivelExperiencia.INICIANTE);
        novo.setAtivo(AtletaStatus.ATIVO);
        novo.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA));
        novo.setDiaPreferidoLongo(DiaSemana.QUARTA);
        novo.setAssessoria(assessoria);
        Atleta atleta = atletaRepository.save(novo);

        metadados = new PlanoMetaDados();
        metadados.setAtleta(atleta);
        metadados.setAssessoria(assessoria);
        metadados.setDiaPreferidoLongo(DiaSemana.QUARTA);
        metadados = metadadosRepository.save(metadados);

        LocalDate segunda = LocalDate.now().with(java.time.DayOfWeek.MONDAY).plusWeeks(1);
        plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(assessoria);
        plano.setPlanoMetaDados(metadados);
        plano.setSemanaInicio(segunda);
        plano.setSemanaFim(segunda.plusDays(6));
        plano.setVolumePlanejadoKm(new BigDecimal("8.000"));
        plano.setVolumeAlvoKm(new BigDecimal("8.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
        plano.setMotivoReabertura(MotivoReaberturaRevisao.PROVA_INSERIDA);
        plano.setReabertoEm(LocalDateTime.now());

        TreinoPlanejado t = new TreinoPlanejado();
        t.setPlanoSemanal(plano);
        t.setAtleta(atleta);
        t.setTenantId(assessoria.getId());
        t.setDiaSemana(DiaSemana.SEGUNDA);
        t.setDataTreino(segunda);
        t.setTipoTreino(TipoTreino.CONTINUO);
        t.setDuracaoMin(Duration.ofMinutes(40));
        t.setDistanciaKm(new BigDecimal("8.000"));
        plano.setTreinosPlanejados(new ArrayList<>(List.of(t)));
        plano = planoSemanalRepository.save(plano);
        treinoId = plano.getTreinosPlanejados().getFirst().getId();
    }

    @AfterEach
    void limpar() {
        TenantContext.clear();
        planoSemanalRepository.deleteById(plano.getId());
        metadadosRepository.deleteById(metadados.getId());
    }

    @Test
    @DisplayName("aprovação primeiro: a edição espera, lê o plano aprovado e não liga o marcador")
    void aprovacaoPrimeiro() throws Exception {
        correr(() -> reviewService.aprovarPlano(plano.getId(), assessoria.getId()), this::editar);

        assertPlanoAprovadoSemTreinoEmRevisao();
    }

    @Test
    @DisplayName("edição primeiro: a aprovação espera e publica o treino editado")
    void edicaoPrimeiro() throws Exception {
        correr(this::editar, () -> reviewService.aprovarPlano(plano.getId(), assessoria.getId()));

        assertPlanoAprovadoSemTreinoEmRevisao();
    }

    private Object editar() {
        return treinoService.editarTreino(plano.getId(), treinoId,
                new TreinoPlanejadoPatchDto(null, "editado na corrida", null, null, null, null, null, null, null,
                        br.com.menthoros.backend.enums.WorkoutEditReason.LOAD));
    }

    /**
     * {@code primeira} age dentro de uma transação que segura o lock por {@link #SEGURA_LOCK_MS};
     * {@code segunda} começa assim que a primeira agiu.
     */
    private void correr(Callable<?> primeira, Callable<?> segunda) throws Exception {
        UUID tenant = assessoria.getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch agiu = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> f1 = pool.submit(() -> comTenant(tenant, () -> tx.execute(status -> {
                try {
                    primeira.call();
                    agiu.countDown();
                    Thread.sleep(SEGURA_LOCK_MS);
                    return null;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            })));
            Future<?> f2 = pool.submit(() -> {
                assertThat(agiu.await(10, TimeUnit.SECONDS)).isTrue();
                return comTenant(tenant, segunda);
            });
            f1.get(30, TimeUnit.SECONDS); // exceção aqui é falha do teste
            f2.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Object comTenant(UUID tenant, Callable<?> acao) throws Exception {
        // A edição em plano aprovado registra o autor; o caminho real recebe o JWT do treinador.
        org.springframework.security.oauth2.jwt.Jwt jwt = org.springframework.security.oauth2.jwt.Jwt
                .withTokenValue("token-it").header("alg", "none").subject("coach-it")
                .claim("tenant_id", tenant.toString()).build();
        try {
            TenantContext.setTenantId(tenant);
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt));
            return acao.call();
        } finally {
            TenantContext.clear();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void assertPlanoAprovadoSemTreinoEmRevisao() {
        UUID tenant = assessoria.getId();
        assertThat(planoSemanalRepository.findByIdAndTenantId(plano.getId(), tenant).orElseThrow().getReviewStatus())
                .isEqualTo(PlanoReviewStatus.APROVADO);
        TreinoPlanejado treino = treinoRepository.findByIdAndTenantId(treinoId, tenant).orElseThrow();
        assertThat(treino.getDescricao()).isEqualTo("editado na corrida");
        assertThat(treino.isRevisaoPendente())
                .as("nenhum treino em revisão num plano aprovado")
                .isFalse();
    }
}
