package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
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
 * add-reopened-plan-derived-views, D2: a leitura do atleta é um snapshot só. Uma edição oculta confirmada por
 * outra transação depois que a leitura começou não pode aparecer, nem combinada com o total anterior.
 */
@AutoConfigureMockMvc
@Import(PlanoVolumeAtletaSnapshotIT.GanchoDeLeitura.class)
@DisplayName("Volume do atleta em revisão — snapshot da leitura (REPEATABLE_READ)")
class PlanoVolumeAtletaSnapshotIT extends AbstractIntegrationTest {

    /** Roda uma vez, na thread que lê, logo antes do primeiro SELECT dos treinos (depois da consulta do plano). */
    static final AtomicReference<Runnable> ANTES_DOS_TREINOS = new AtomicReference<>();

    @TestConfiguration
    static class GanchoDeLeitura {
        @Bean
        HibernatePropertiesCustomizer inspetorDeSql() {
            return props -> props.put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                if (sql.toLowerCase().contains("from tb_treino_planejado")) {
                    Runnable gancho = ANTES_DOS_TREINOS.getAndSet(null);
                    if (gancho != null) {
                        gancho.run();
                    }
                }
                return sql;
            });
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private PlanoReviewService reviewService;
    @Autowired private TreinoPlanejadoService treinoService;
    @Autowired private AtletaHojeResolver hojeResolver;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Snapshot Volume");
        assessoria.setDominio("snapshot-volume-" + UUID.randomUUID());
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
    @DisplayName("edição oculta confirmada no meio da leitura não aparece no volume do atleta")
    void edicaoConfirmadaNoMeioDaLeituraNaoAparece() throws Exception {
        PlanoSemanal plano = salvarPlano(treinoComDistancia(hoje, "10.000"));
        UUID planoId = plano.getId();
        UUID treinoId = plano.getTreinosPlanejados().getFirst().getId();
        comoTreinador(() -> reviewService.reabrirRevisao(
                planoSemanalRepository.findById(planoId).orElseThrow(), MotivoReaberturaRevisao.PROVA_INSERIDA, tenantId));

        AtomicBoolean editou = new AtomicBoolean(false);
        ANTES_DOS_TREINOS.set(() -> {
            try {
                Thread outra = new Thread(() -> comoTreinador(() -> treinoService.editarTreino(
                        planoId, treinoId, patchDistancia("20.000"))));
                outra.start();
                outra.join();
                editou.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        mockMvc.perform(get("/api/v1/planos/{id}", atleta.getId()).with(jwtAtleta()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.volumePlanejadoKm").value(10.0))
                .andExpect(jsonPath("$.volumeAlvoKm").value(10.0));
        assertThat(editou).isTrue();
        assertThat(planoSemanalRepository.findById(planoId).orElseThrow().getVolumePlanejadoKm())
                .isEqualByComparingTo("20");
    }

    private TreinoPlanejadoPatchDto patchDistancia(String km) {
        return new TreinoPlanejadoPatchDto(null, null, new BigDecimal(km), null, null, null, null, null, null, null);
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

    private RequestPostProcessor jwtAtleta() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_ATLETA"))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
