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
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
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
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * fix-athlete-visibility-predicate (GAP-142, A3c): o registro manual do atleta não se vincula a treino
 * de plano não visível. O realizado é gravado sem vínculo e o planejado fica intacto; com plano
 * visível, o vínculo continua. Fixtures sintéticas, num tenant criado no próprio teste.
 */
@AutoConfigureMockMvc
@DisplayName("Registro manual com planejado de plano não visível — A3c")
class RegistroManualNaoVisivelIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private AtletaHojeResolver hojeResolver;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Registro Manual");
        assessoria.setDominio("registro-manual-" + UUID.randomUUID());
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

    @Test
    @DisplayName("N3d: planejado PENDENTE de plano não visível → realizado sem vínculo, planejado intacto")
    void pendenteNaoVisivel() throws Exception {
        UUID planejadoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.AGUARDANDO_REVISAO, null);

        UUID realizadoId = registrarManual();

        assertThat(planejadoDoRealizado(realizadoId)).isNull();
        TreinoPlanejado relido = treinoPlanejadoRepository.findById(planejadoId).orElseThrow();
        assertThat(relido.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        assertThat(relido.getMotivoPulo()).isNull();
        assertThat(relido.getPuladoEm()).isNull();
        // O realizado manual sem vínculo não entra na busca do job diário de sincronização.
        assertThat(treinoRealizadoRepository.findByAtletaIdAndDataTreinoAndStatusSincronizacao(
                atleta.getId(), hoje, StatusSincronizacao.PENDENTE))
                .extracting(TreinoRealizado::getId).doesNotContain(realizadoId);
    }

    @Test
    @DisplayName("N7j: planejado em revisão de plano reaberto → realizado sem vínculo, planejado intacto")
    void emRevisaoNaoVincula() throws Exception {
        UUID planejadoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.AGUARDANDO_REVISAO, null);
        TreinoPlanejado planejado = treinoPlanejadoRepository.findById(planejadoId).orElseThrow();
        PlanoSemanal plano = planoSemanalRepository.findById(planejado.getPlanoSemanal().getId()).orElseThrow();
        plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
        planoSemanalRepository.save(plano);
        planejado.setRevisaoPendente(true);
        treinoPlanejadoRepository.save(planejado);

        UUID realizadoId = registrarManual();

        assertThat(planejadoDoRealizado(realizadoId)).isNull();
        assertThat(treinoPlanejadoRepository.findById(planejadoId).orElseThrow().getStatusTreino())
                .isEqualTo(TreinoExecucaoStatus.PENDENTE);
    }

    @Test
    @DisplayName("N3d: planejado PERDIDO com pulo, de plano não visível → pulo preservado")
    void perdidoComPuloNaoVisivel() throws Exception {
        LocalDateTime puladoEm = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        UUID planejadoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.AGUARDANDO_REVISAO, puladoEm);

        UUID realizadoId = registrarManual();

        assertThat(planejadoDoRealizado(realizadoId)).isNull();
        TreinoPlanejado relido = treinoPlanejadoRepository.findById(planejadoId).orElseThrow();
        assertThat(relido.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
        assertThat(relido.getMotivoPulo()).isEqualTo(MotivoPulo.CANSADO);
        assertThat(relido.getPuladoEm()).isEqualTo(puladoEm);
    }

    @Test
    @DisplayName("N3e: planejado de plano aprovado → vincula e marca REALIZADO")
    void aprovadoVincula() throws Exception {
        UUID planejadoId = salvarPlanoComTreinoHoje(PlanoReviewStatus.APROVADO, null);

        UUID realizadoId = registrarManual();

        assertThat(planejadoDoRealizado(realizadoId)).isEqualTo(planejadoId);
        assertThat(treinoPlanejadoRepository.findById(planejadoId).orElseThrow().getStatusTreino())
                .isEqualTo(TreinoExecucaoStatus.REALIZADO);
    }

    // ---- helpers ----

    private UUID registrarManual() throws Exception {
        String corpo = """
                {"tipo":"CONTINUO","data":"%s","duracaoMinutos":40,"distanciaKm":8.0,"percepcaoEsforco":5}
                """.formatted(hoje);
        String resposta = mockMvc.perform(post("/api/v1/atletas/me/treinos").with(jwtAtleta())
                        .contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(resposta).get("id").asText());
    }

    private UUID planejadoDoRealizado(UUID realizadoId) {
        return transactionTemplate.execute(s -> {
            TreinoRealizado realizado = treinoRealizadoRepository.findById(realizadoId).orElseThrow();
            return realizado.getTreinoPlanejado() == null ? null : realizado.getTreinoPlanejado().getId();
        });
    }

    private UUID salvarPlanoComTreinoHoje(PlanoReviewStatus reviewStatus, LocalDateTime puladoEm) {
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
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        if (puladoEm != null) {
            treino.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            treino.setMotivoPulo(MotivoPulo.CANSADO);
            treino.setPuladoEm(puladoEm);
        } else {
            treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        }
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano).getTreinosPlanejados().get(0).getId();
    }

    private RequestPostProcessor jwtAtleta() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_ATLETA"))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
