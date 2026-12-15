package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.EtapaInputDto;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.PlannedWorkoutPromptReader;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.services.plano.ProvaNoPlanoService;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.PlanoReviewService;
import br.com.menthoros.backend.services.TreinoPlanejadoService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * add-reopened-plan-derived-views, D3: o leitor do bloco {@code planned} usa um snapshot só. Edição de etapas
 * confirmada por outra transação depois do início da leitura não entra na narrativa.
 */
@Import(PlannedWorkoutPromptSnapshotIT.GanchoDeLeitura.class)
@DisplayName("Bloco planned do prompt — snapshot da leitura (REPEATABLE_READ)")
class PlannedWorkoutPromptSnapshotIT extends AbstractIntegrationTest {

    /** Roda uma vez, na thread que lê, logo antes do primeiro SELECT das etapas (depois do treino planejado). */
    static final AtomicReference<Runnable> ANTES_DAS_ETAPAS = new AtomicReference<>();

    @TestConfiguration
    static class GanchoDeLeitura {
        @Bean
        HibernatePropertiesCustomizer inspetorDeSql() {
            return props -> props.put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                if (sql.toLowerCase().contains("from tb_etapa_treino")) {
                    Runnable gancho = ANTES_DAS_ETAPAS.getAndSet(null);
                    if (gancho != null) {
                        gancho.run();
                    }
                }
                return sql;
            });
        }
    }

    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private PlanoReviewService reviewService;
    @Autowired private TreinoPlanejadoService treinoService;
    @Autowired private PlannedWorkoutPromptReader reader;
    @Autowired private AtletaHojeResolver hojeResolver;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Snapshot Prompt");
        assessoria.setDominio("snapshot-prompt-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);
        tenantId = assessoria.getId();

        subAtleta = UUID.randomUUID();
        Usuario usuario = usuarioRepository.save(Usuario.builder()
                .id(subAtleta)
                .keycloakId(subAtleta.toString())
                .assessoria(assessoria)
                .email(subAtleta + "@menthoros.test")
                .nome("Usuario " + subAtleta)
                .role(UserRole.ATLETA)
                .ativo(true)
                .build());

        Atleta novo = new Atleta();
        novo.setNome("Atleta " + subAtleta);
        novo.setEmail(usuario.getEmail());
        novo.setObjetivo("Correr");
        novo.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        novo.setAtivo(AtletaStatus.ATIVO);
        novo.setAssessoria(assessoria);
        novo.setUsuario(usuario);
        atleta = atletaRepository.save(novo);
        hoje = hojeResolver.hojeDe(atleta);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("etapas editadas e confirmadas no meio da leitura não entram no bloco planned")
    void etapasConfirmadasNoMeioDaLeituraNaoEntram() {
        TreinoPlanejado treino = treinoComDistancia(hoje, "10.000");
        treino.setEtapas(new ArrayList<>(List.of(etapa(treino, "5.000"))));
        PlanoSemanal plano = salvarPlano(treino);
        UUID planoId = plano.getId();
        UUID treinoId = plano.getTreinosPlanejados().getFirst().getId();
        UUID realizadoId = salvarRealizado(plano.getTreinosPlanejados().getFirst());
        comoTreinador(() -> reviewService.reabrirRevisao(
                planoSemanalRepository.findById(planoId).orElseThrow(), MotivoReaberturaRevisao.PROVA_INSERIDA, tenantId));

        AtomicBoolean editou = new AtomicBoolean(false);
        ANTES_DAS_ETAPAS.set(() -> {
            try {
                Thread outra = new Thread(() -> comoTreinador(() -> treinoService.editarTreino(planoId, treinoId,
                        new TreinoPlanejadoPatchDto(null, null, null, null, null, null, null, null,
                                List.of(new EtapaInputDto("PRINCIPAL", null, 30, 99.0, null, null, null, null,
                                        null, null, null)), null))));
                outra.start();
                outra.join();
                editou.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Map<String, Object> planned = reader.ler(realizadoId, tenantId);

        assertThat(editou).isTrue();
        assertThat(planned).containsKey("steps");
        assertThat(planned.toString()).contains("5.000").doesNotContain("99");
    }

    private UUID salvarRealizado(TreinoPlanejado planejado) {
        TreinoRealizado realizado = new TreinoRealizado();
        realizado.setAtleta(atleta);
        realizado.setTenantId(tenantId);
        realizado.setTreinoPlanejado(planejado);
        realizado.setDataTreino(hoje);
        realizado.setTipoTreino(TipoTreino.CONTINUO);
        realizado.setDiaSemana(DiaSemana.SEGUNDA);
        realizado.setDuracaoMin(Duration.ofMinutes(50));
        realizado.setDistanciaKm(new BigDecimal("10.000"));
        realizado.setPercepcaoEsforco(6);
        return treinoRealizadoRepository.save(realizado).getId();
    }

    private EtapaTreino etapa(TreinoPlanejado treino, String km) {
        EtapaTreino etapa = new EtapaTreino();
        etapa.setTreinoPlanejado(treino);
        etapa.setOrdem(1);
        etapa.setTipoEtapa("PRINCIPAL");
        etapa.setDistanciaKm(new BigDecimal(km));
        return etapa;
    }

    private TreinoPlanejado treinoComDistancia(LocalDate data, String km) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(data);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("treino-aprovado");
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(km == null ? null : new BigDecimal(km));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        return treino;
    }

    private PlanoSemanal salvarPlano(TreinoPlanejado treino) {
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(atleta);
        meta.setAssessoria(atleta.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(hoje.minusDays(3));
        plano.setSemanaFim(hoje.plusDays(3));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(PlanoReviewStatus.APROVADO);
        treino.setPlanoSemanal(plano);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano);
    }

    private void comoTreinador(Runnable acao) {
        Jwt jwt = Jwt.withTokenValue("token-it").header("alg", "none").subject("coach-it")
                .claim("tenant_id", tenantId.toString()).build();
        try {
            TenantContext.setTenantId(tenantId);
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
            acao.run();
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }
    }
}
