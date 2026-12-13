package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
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
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * fix-athlete-visibility-predicate (GAP-142, A3b): {@code marcar-realizado} e {@code marcar-perdido}
 * chegam ao treino pelo ID. Quem não é treinador (TECNICO/ADMIN) recebe 404 — o mesmo de ID
 * inexistente — quando o plano do treino não é visível ao atleta, sem efeito colateral.
 * Fixtures sintéticas, em tenants criados no próprio teste.
 */
@AutoConfigureMockMvc
@DisplayName("Escrita por ID em treino de plano não visível — A3b")
class TreinoPorIdNaoVisivelIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;

    private Assessoria assessoria;
    private UUID tenantId;
    private Atleta dono;
    private UUID subDono;
    private UUID subOutro;
    private UUID subTecnico;
    private UUID subVisualizador;

    @BeforeEach
    void setUp() {
        assessoria = novaAssessoria();
        tenantId = assessoria.getId();
        subDono = UUID.randomUUID();
        subOutro = UUID.randomUUID();
        subTecnico = UUID.randomUUID();
        subVisualizador = UUID.randomUUID();
        dono = criarAtleta(assessoria, criarUsuario(subDono, assessoria, UserRole.ATLETA));
        criarAtleta(assessoria, criarUsuario(subOutro, assessoria, UserRole.ATLETA));
        criarUsuario(subTecnico, assessoria, UserRole.TECNICO);
        criarUsuario(subVisualizador, assessoria, UserRole.VISUALIZADOR);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("POST marcar-realizado")
    class MarcarRealizado {

        @Test
        @DisplayName("N3b: atleta dono + plano não visível → 404, nada criado, treino inalterado")
        void atletaDonoNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            long antes = contarRealizados(dono.getId());

            marcarRealizado(treino, corpo(dono.getId(), treino, null), jwtDe(subDono, "ATLETA"))
                    .andExpect(status().isNotFound());

            assertThat(contarRealizados(dono.getId())).isEqualTo(antes);
            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("N3c: treinador + plano não visível → 201")
        void treinadorNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            marcarRealizado(treino, corpo(dono.getId(), treino, null), jwtDe(subTecnico, "TECNICO"))
                    .andExpect(status().isCreated());

            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.REALIZADO);
        }

        @Test
        @DisplayName("atleta dono + plano aprovado → 201")
        void atletaDonoAprovado() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.APROVADO);

            marcarRealizado(treino, corpo(dono.getId(), treino, null), jwtDe(subDono, "ATLETA"))
                    .andExpect(status().isCreated());
        }

        @Test
        @DisplayName("N3f: VISUALIZADOR + plano não visível → 404, nada criado")
        void visualizadorNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            long antes = contarRealizados(dono.getId());

            marcarRealizado(treino, corpo(dono.getId(), treino, null), jwtDe(subVisualizador, "VISUALIZADOR"))
                    .andExpect(status().isNotFound());

            assertThat(contarRealizados(dono.getId())).isEqualTo(antes);
        }

        @Test
        @DisplayName("N3g: externalId já registrado + plano não visível → 404, não devolve o existente")
        void externalIdExistenteNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            String externalId = "ext-" + UUID.randomUUID();
            salvarRealizado(dono, externalId);

            marcarRealizado(treino, corpo(dono.getId(), treino, externalId), jwtDe(subDono, "ATLETA"))
                    .andExpect(status().isNotFound());

            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("N3h: treino oculto de outro atleta responde igual a ID inexistente")
        void treinoOcultoDeOutroIgualInexistente() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            UUID outroId = atletaRepository.findByUsuario_IdAndAssessoria_Id(subOutro, tenantId).orElseThrow().getId();

            MockHttpServletResponse oculto = marcarRealizado(treino.getId(),
                    corpo(outroId, treino, null), jwtDe(subOutro, "ATLETA")).andReturn().getResponse();
            MockHttpServletResponse inexistente = marcarRealizado(UUID.randomUUID(),
                    corpo(outroId, treino, null), jwtDe(subOutro, "ATLETA")).andReturn().getResponse();

            assertMesmaResposta(oculto, inexistente);
        }

        @Test
        @DisplayName("N3i: externalId de atleta de outro tenant → 404, não devolve o realizado alheio")
        void externalIdDeOutroTenant() throws Exception {
            Assessoria outraAssessoria = novaAssessoria();
            Atleta alheio = criarAtleta(outraAssessoria,
                    criarUsuario(UUID.randomUUID(), outraAssessoria, UserRole.ATLETA));
            String externalId = "ext-" + UUID.randomUUID();
            salvarRealizado(alheio, externalId);
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.APROVADO);

            String resposta = marcarRealizado(treino, corpo(alheio.getId(), treino, externalId),
                    jwtDe(subTecnico, "TECNICO"))
                    .andExpect(status().isNotFound())
                    .andReturn().getResponse().getContentAsString();

            assertThat(resposta).doesNotContain(externalId);
        }
    }

    @Nested
    @DisplayName("PATCH marcar-perdido")
    class MarcarPerdido {

        @Test
        @DisplayName("N3b: atleta dono + plano não visível → 404, treino inalterado")
        void atletaDonoNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            marcarPerdido(treino.getId(), jwtDe(subDono, "ATLETA")).andExpect(status().isNotFound());

            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("N3c: treinador + plano não visível → 204")
        void treinadorNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            marcarPerdido(treino.getId(), jwtDe(subTecnico, "TECNICO")).andExpect(status().isNoContent());

            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PERDIDO);
        }

        @Test
        @DisplayName("atleta dono + plano aprovado → 204")
        void atletaDonoAprovado() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.APROVADO);

            marcarPerdido(treino.getId(), jwtDe(subDono, "ATLETA")).andExpect(status().isNoContent());
        }

        @Test
        @DisplayName("N3f: VISUALIZADOR + plano não visível → 404, treino inalterado")
        void visualizadorNaoVisivel() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            marcarPerdido(treino.getId(), jwtDe(subVisualizador, "VISUALIZADOR")).andExpect(status().isNotFound());

            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("N3h: treino oculto de outro atleta responde igual a ID inexistente")
        void treinoOcultoDeOutroIgualInexistente() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            MockHttpServletResponse oculto = marcarPerdido(treino.getId(), jwtDe(subOutro, "ATLETA"))
                    .andReturn().getResponse();
            MockHttpServletResponse inexistente = marcarPerdido(UUID.randomUUID(), jwtDe(subOutro, "ATLETA"))
                    .andReturn().getResponse();

            assertMesmaResposta(oculto, inexistente);
            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("N7j: treino em revisão de plano reaberto responde ao dono igual a ID inexistente")
        void treinoEmRevisaoIgualInexistente() throws Exception {
            TreinoPlanejado treino = treinoEmPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            PlanoSemanal plano = planoSemanalRepository.findById(treino.getPlanoSemanal().getId()).orElseThrow();
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
            planoSemanalRepository.save(plano);
            TreinoPlanejado marcado = treinoPlanejadoRepository.findById(treino.getId()).orElseThrow();
            marcado.setRevisaoPendente(true);
            treinoPlanejadoRepository.save(marcado);

            MockHttpServletResponse emRevisao = marcarPerdido(treino.getId(), jwtDe(subDono, "ATLETA"))
                    .andReturn().getResponse();
            MockHttpServletResponse inexistente = marcarPerdido(UUID.randomUUID(), jwtDe(subDono, "ATLETA"))
                    .andReturn().getResponse();

            assertMesmaResposta(emRevisao, inexistente);
            assertThat(statusDe(treino)).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }
    }

    // ---- helpers ----

    private org.springframework.test.web.servlet.ResultActions marcarRealizado(
            TreinoPlanejado treino, String corpo, RequestPostProcessor auth) throws Exception {
        return marcarRealizado(treino.getId(), corpo, auth);
    }

    private org.springframework.test.web.servlet.ResultActions marcarRealizado(
            UUID treinoId, String corpo, RequestPostProcessor auth) throws Exception {
        return mockMvc.perform(post("/api/v1/treinos/{id}/marcar-realizado", treinoId)
                .with(auth).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    private org.springframework.test.web.servlet.ResultActions marcarPerdido(
            UUID treinoId, RequestPostProcessor auth) throws Exception {
        return mockMvc.perform(patch("/api/v1/treinos/{id}/marcar-perdido", treinoId).with(auth));
    }

    private void assertMesmaResposta(MockHttpServletResponse a, MockHttpServletResponse b) throws Exception {
        assertThat(a.getStatus()).isEqualTo(404).isEqualTo(b.getStatus());
        assertThat(objectMapper.readTree(a.getContentAsString()))
                .isEqualTo(objectMapper.readTree(b.getContentAsString()));
    }

    private String corpo(UUID atletaId, TreinoPlanejado treino, String externalId) {
        String ext = externalId == null ? "" : ",\"externalId\":\"" + externalId + "\"";
        return """
                {"atletaId":"%s","dataTreino":"%s","diaSemana":"%s","tipoTreino":"CONTINUO","fonteDados":"MANUAL","duracaoMin":"35","distanciaKm":6.0%s}
                """.formatted(atletaId, treino.getDataTreino(), treino.getDiaSemana().name(), ext);
    }

    private TreinoExecucaoStatus statusDe(TreinoPlanejado treino) {
        return treinoPlanejadoRepository.findById(treino.getId()).orElseThrow().getStatusTreino();
    }

    private long contarRealizados(UUID atletaId) {
        return StreamSupport.stream(treinoRealizadoRepository.findAll(Sort.unsorted()).spliterator(), false)
                .filter(t -> t.getAtleta() != null && atletaId.equals(t.getAtleta().getId()))
                .count();
    }

    private void salvarRealizado(Atleta atleta, String externalId) {
        LocalDate data = LocalDate.now().minusDays(1);
        TreinoRealizado realizado = new TreinoRealizado();
        realizado.setAtleta(atleta);
        realizado.setTenantId(atleta.getAssessoria().getId());
        realizado.setDiaSemana(DiaSemana.SEGUNDA);
        realizado.setDataTreino(data);
        realizado.setTipoTreino(TipoTreino.CONTINUO);
        realizado.setDuracaoMin(Duration.ofMinutes(40));
        realizado.setDistanciaKm(new BigDecimal("8.000"));
        realizado.setStatus(TreinoExecucaoStatus.REALIZADO);
        realizado.setFonteDados(FonteDados.MANUAL);
        realizado.setExternalId(externalId);
        treinoRealizadoRepository.save(realizado);
    }

    private TreinoPlanejado treinoEmPlano(PlanoReviewStatus reviewStatus) {
        LocalDate data = LocalDate.now().minusDays(1);
        LocalDate segunda = data.with(DayOfWeek.MONDAY);

        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(dono);
        meta.setAssessoria(assessoria);
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(dono);
        plano.setAssessoria(assessoria);
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(segunda);
        plano.setSemanaFim(segunda.plusDays(6));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(reviewStatus);

        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setPlanoSemanal(plano);
        planejado.setAtleta(dono);
        planejado.setTenantId(tenantId);
        planejado.setDiaSemana(DiaSemana.valueOf(diaSemana(data)));
        planejado.setDataTreino(data);
        planejado.setTipoTreino(TipoTreino.CONTINUO);
        planejado.setDuracaoMin(Duration.ofMinutes(30));
        planejado.setDistanciaKm(new BigDecimal("5.000"));
        planejado.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(planejado)));
        return planoSemanalRepository.save(plano).getTreinosPlanejados().get(0);
    }

    private static String diaSemana(LocalDate data) {
        return switch (data.getDayOfWeek()) {
            case MONDAY -> "SEGUNDA";
            case TUESDAY -> "TERCA";
            case WEDNESDAY -> "QUARTA";
            case THURSDAY -> "QUINTA";
            case FRIDAY -> "SEXTA";
            case SATURDAY -> "SABADO";
            case SUNDAY -> "DOMINGO";
        };
    }

    private Assessoria novaAssessoria() {
        Assessoria nova = new Assessoria();
        nova.setNome("Assessoria Treino Por Id");
        nova.setDominio("treino-por-id-" + UUID.randomUUID());
        nova.setPlano(PlanoAssessoria.BASIC);
        return assessoriaRepository.save(nova);
    }

    private Usuario criarUsuario(UUID subject, Assessoria dona, UserRole role) {
        return usuarioRepository.save(Usuario.builder()
                .id(subject)
                .keycloakId(subject.toString())
                .assessoria(dona)
                .email(subject + "@menthoros.test")
                .nome("Usuario " + subject)
                .role(role)
                .ativo(true)
                .build());
    }

    private Atleta criarAtleta(Assessoria dona, Usuario usuario) {
        Atleta atleta = new Atleta();
        atleta.setNome("Atleta " + usuario.getId());
        atleta.setEmail(usuario.getEmail());
        atleta.setObjetivo("Correr");
        atleta.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(dona);
        atleta.setUsuario(usuario);
        return atletaRepository.save(atleta);
    }

    private RequestPostProcessor jwtDe(UUID subject, String papel) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_" + papel))
                .jwt(j -> j.subject(subject.toString()).claim("tenant_id", tenantId.toString()));
    }
}
