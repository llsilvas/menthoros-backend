package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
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
import br.com.menthoros.backend.repository.UsuarioRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * fix-coach-pending-plans-500 (A1, A2): {@code GET /coach/planos/pendentes} devolve os planos
 * AGUARDANDO_REVISAO do tenant com treinos e etapas inicializados. Sem {@code @Transactional} no
 * teste, de propósito: uma sessão aberta aqui mascararia a LazyInitializationException do service.
 */
@AutoConfigureMockMvc
@DisplayName("GET /coach/planos/pendentes — A1, A2")
class CoachPlanosPendentesIT extends AbstractIntegrationTest {

    private static final String URL = "/api/v1/coach/planos/pendentes";

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;

    private final Map<UUID, PlanoMetaDados> metadadosPorAtleta = new HashMap<>();
    private UUID tenantA;
    private UUID subCoachA;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @BeforeEach
    void setUp() {
        Assessoria assessoria = novaAssessoria("a");
        tenantA = assessoria.getId();
        subCoachA = novoUsuario(assessoria, UserRole.TECNICO).getId();
    }

    @Test
    @DisplayName("devolve só o plano pendente do tenant, com treino e etapa inicializados")
    void devolvePendenteDoTenantComTreinosEEtapas() throws Exception {
        LocalDate hoje = LocalDate.now();
        Atleta atletaA = novoAtleta(assessoriaRepository.findById(tenantA).orElseThrow());
        PlanoSemanal pendenteA = salvarPlano(atletaA, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje.minusDays(3));
        salvarPlano(atletaA, PlanoReviewStatus.APROVADO, hoje.plusDays(14));

        Atleta atletaB = novoAtleta(novaAssessoria("b"));
        salvarPlano(atletaB, PlanoReviewStatus.AGUARDANDO_REVISAO, hoje.minusDays(3));

        TreinoPlanejado treino = pendenteA.getTreinosPlanejados().get(0);
        EtapaTreino etapa = treino.getEtapas().get(0);

        MvcResult resultado = mockMvc.perform(get(URL).with(jwtCoachA())).andReturn();

        assertThat(resultado.getResolvedException()).isNull();
        assertThat(resultado.getResponse().getStatus()).isEqualTo(200);
        jsonPath("$.length()").value(1).match(resultado);
        jsonPath("$[0].id").value(pendenteA.getId().toString()).match(resultado);
        jsonPath("$[0].treinosPlanejados[0].id").value(treino.getId().toString()).match(resultado);
        jsonPath("$[0].treinosPlanejados[0].etapas[0].descricaoEtapa")
                .value(etapa.getDescricaoEtapa()).match(resultado);
    }

    // ---- helpers ----

    private Assessoria novaAssessoria(String sufixo) {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Pendentes " + sufixo);
        assessoria.setDominio("planos-pendentes-" + sufixo + "-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        return assessoriaRepository.save(assessoria);
    }

    private Usuario novoUsuario(Assessoria assessoria, UserRole papel) {
        UUID sub = UUID.randomUUID();
        return usuarioRepository.save(Usuario.builder()
                .id(sub)
                .keycloakId(sub.toString())
                .assessoria(assessoria)
                .email(sub + "@menthoros.test")
                .nome("Usuario " + sub)
                .role(papel)
                .ativo(true)
                .build());
    }

    private Atleta novoAtleta(Assessoria assessoria) {
        Usuario usuario = novoUsuario(assessoria, UserRole.ATLETA);
        Atleta atleta = new Atleta();
        atleta.setNome("Atleta " + usuario.getId());
        atleta.setEmail(usuario.getEmail());
        atleta.setObjetivo("Correr");
        atleta.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        atleta.setUsuario(usuario);
        return atletaRepository.save(atleta);
    }

    private PlanoSemanal salvarPlano(Atleta atleta, PlanoReviewStatus reviewStatus, LocalDate inicio) {
        // PlanoMetaDados é 1:1 com o atleta (atleta_id único): um por atleta, reaproveitado
        PlanoMetaDados meta = metadadosPorAtleta.computeIfAbsent(atleta.getId(), id -> {
            PlanoMetaDados novo = new PlanoMetaDados();
            novo.setAtleta(atleta);
            novo.setAssessoria(atleta.getAssessoria());
            novo.setDiaPreferidoLongo(DiaSemana.SABADO);
            return planoMetadadosRepository.save(novo);
        });

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(inicio);
        plano.setSemanaFim(inicio.plusDays(6));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(reviewStatus);

        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setTenantId(atleta.getAssessoria().getId());
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(inicio);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("treino-" + reviewStatus);
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setEtapas(new ArrayList<>(List.of(EtapaTreino.builder()
                .treinoPlanejado(treino)
                .ordem(1)
                .tipoEtapa("PRINCIPAL")
                .descricaoEtapa("etapa-" + reviewStatus)
                .duracaoMin(40)
                .repeticoes(1)
                .build())));
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano);
    }

    private RequestPostProcessor jwtCoachA() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_TECNICO"))
                .jwt(j -> j.subject(subCoachA.toString()).claim("tenant_id", tenantA.toString()));
    }
}
