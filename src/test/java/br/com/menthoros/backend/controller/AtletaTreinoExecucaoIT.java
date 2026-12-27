package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.services.CoachAttentionQueueService;
import br.com.menthoros.backend.services.ManualReconciliationService;
import br.com.menthoros.backend.services.TreinoService;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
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
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.events.TreinoRegistradoEvent;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.services.plano.ProvaResultadoSyncer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * fix-athlete-partial-execution: "Concluí" e parcial do treino de hoje em PostgreSQL real —
 * schema da fração (2.9), visibilidade (1.2), contrato (1.24), concorrência (1.25) e rollback (1.10).
 * Sem {@code @Transactional} na classe: a concorrência precisa de transações reais em conexões diferentes.
 */
@AutoConfigureMockMvc
@Import(AtletaTreinoExecucaoIT.EventosRegistrados.class)
@DisplayName("Execução do treino de hoje pelo atleta (concluir / parcial)")
class AtletaTreinoExecucaoIT extends AbstractIntegrationTest {

    private static final String CONCLUIR = "/api/v1/atletas/me/treinos/hoje/concluir";
    private static final String PARCIAL = "/api/v1/atletas/me/treinos/hoje/parcial";
    private static final String PULAR = "/api/v1/atletas/me/treinos/hoje/pular";
    private static final String PROPOSTA = "/api/v1/atletas/me/treinos/hoje/partial-proposal/";
    private static final String HOJE = "/api/v1/atletas/me/treinos/hoje";
    private static final String MARCAR_REALIZADO = "/api/v1/treinos/{id}/marcar-realizado";
    private static final String MARCAR_PERDIDO = "/api/v1/treinos/{id}/marcar-perdido";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private AtletaHojeResolver hojeResolver;
    @Autowired private AtletaTreinoHojeService treinoHojeService;
    @Autowired private PlatformTransactionManager txManager;
    @MockitoSpyBean private ProvaResultadoSyncer provaResultadoSyncer;
    @Autowired private EventosRegistrados eventos;
    @Autowired private TreinoService treinoService;
    @Autowired private ManualReconciliationService manualReconciliationService;
    @Autowired private br.com.menthoros.backend.services.helper.FitWorkoutReconciler fitWorkoutReconciler;
    @Autowired private CoachAttentionQueueService coachAttentionQueueService;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private UUID subTecnico;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Execucao");
        assessoria.setDominio("execucao-" + UUID.randomUUID());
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

        subTecnico = UUID.randomUUID();
        usuarioRepository.save(Usuario.builder()
                .id(subTecnico)
                .keycloakId(subTecnico.toString())
                .assessoria(assessoria)
                .email(subTecnico + "@menthoros.test")
                .nome("Tecnico " + subTecnico)
                .role(UserRole.TECNICO)
                .ativo(true)
                .build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("2.9: fracao_execucao é numeric(4,3) nula em tb_treino_planejado")
    void colunaDaFracao() {
        Map<String, Object> coluna = jdbc.queryForMap("""
                SELECT data_type, numeric_precision, numeric_scale, is_nullable, column_default
                FROM information_schema.columns
                WHERE table_name = 'tb_treino_planejado' AND column_name = 'fracao_execucao'
                """);

        assertThat(coluna.get("data_type")).isEqualTo("numeric");
        assertThat(coluna.get("numeric_precision")).isEqualTo(4);
        assertThat(coluna.get("numeric_scale")).isEqualTo(3);
        assertThat(coluna.get("is_nullable")).isEqualTo("YES");
        assertThat(coluna.get("column_default")).isNull();
    }

    @Nested
    @DisplayName("1.2: visibilidade")
    class Visibilidade {

        @ParameterizedTest
        @EnumSource(value = PlanoReviewStatus.class, names = {"AGUARDANDO_REVISAO", "REJEITADO"})
        @DisplayName("N1/C4: plano não visível → 422 em concluir e parcial, sem vínculo nem mudança")
        void planoNaoVisivel(PlanoReviewStatus reviewStatus) throws Exception {
            UUID treinoId = salvarTreinoHoje(reviewStatus, null, false);

            mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.message").value("Não há treino planejado para hoje"));
            mockMvc.perform(post(PARCIAL).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"duracaoFeitaMin\":20}"))
                    .andExpect(status().isUnprocessableEntity());

            assertIntacto(treinoId);
        }

        @Test
        @DisplayName("N1: treino com revisaoPendente em plano aprovado → 422, intacto")
        void revisaoPendente() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, true);

            mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isUnprocessableEntity());

            assertIntacto(treinoId);
        }

        @Test
        @DisplayName("A5b: plano reaberto sem revisão pendente aceita a conclusão com vínculo")
        void reabertoAceita() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.AGUARDANDO_REVISAO,
                    MotivoReaberturaRevisao.PROVA_INSERIDA, false);

            mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("REALIZADO"));

            assertThat(realizadosDeHoje()).singleElement()
                    .satisfies(r -> assertThat(r.getTreinoPlanejadoId()).isEqualTo(treinoId));
        }
    }

    @Nested
    @DisplayName("1.24: contrato HTTP")
    class Contrato {

        @Test
        @DisplayName("C1/A1: concluir → 200 REALIZADO, um realizado com o prescrito e vínculo")
        void concluir() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            String id = mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("REALIZADO"))
                    .andExpect(jsonPath("$.treinoRealizadoId").exists())
                    .andReturn().getResponse().getContentAsString();

            TreinoRealizado realizado = realizadosDeHoje().getFirst();
            assertThat(id).contains(realizado.getId().toString());
            assertThat(realizado.getTreinoPlanejadoId()).isEqualTo(treinoId);
            assertThat(realizado.getDuracaoMin()).isEqualTo(Duration.ofMinutes(40));
            assertThat(realizado.getDistanciaKm()).isEqualByComparingTo("8.000");
            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.REALIZADO);
        }

        @Test
        @DisplayName("1.8/A9: realizado da conclusão direta nasce sem RPE e aceita os cinco sinais pelo \"Como foi?\"")
        void conclusaoDiretaAceitaRelato() throws Exception {
            salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            mockMvc.perform(post(CONCLUIR).with(jwtAtleta())).andExpect(status().isOk());
            TreinoRealizado realizado = realizadosDeHoje().getFirst();
            // A9b: sem relato o RPE fica nulo; o readiness trata nulo como fator ausente (1.12)
            assertThat(realizado.getPercepcaoEsforco()).isNull();

            enviarCincoSinais(realizado.getId());

            assertCincoSinais(realizado.getId());
        }

        @Test
        @DisplayName("C2/1.16: parcial → 200 PARCIAL 0.5, nenhum realizado criado")
        void parcial() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            mockMvc.perform(post(PARCIAL).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"duracaoFeitaMin\":20}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("PARCIAL"))
                    .andExpect(jsonPath("$.fracaoExecucao").value(0.5))
                    .andExpect(jsonPath("$.treinoRealizadoId").doesNotExist());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
            assertThat(realizadosDeHoje()).isEmpty();
        }

        @Test
        @DisplayName("C3: concluir sobre PARCIAL → 422 e o estado não muda")
        void concluirSobreParcial() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            mockMvc.perform(post(PARCIAL).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"duracaoFeitaMin\":20}"))
                    .andExpect(status().isOk());

            mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.message").value("Execução parcial já declarada"));

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
            assertThat(realizadosDeHoje()).isEmpty();
        }

        @Test
        @DisplayName("C3: etapasConcluidas -1 → 400")
        void negativo() throws Exception {
            salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            mockMvc.perform(post(PARCIAL).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"etapasConcluidas\":-1}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("papel TECNICO → 403; sem token → 401")
        void seguranca() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            mockMvc.perform(post(CONCLUIR).with(jwtComPapel("TECNICO"))).andExpect(status().isForbidden());
            mockMvc.perform(post(PARCIAL).with(jwtComPapel("TECNICO"))).andExpect(status().isForbidden());
            mockMvc.perform(post(CONCLUIR)).andExpect(status().isUnauthorized());
            mockMvc.perform(post(PARCIAL)).andExpect(status().isUnauthorized());

            assertIntacto(treinoId);
        }
    }

    @Nested
    @DisplayName("D22: avulso do dia")
    class AvulsoDoDia {

        @Test
        @DisplayName("1.29/1.5: concluir vincula o avulso importado, sem criar realizado nem mudar os dados do relógio")
        void vinculaAvulso() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            TreinoRealizado avulso = salvarAvulso(atleta, hoje, ReconciliationStatus.AMBIGUO, "SYSTEM", null);

            for (int i = 0; i < 2; i++) {
                mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.statusTreino").value("REALIZADO"))
                        .andExpect(jsonPath("$.treinoRealizadoId").value(avulso.getId().toString()));
            }

            assertThat(realizadosDeHoje()).singleElement().satisfies(r -> {
                assertThat(r.getId()).isEqualTo(avulso.getId());
                assertThat(r.getTreinoPlanejadoId()).isEqualTo(treinoId);
                assertThat(r.getReconciliationStatus()).isEqualTo(ReconciliationStatus.VINCULADO_MANUAL);
                assertThat(r.getReconciledBy()).isEqualTo(subAtleta.toString());
                assertThat(r.getDuracaoMin()).isEqualTo(Duration.ofMinutes(52));
                assertThat(r.getDistanciaKm()).isEqualByComparingTo("10.200");
            });
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM tb_treino_reconciliacao
                    WHERE treino_realizado_id = ? AND reason_code = 'ATLETA_CONCLUIU'
                      AND action_type = 'VINCULAR_MANUALMENTE' AND actor_id = ?
                    """, Integer.class, avulso.getId(), subAtleta.toString())).isEqualTo(1);

            enviarCincoSinais(avulso.getId());
            assertCincoSinais(avulso.getId());
        }

        @Test
        @DisplayName("1.30/N14c: cancelado, de ontem, de outro atleta e triado pelo treinador não são elegíveis")
        void naoElegiveis() throws Exception {
            salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            TreinoRealizado cancelado = salvarAvulso(atleta, hoje, ReconciliationStatus.AMBIGUO, "SYSTEM",
                    StatusSincronizacao.CANCELADO);
            TreinoRealizado ontem = salvarAvulso(atleta, hoje.minusDays(1), ReconciliationStatus.AMBIGUO, "SYSTEM", null);
            TreinoRealizado triado = salvarAvulso(atleta, hoje, ReconciliationStatus.NAO_PLANEJADO,
                    UUID.randomUUID().toString(), null);
            TreinoRealizado deOutro = salvarAvulso(outroAtleta(), hoje, ReconciliationStatus.AMBIGUO, "SYSTEM", null);

            String corpo = mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            for (TreinoRealizado naoElegivel : List.of(cancelado, ontem, triado, deOutro)) {
                assertThat(corpo).doesNotContain(naoElegivel.getId().toString());
                TreinoRealizado relido = treinoRealizadoRepository.findById(naoElegivel.getId()).orElseThrow();
                assertThat(relido.getTreinoPlanejadoId()).isNull();
                assertThat(relido.getReconciliationStatus()).isEqualTo(naoElegivel.getReconciliationStatus());
            }
            assertThat(realizadosDeHoje()).hasSize(3)
                    .filteredOn(r -> r.getTreinoPlanejadoId() != null).singleElement()
                    .satisfies(r -> assertThat(r.getDuracaoMin()).isEqualTo(Duration.ofMinutes(40)));
        }

        @Test
        @DisplayName("1.31/N15: parcial com avulso no dia não vincula; o avulso fica como estava")
        void parcialNaoVincula() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            TreinoRealizado avulso = salvarAvulso(atleta, hoje, ReconciliationStatus.AMBIGUO, "SYSTEM", null);

            mockMvc.perform(post(PARCIAL).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"duracaoFeitaMin\":20}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.treinoRealizadoId").doesNotExist());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
            TreinoRealizado relido = treinoRealizadoRepository.findById(avulso.getId()).orElseThrow();
            assertThat(relido.getTreinoPlanejadoId()).isNull();
            assertThat(relido.getReconciliationStatus()).isEqualTo(ReconciliationStatus.AMBIGUO);
        }
    }

    @Nested
    @DisplayName("N8/N9/R9: pulo, re-match e fechamento diante do PARCIAL")
    class PuloRematchFechamento {

        @Test
        @DisplayName("1.11/N8: pular hoje um PARCIAL → 422 e o PARCIAL fica com a fração")
        void puloRecusaParcial() throws Exception {
            UUID treinoId = declararParcialHoje();

            mockMvc.perform(post(PULAR).with(jwtAtleta()))
                    .andExpect(status().isUnprocessableEntity());

            assertParcialIntacto(treinoId);
        }

        @Test
        @DisplayName("1.11/R9: fechamento que leu PENDENTE antes da conclusão não sobrescreve o REALIZADO")
        void fechamentoConcorrenteNaoPerdeConclusao() {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            TransactionTemplate tx = new TransactionTemplate(txManager);

            assertThatThrownBy(() -> comTenant(() -> tx.execute(s -> {
                TreinoPlanejado lidoPeloFechamento = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
                CompletableFuture.supplyAsync(() -> comTenant(() -> treinoHojeService.concluirHoje(atleta.getId())))
                        .join();
                treinoService.marcarTreinosPerdidos(lidoPeloFechamento.getPlanoSemanal(), List.of(lidoPeloFechamento));
                return null;
            }))).isInstanceOf(OptimisticLockingFailureException.class);

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.REALIZADO);
            assertThat(realizadosDeHoje()).singleElement()
                    .satisfies(r -> assertThat(r.getTreinoPlanejadoId()).isEqualTo(treinoId));
        }

        @Test
        @DisplayName("1.11/R9: fechamento no último dia da semana não toca o PARCIAL de hoje")
        void fechamentoNaoTocaParcial() {
            UUID treinoId = declararParcialHoje();
            TransactionTemplate tx = new TransactionTemplate(txManager);

            comTenant(() -> tx.execute(s -> {
                TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
                treinoService.marcarTreinosPerdidos(tp.getPlanoSemanal(), List.of(tp));
                return null;
            }));

            assertParcialIntacto(treinoId);
        }

        @Test
        @DisplayName("1.13/N9: registro manual na data e tipo de um PARCIAL é gravado avulso; o PARCIAL fica")
        void registroManualNaoCasaComParcial() throws Exception {
            UUID treinoId = declararParcialHoje();

            registrarManualHoje();

            assertParcialIntacto(treinoId);
            assertThat(realizadosDeHoje()).singleElement()
                    .satisfies(r -> assertThat(r.getTreinoPlanejadoId()).isNull());
        }

        @Test
        @DisplayName("1.13: com o mesmo planejado em PENDENTE, o registro manual continua vinculando")
        void registroManualCasaComPendente() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            registrarManualHoje();

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.REALIZADO);
            assertThat(realizadosDeHoje()).singleElement()
                    .satisfies(r -> assertThat(r.getTreinoPlanejadoId()).isEqualTo(treinoId));
        }

        private void registrarManualHoje() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/treinos").with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"tipo":"CONTINUO","data":"%s","duracaoMinutos":25,"distanciaKm":5.0,
                                     "percepcaoEsforco":6}
                                    """.formatted(hoje)))
                    .andExpect(status().isCreated());
        }
    }

    @Nested
    @DisplayName("D16: escritores manuais diante do PARCIAL")
    @ExtendWith(OutputCaptureExtension.class)
    class EscritoresManuais {

        @Test
        @DisplayName("1.22/N12: linkManually do treinador promove o PARCIAL; fração nula e a anterior na auditoria")
        void linkManuallyPromove() {
            UUID treinoId = declararParcialHoje();
            TreinoRealizado avulso = salvarAvulso(atleta, hoje, ReconciliationStatus.NAO_PLANEJADO, "SYSTEM", null);

            comTenant(() -> manualReconciliationService.linkManually(avulso.getId(), treinoId, tenantId,
                    subTecnico.toString()));

            assertPromovido(treinoId, avulso.getId());
        }

        @Test
        @DisplayName("1.22/N12: marcar-realizado do treinador promove o PARCIAL; fração nula e a anterior na auditoria")
        void marcarRealizadoTreinadorPromove() throws Exception {
            UUID treinoId = declararParcialHoje();

            mockMvc.perform(post(MARCAR_REALIZADO, treinoId).with(jwtTecnico())
                            .contentType(MediaType.APPLICATION_JSON).content(marcarRealizadoCorpo()))
                    .andExpect(status().isCreated());

            assertPromovido(treinoId, realizadosDeHoje().get(0).getId());
        }

        @Test
        @DisplayName("1.22/N12c: marcar-realizado do atleta sobre PARCIAL → 422, nenhum realizado, planejado intacto")
        void marcarRealizadoAtletaRecusa() throws Exception {
            UUID treinoId = declararParcialHoje();

            mockMvc.perform(post(MARCAR_REALIZADO, treinoId).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content(marcarRealizadoCorpo()))
                    .andExpect(status().isUnprocessableEntity());

            assertParcialIntacto(treinoId);
            assertThat(realizadosDeHoje()).isEmpty();
        }

        @Test
        @DisplayName("1.23/N12b: marcar-perdido do atleta sobre PARCIAL → 422 e o PARCIAL fica com a fração")
        void marcarPerdidoAtletaRecusa() throws Exception {
            UUID treinoId = declararParcialHoje();

            mockMvc.perform(patch(MARCAR_PERDIDO, treinoId).with(jwtAtleta()))
                    .andExpect(status().isUnprocessableEntity());

            assertParcialIntacto(treinoId);
        }

        @Test
        @DisplayName("1.23/N12b: marcar-perdido do treinador leva o PARCIAL a PERDIDO, loga a fração e a fila o conta")
        void marcarPerdidoTreinador(CapturedOutput saida) throws Exception {
            UUID treinoId = declararParcialHoje();
            salvarPerdido(treinoId, hoje.minusDays(2));
            salvarPerdido(treinoId, hoje.minusDays(3));
            assertThat(itemAderencia()).as("2 PERDIDO + 1 PARCIAL: MEDIA, fora da fila (D19)").isEmpty();

            mockMvc.perform(patch(MARCAR_PERDIDO, treinoId).with(jwtTecnico()))
                    .andExpect(status().isNoContent());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getFracaoExecucao()).isNull();
            assertThat(saida.getOut()).contains("PARCIAL -> PERDIDO", treinoId.toString(),
                    atleta.getId().toString(), "0.500", subTecnico.toString());
            assertThat(itemAderencia()).singleElement().satisfies(item -> assertThat(item.evidence())
                    .anySatisfy(e -> {
                        assertThat(e.label()).isEqualTo("Treinos perdidos (14d)");
                        assertThat(e.value()).isEqualTo("3");
                    }));
        }

        @ParameterizedTest
        @EnumSource(names = {"ATLETA", "TECNICO"})
        @DisplayName("1.23: PENDENTE continua virando PERDIDO para atleta e treinador")
        void pendenteViraPerdido(UserRole papel) throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);

            mockMvc.perform(patch(MARCAR_PERDIDO, treinoId)
                            .with(papel == UserRole.ATLETA ? jwtAtleta() : jwtTecnico()))
                    .andExpect(status().isNoContent());

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PERDIDO);
        }

        private void assertPromovido(UUID treinoId, UUID realizadoId) {
            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.REALIZADO);
            assertThat(tp.getFracaoExecucao()).isNull();
            assertThat(treinoRealizadoRepository.findById(realizadoId).orElseThrow().getTreinoPlanejadoId())
                    .isEqualTo(treinoId);
            assertThat(jdbc.queryForList("""
                    SELECT reason_text FROM tb_treino_reconciliacao
                    WHERE treino_realizado_id = ? AND action_type = 'VINCULAR_MANUALMENTE' AND actor_id = ?
                    """, String.class, realizadoId, subTecnico.toString()))
                    .singleElement().asString().contains("0.500");
        }

        private String marcarRealizadoCorpo() {
            return """
                    {"atletaId":"%s","dataTreino":"%s","diaSemana":"SEGUNDA","tipoTreino":"CONTINUO","duracaoMin":"00:40:00",
                     "distanciaKm":8.0,"fonteDados":"MANUAL"}
                    """.formatted(atleta.getId(), hoje);
        }

        private List<CoachAttentionItemOutputDto> itemAderencia() {
            return comTenant(() -> coachAttentionQueueService.getSinaisParaAtleta(atleta.getId(), 10)).stream()
                    .filter(i -> i.motivos().contains(MotivoAtencao.ADERENCIA))
                    .toList();
        }

        private void salvarPerdido(UUID treinoDoPlano, LocalDate data) {
            TreinoPlanejado base = new TransactionTemplate(txManager).execute(s -> {
                TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoDoPlano).orElseThrow();
                tp.getPlanoSemanal().getId();
                return tp;
            });
            TreinoPlanejado perdido = new TreinoPlanejado();
            perdido.setPlanoSemanal(base.getPlanoSemanal());
            perdido.setAtleta(atleta);
            perdido.setTenantId(tenantId);
            perdido.setDiaSemana(DiaSemana.SEGUNDA);
            perdido.setDataTreino(data);
            perdido.setTipoTreino(TipoTreino.CONTINUO);
            perdido.setDescricao("perdido");
            perdido.setDuracaoMin(Duration.ofMinutes(40));
            perdido.setDistanciaKm(new BigDecimal("8.000"));
            perdido.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            treinoPlanejadoRepository.save(perdido);
        }
    }

    @Test
    @DisplayName("1.25/1.4/N2: duas conclusões simultâneas → um realizado, um vínculo, mesmo id, uma versão, um evento")
    void concorrencia() throws Exception {
        UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
        long versaoAntes = treinoPlanejadoRepository.findById(treinoId).orElseThrow().getVersao();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch primeiraEscreveu = new CountDownLatch(1);
        CountDownLatch liberarCommit = new CountDownLatch(1);

        // A primeira conclui e segura o commit; a segunda lê PENDENTE antes da trava e precisa esperar.
        CompletableFuture<TreinoHojeDto> primeira = CompletableFuture.supplyAsync(() -> comTenant(() ->
                tx.execute(s -> {
                    TreinoHojeDto dto = treinoHojeService.concluirHoje(atleta.getId());
                    primeiraEscreveu.countDown();
                    await(liberarCommit);
                    return dto;
                })));
        assertThat(primeiraEscreveu.await(15, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<TreinoHojeDto> segunda = CompletableFuture.supplyAsync(() ->
                comTenant(() -> treinoHojeService.concluirHoje(atleta.getId())));
        Thread.sleep(500);
        assertThat(segunda).as("a segunda espera a trava da primeira").isNotDone();

        liberarCommit.countDown();
        TreinoHojeDto r1 = primeira.get(15, TimeUnit.SECONDS);
        TreinoHojeDto r2 = segunda.get(15, TimeUnit.SECONDS);
        TreinoHojeDto retry = comTenant(() -> treinoHojeService.concluirHoje(atleta.getId()));

        assertThat(r1.treinoRealizadoId()).isNotNull();
        assertThat(r2.treinoRealizadoId()).isEqualTo(r1.treinoRealizadoId());
        assertThat(retry.treinoRealizadoId()).isEqualTo(r1.treinoRealizadoId());
        assertThat(realizadosDeHoje()).singleElement()
                .satisfies(r -> assertThat(r.getTreinoPlanejadoId()).isEqualTo(treinoId));
        assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getVersao()).isEqualTo(versaoAntes + 1);
        assertThat(eventos.commitados(r1.treinoRealizadoId())).isEqualTo(1);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"concluir", "parcial"})
    @DisplayName("D18/D17: pulo concorrente espera a trava, vê o estado novo e responde 422 sem sobrescrever")
    void puloConcorrente(String primeiroEscritor) throws Exception {
        UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch primeiraEscreveu = new CountDownLatch(1);
        CountDownLatch liberarCommit = new CountDownLatch(1);

        CompletableFuture<TreinoHojeDto> primeira = CompletableFuture.supplyAsync(() -> comTenant(() ->
                tx.execute(s -> {
                    TreinoHojeDto dto = "concluir".equals(primeiroEscritor)
                            ? treinoHojeService.concluirHoje(atleta.getId())
                            : treinoHojeService.declararParcialHoje(atleta.getId(), new ExecucaoParcialInputDto(null, 20));
                    primeiraEscreveu.countDown();
                    await(liberarCommit);
                    return dto;
                })));
        assertThat(primeiraEscreveu.await(15, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<TreinoHojeDto> pulo = CompletableFuture.supplyAsync(() ->
                comTenant(() -> treinoHojeService.pularHoje(atleta.getId(), MotivoPulo.SEM_TEMPO)));
        Thread.sleep(500);
        assertThat(pulo).as("o pulo espera a trava do primeiro escritor").isNotDone();

        liberarCommit.countDown();
        primeira.get(15, TimeUnit.SECONDS);
        assertThatThrownBy(() -> pulo.get(15, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DomainRuleViolationException.class);

        TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(tp.getStatusTreino()).isEqualTo("concluir".equals(primeiroEscritor)
                ? TreinoExecucaoStatus.REALIZADO : TreinoExecucaoStatus.PARCIAL);
        assertThat(tp.getMotivoPulo()).isNull();
    }

    @Test
    @DisplayName("1.10/N5: falha no meio da conclusão não deixa realizado nem estado, nem dispara análise")
    void falhaNoMeio() throws Exception {
        UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
        doThrow(new RuntimeException("falha simulada no vínculo da prova"))
                .when(provaResultadoSyncer).aoVincular(any(), any());

        mockMvc.perform(post(CONCLUIR).with(jwtAtleta()))
                .andExpect(status().is5xxServerError());

        assertIntacto(treinoId);
        assertThat(eventos.commitadosDoAtleta(atleta.getId(), treinoRealizadoRepository)).isZero();
    }

    /**
     * Conta o {@link TreinoRegistradoEvent} na mesma fase do ouvinte real ({@code AFTER_COMMIT}, D18):
     * evento de transação desfeita nunca chega aqui, como nunca chega à análise de IA.
     */
    static class EventosRegistrados {
        private final List<UUID> ids = java.util.Collections.synchronizedList(new ArrayList<>());

        @TransactionalEventListener
        void aoCommit(TreinoRegistradoEvent event) {
            ids.add(event.treinoRealizadoId());
        }

        long commitados(UUID realizadoId) {
            return ids.stream().filter(realizadoId::equals).count();
        }

        long commitadosDoAtleta(UUID atletaId, TreinoRealizadoRepository repo) {
            return ids.stream().filter(id -> repo.findById(id)
                    .map(r -> atletaId.equals(r.getAtleta().getId())).orElse(true)).count();
        }
    }

    // ---- helpers ----

    @Nested
    @DisplayName("proposta de parcial pela importação")
    class PropostaDeParcial {

        @Test
        @DisplayName("A1/A2/A6: ver, exibir, confirmar → PARCIAL sem realizado novo; cópia posterior não vincula")
        void confirmar() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            UUID atividadeId = salvarImportada(FonteDados.GARMIN, 24);

            mockMvc.perform(get(HOJE).with(jwtAtleta()))
                    .andExpect(jsonPath("$.statusTreino").value("PENDENTE"))
                    .andExpect(jsonPath("$.partialProposal.activityId").value(atividadeId.toString()))
                    .andExpect(jsonPath("$.partialProposal.fraction").value(0.6));
            acao("shown", "{\"plannedWorkoutId\":\"%s\"}".formatted(treinoId)).andExpect(status().isOk());

            String corpo = "{\"plannedWorkoutId\":\"%s\",\"activityId\":\"%s\",\"fraction\":0.6}"
                    .formatted(treinoId, atividadeId);
            acao("confirm", corpo)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("PARCIAL"))
                    .andExpect(jsonPath("$.fracaoExecucao").value(0.6))
                    .andExpect(jsonPath("$.partialProposal").doesNotExist());
            acao("confirm", corpo).andExpect(status().isOk());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getPartialProposalShownAt()).isNotNull();
            assertThat(tp.getPartialConfirmedAt()).isNotNull();
            assertThat(realizadosDeHoje()).hasSize(1);

            UUID vizinhoId = salvarVizinho(treinoId, 40, "4.800");
            UUID copiaId = salvarImportada(FonteDados.STRAVA, 40);
            fitWorkoutReconciler.reconcile(copiaId, tenantId);
            fitWorkoutReconciler.reconcile(atividadeId, tenantId);

            assertThat(realizadosDeHoje()).allSatisfy(r -> assertThat(r.getTreinoPlanejadoId()).isNull());
            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(treinoPlanejadoRepository.findById(vizinhoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("isolamento: id de planejado que não é do atleta → 409 sem escrita; A4: fechamento não grava PARCIAL")
        void isolamentoEFechamento() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            UUID atividadeId = salvarImportada(FonteDados.GARMIN, 24);
            String alheio = "{\"plannedWorkoutId\":\"%s\"}".formatted(UUID.randomUUID());

            acao("dismiss", alheio).andExpect(status().isConflict());
            acao("shown", alheio).andExpect(status().isConflict());

            TransactionTemplate tx = new TransactionTemplate(txManager);
            comTenant(() -> tx.execute(s -> {
                TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
                treinoService.marcarTreinosPerdidos(tp.getPlanoSemanal(), List.of(tp));
                return null;
            }));

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isNotEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getPartialProposalShownAt()).isNull();
            assertThat(tp.getPartialProposalDismissedAt()).isNull();
            assertThat(treinoRealizadoRepository.findById(atividadeId)).isPresent();
        }

        @Test
        @DisplayName("D6: empate que segurava o vínculo continua sem vínculo depois de confirmar")
        void empateNaoViraVinculoDoVizinho() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            // Hoje 40 min/8 km dá 0,84 e o vizinho 30 min/6,4 km dá 0,90: empate, o motor não vincula.
            UUID vizinhoId = salvarVizinho(treinoId, 30, "6.400");
            UUID atividadeId = salvarImportada(FonteDados.GARMIN, 33);
            TreinoRealizado atividade = treinoRealizadoRepository.findById(atividadeId).orElseThrow();
            atividade.setDistanciaKm(new BigDecimal("7.000"));
            treinoRealizadoRepository.save(atividade);

            acao("confirm", "{\"plannedWorkoutId\":\"%s\",\"activityId\":\"%s\",\"fraction\":0.825}"
                    .formatted(treinoId, atividadeId)).andExpect(status().isOk());
            fitWorkoutReconciler.reconcile(atividadeId, tenantId);

            assertThat(treinoPlanejadoRepository.findById(vizinhoId).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PENDENTE);
            assertThat(realizadosDeHoje()).allSatisfy(r -> assertThat(r.getTreinoPlanejadoId()).isNull());
        }

        private UUID salvarVizinho(UUID treinoDeHojeId, int minutos, String km) {
            TransactionTemplate tx = new TransactionTemplate(txManager);
            return comTenant(() -> tx.execute(s -> {
                TreinoPlanejado base = treinoPlanejadoRepository.findById(treinoDeHojeId).orElseThrow();
                TreinoPlanejado vizinho = new TreinoPlanejado();
                vizinho.setPlanoSemanal(base.getPlanoSemanal());
                vizinho.setAtleta(base.getAtleta());
                vizinho.setTenantId(tenantId);
                vizinho.setDiaSemana(DiaSemana.TERCA);
                vizinho.setDataTreino(hoje.plusDays(1));
                vizinho.setTipoTreino(TipoTreino.CONTINUO);
                vizinho.setDescricao("vizinho");
                vizinho.setDuracaoMin(Duration.ofMinutes(minutos));
                vizinho.setDistanciaKm(new BigDecimal(km));
                vizinho.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
                return treinoPlanejadoRepository.save(vizinho).getId();
            }));
        }

        @Test
        @DisplayName("A3/A4: recusar mantém PENDENTE, a proposta não volta e a conciliação não grava PARCIAL")
        void recusar() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            UUID atividadeId = salvarImportada(FonteDados.GARMIN, 24);

            acao("dismiss", "{\"plannedWorkoutId\":\"%s\"}".formatted(treinoId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("PENDENTE"))
                    .andExpect(jsonPath("$.partialProposal").doesNotExist());
            mockMvc.perform(get(HOJE).with(jwtAtleta()))
                    .andExpect(jsonPath("$.partialProposal").doesNotExist());

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getPartialProposalShownAt())
                    .isNotNull();
            fitWorkoutReconciler.reconcile(atividadeId, tenantId);
            assertPendente(treinoId);
        }

        @Test
        @DisplayName("A7: fração diferente → 409; segunda atividade no dia → 422; nada vira PARCIAL")
        void propostaMudou() throws Exception {
            UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
            UUID atividadeId = salvarImportada(FonteDados.GARMIN, 24);
            String corpo = "{\"plannedWorkoutId\":\"%s\",\"activityId\":\"%s\",\"fraction\":%s}";

            acao("confirm", corpo.formatted(treinoId, atividadeId, "0.5")).andExpect(status().isConflict());
            acao("confirm", corpo.formatted(UUID.randomUUID(), atividadeId, "0.6"))
                    .andExpect(status().isConflict());
            salvarImportada(FonteDados.STRAVA, 24);
            acao("confirm", corpo.formatted(treinoId, atividadeId, "0.6"))
                    .andExpect(status().isUnprocessableEntity());

            assertPendente(treinoId);
        }

        @Test
        @DisplayName("papel TECNICO → 403; corpo vazio → 400")
        void seguranca() throws Exception {
            mockMvc.perform(post(PROPOSTA + "dismiss").with(jwtComPapel("TECNICO"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"plannedWorkoutId\":\"%s\"}".formatted(UUID.randomUUID())))
                    .andExpect(status().isForbidden());
            acao("confirm", "{}").andExpect(status().isBadRequest());
        }

        private void assertPendente(UUID treinoId) {
            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
            assertThat(tp.getPartialConfirmedAt()).isNull();
            assertThat(realizadosDeHoje()).allSatisfy(r -> assertThat(r.getTreinoPlanejadoId()).isNull());
        }

        private org.springframework.test.web.servlet.ResultActions acao(String nome, String corpo) throws Exception {
            return mockMvc.perform(post(PROPOSTA + nome).with(jwtAtleta())
                    .contentType(MediaType.APPLICATION_JSON).content(corpo));
        }

        private UUID salvarImportada(FonteDados fonte, int minutos) {
            TreinoRealizado tr = salvarAvulso(atleta, hoje, null, null, null);
            tr.setFonteDados(fonte);
            tr.setDuracaoMin(Duration.ofMinutes(minutos));
            tr.setDistanciaKm(new BigDecimal("4.800"));
            return treinoRealizadoRepository.save(tr).getId();
        }
    }

    private void enviarCincoSinais(UUID realizadoId) throws Exception {
        mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", realizadoId).with(jwtAtleta())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"percepcaoEsforco":6,"nivelDor":3,"nivelFadiga":4,
                                 "qualidadeSonoNoiteAnterior":7,"nivelRecuperacao":5}
                                """))
                .andExpect(status().isOk());
    }

    private void assertCincoSinais(UUID realizadoId) {
        TreinoRealizado r = treinoRealizadoRepository.findById(realizadoId).orElseThrow();
        assertThat(r.getPercepcaoEsforco()).isEqualTo(6);
        assertThat(r.getNivelDor()).isEqualTo(3);
        assertThat(r.getNivelFadiga()).isEqualTo(4);
        assertThat(r.getQualidadeSonoNoiteAnterior()).isEqualTo(7);
        assertThat(r.getNivelRecuperacao()).isEqualTo(5);
    }

    private void assertIntacto(UUID treinoId) {
        TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        assertThat(tp.getFracaoExecucao()).isNull();
        assertThat(realizadosDeHoje()).isEmpty();
    }

    private List<TreinoRealizado> realizadosDeHoje() {
        return treinoRealizadoRepository.findByAtletaIdAndDataTreino(atleta.getId(), hoje);
    }

    private <T> T comTenant(java.util.function.Supplier<T> acao) {
        TenantContext.setTenantId(tenantId);
        try {
            return acao.get();
        } finally {
            TenantContext.clear();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch não liberado");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private TreinoRealizado salvarAvulso(Atleta dono, LocalDate data, ReconciliationStatus status,
                                         String reconciledBy, StatusSincronizacao sincronizacao) {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setAtleta(dono);
        tr.setTenantId(tenantId);
        tr.setDataTreino(data);
        tr.setDiaSemana(DiaSemana.SEGUNDA);
        tr.setTipoTreino(TipoTreino.CONTINUO);
        tr.setDuracaoMin(Duration.ofMinutes(52));
        tr.setDistanciaKm(new BigDecimal("10.200"));
        tr.setFonteDados(FonteDados.GARMIN);
        tr.setExternalId("garmin-" + UUID.randomUUID());
        tr.setStatus(TreinoExecucaoStatus.REALIZADO);
        tr.setReconciliationStatus(status);
        tr.setReconciledBy(reconciledBy);
        tr.setStatusSincronizacao(sincronizacao);
        return treinoRealizadoRepository.save(tr);
    }

    private Atleta outroAtleta() {
        Atleta outro = new Atleta();
        outro.setNome("Outro " + UUID.randomUUID());
        outro.setEmail(UUID.randomUUID() + "@menthoros.test");
        outro.setObjetivo("Correr");
        outro.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        outro.setAtivo(AtletaStatus.ATIVO);
        outro.setAssessoria(atleta.getAssessoria());
        return atletaRepository.save(outro);
    }

    private UUID salvarTreinoHoje(PlanoReviewStatus reviewStatus, MotivoReaberturaRevisao motivoReabertura,
                                  boolean revisaoPendente) {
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
        plano.setMotivoReabertura(motivoReabertura);

        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(hoje);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("treino-de-hoje");
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setRevisaoPendente(revisaoPendente);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano).getTreinosPlanejados().get(0).getId();
    }

    private UUID declararParcialHoje() {
        UUID treinoId = salvarTreinoHoje(PlanoReviewStatus.APROVADO, null, false);
        comTenant(() -> treinoHojeService.declararParcialHoje(atleta.getId(), new ExecucaoParcialInputDto(null, 20)));
        assertParcialIntacto(treinoId);
        return treinoId;
    }

    private void assertParcialIntacto(UUID treinoId) {
        TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
        assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
    }

    private RequestPostProcessor jwtTecnico() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_TECNICO"))
                .jwt(j -> j.subject(subTecnico.toString()).claim("tenant_id", tenantId.toString()));
    }

    private RequestPostProcessor jwtAtleta() {
        return jwtComPapel("ATLETA");
    }

    private RequestPostProcessor jwtComPapel(String papel) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_" + papel))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
