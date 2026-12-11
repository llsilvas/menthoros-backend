package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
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
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
 * fix-athlete-visibility-predicate (GAP-142, A1–A4): treino de plano não visível ao atleta não
 * aparece no treino do dia nem na home, e não pode ser pulado. Plano aprovado segue funcionando.
 * Fixtures sintéticas, num tenant criado no próprio teste.
 */
@AutoConfigureMockMvc
@DisplayName("Treino de plano não visível ao atleta — A1, A2, A3, A4")
class AtletaTreinoNaoAprovadoIT extends AbstractIntegrationTest {

    private static final String DESCRICAO = "treino-de-plano-em-revisao";
    private static final String CONTADOR_PULO = "atleta_treino_pulo_total";

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private AtletaHojeResolver hojeResolver;
    @Autowired private MeterRegistry meterRegistry;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Treino Nao Aprovado");
        assessoria.setDominio("treino-nao-aprovado-" + UUID.randomUUID());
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
    }

    @Nested
    @DisplayName("plano não visível ao atleta")
    class NaoVisivel {

        @ParameterizedTest
        @EnumSource(value = PlanoReviewStatus.class, names = {"AGUARDANDO_REVISAO", "REJEITADO"})
        @DisplayName("A1/N5: GET /me/treinos/hoje responde como dia sem treino")
        void treinoDeHojeSemTreino(PlanoReviewStatus reviewStatus) throws Exception {
            salvarPlanoComTreinoHoje(reviewStatus);

            mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje").with(jwtAtleta()))
                    .andExpect(status().isNoContent());
        }

        @ParameterizedTest
        @EnumSource(value = PlanoReviewStatus.class, names = {"AGUARDANDO_REVISAO", "REJEITADO"})
        @DisplayName("A2/N5: GET /me/home não devolve o treino como próximo")
        void homeSemProximoTreino(PlanoReviewStatus reviewStatus) throws Exception {
            salvarPlanoComTreinoHoje(reviewStatus);

            String corpo = mockMvc.perform(get("/api/v1/atletas/me/home").with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.proximoTreino").doesNotExist())
                    .andReturn().getResponse().getContentAsString();

            assertThat(corpo).doesNotContain(DESCRICAO);
        }

        @Test
        @DisplayName("A3: POST /me/treinos/hoje/pular é recusado e não altera a linha nem o contador")
        void pularRecusadoSemEfeito() throws Exception {
            UUID treinoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.AGUARDANDO_REVISAO);
            double contadorAntes = contadorPulo();

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular").with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"motivo\":\"CANSADO\"}"))
                    .andExpect(status().isUnprocessableEntity());

            TreinoPlanejado relido = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(relido.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
            assertThat(relido.getMotivoPulo()).isNull();
            assertThat(relido.getPuladoEm()).isNull();
            assertThat(contadorPulo()).isEqualTo(contadorAntes);
        }
    }

    @Nested
    @DisplayName("plano aprovado")
    class Aprovado {

        @Test
        @DisplayName("A4: treino do dia, home e pulo funcionam")
        void funciona() throws Exception {
            UUID treinoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.APROVADO);

            mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje").with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(treinoId.toString()));

            mockMvc.perform(get("/api/v1/atletas/me/home").with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.proximoTreino.descricao").value(DESCRICAO));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular").with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"motivo\":\"CANSADO\"}"))
                    .andExpect(status().isOk());

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PERDIDO);
        }
    }

    // ---- helpers ----

    private UUID salvarPlanoComTreinoHoje(PlanoReviewStatus reviewStatus) {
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
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(reviewStatus);

        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(hoje);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao(DESCRICAO);
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano).getTreinosPlanejados().get(0).getId();
    }

    private double contadorPulo() {
        Counter counter = meterRegistry.find(CONTADOR_PULO).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private RequestPostProcessor jwtAtleta() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_ATLETA"))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
