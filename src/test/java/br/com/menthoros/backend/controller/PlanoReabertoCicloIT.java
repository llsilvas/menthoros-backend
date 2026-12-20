package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * add-reopened-plan-workout-freeze, ciclo completo contra Postgres real: plano aprovado → reaberto por
 * prova → treinador edita o treino de hoje → o atleta não recebe a edição (N7) nem consegue pular o
 * treino em revisão (N7a) → aprovação → o atleta recebe o conteúdo novo e nada fica em revisão (N7b).
 */
@AutoConfigureMockMvc
@DisplayName("Plano reaberto — ciclo aprovar, reabrir, editar, aprovar")
class PlanoReabertoCicloIT extends AbstractIntegrationTest {

    private static final String DESCRICAO_ORIGINAL = "treino-aprovado-original";
    private static final String DESCRICAO_EDITADA = "treino-editado-na-reabertura";

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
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
        assessoria.setNome("Assessoria Ciclo Reaberto");
        assessoria.setDominio("ciclo-reaberto-" + UUID.randomUUID());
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
    @DisplayName("N7, N7a, N7b: a edição na reabertura só chega ao atleta depois da aprovação")
    void cicloCompleto() throws Exception {
        PlanoSemanal plano = salvarPlanoAprovadoComTreinoHoje();
        UUID planoId = plano.getId();
        UUID treinoId = plano.getTreinosPlanejados().getFirst().getId();

        comoTreinador(() -> reviewService.reabrirRevisao(
                planoSemanalRepository.findById(planoId).orElseThrow(), MotivoReaberturaRevisao.PROVA_INSERIDA, tenantId));
        comoTreinador(() -> treinoService.editarTreino(planoId, treinoId,
                new TreinoPlanejadoPatchDto(null, DESCRICAO_EDITADA, null, null, null, null, null, null, null, null)));

        // N7: nenhuma superfície do atleta devolve o treino em revisão
        assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().isRevisaoPendente()).isTrue();
        mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje").with(jwtAtleta()))
                .andExpect(status().isNoContent());
        String home = mockMvc.perform(get("/api/v1/atletas/me/home").with(jwtAtleta()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proximoTreino").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(home).doesNotContain(DESCRICAO_EDITADA);
        String planoDoAtleta = mockMvc.perform(get("/api/v1/planos/{id}", atleta.getId()).with(jwtAtleta()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emRevisao").value(true))
                .andExpect(jsonPath("$.diasEmRevisao[0]").value(hoje.toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(planoDoAtleta).doesNotContain(DESCRICAO_EDITADA).doesNotContain(DESCRICAO_ORIGINAL);

        // N7a: sem outro treino visível na data, o pulo é o erro de dia sem treino e não toca a linha
        mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular").with(jwtAtleta())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivo\":\"CANSADO\"}"))
                .andExpect(status().isUnprocessableEntity());
        TreinoPlanejado emRevisao = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(emRevisao.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        assertThat(emRevisao.getMotivoPulo()).isNull();
        assertThat(emRevisao.getPuladoEm()).isNull();
        Long versaoAntesDaAprovacao = emRevisao.getVersao();

        comoTreinador(() -> reviewService.aprovarPlano(planoId, tenantId));

        // N7b: conteúdo novo entregue, nada em revisão, e a limpeza passou pelo @Version (sem update em lote)
        mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje").with(jwtAtleta()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(treinoId.toString()))
                .andExpect(jsonPath("$.descricao").value(DESCRICAO_EDITADA));
        mockMvc.perform(get("/api/v1/planos/{id}", atleta.getId()).with(jwtAtleta()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emRevisao").value(false))
                .andExpect(jsonPath("$.diasEmRevisao").isEmpty());
        TreinoPlanejado publicado = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(publicado.isRevisaoPendente()).isFalse();
        assertThat(publicado.getVersao()).isGreaterThan(versaoAntesDaAprovacao);
    }

    // ---- helpers ----

    private PlanoSemanal salvarPlanoAprovadoComTreinoHoje() {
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
        plano.setVolumePlanejadoKm(new BigDecimal("8.000"));
        plano.setVolumeAlvoKm(new BigDecimal("8.000"));
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(PlanoReviewStatus.APROVADO);

        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(hoje);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao(DESCRICAO_ORIGINAL);
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano);
    }

    /** Chamada de service como o treinador: tenant e JWT no contexto, limpos ao fim. */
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
