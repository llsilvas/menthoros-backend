package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoPulo;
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
import br.com.menthoros.backend.services.AtletaPuloRetroativoService;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
import br.com.menthoros.backend.services.EncerramentoSemanaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * fix-weekly-close-jump-reason: declaração de pulo retroativa em PostgreSQL real — visibilidade
 * (1.6), contrato (1.16) e disputa com o fechamento semanal (1.11, R7). Sem {@code @Transactional}
 * na classe: a disputa precisa de transações reais em conexões diferentes.
 */
@AutoConfigureMockMvc
@Import(PuloRetroativoIT.RelogioConfig.class)
@DisplayName("Declaração de pulo retroativa pelo atleta")
class PuloRetroativoIT extends AbstractIntegrationTest {

    private static final String PULAR = "/api/v1/atletas/me/treinos/{id}/pular";
    /** Domingo 2026-12-20, 12:00 em São Paulo. */
    private static final Instant DOMINGO_MEIO_DIA = Instant.parse("2026-12-20T15:00:00Z");
    private static final LocalDate DOMINGO = LocalDate.of(2026, 12, 20);

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @MockitoSpyBean private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private AtletaPuloRetroativoService puloService;
    @Autowired private AtletaTreinoHojeService treinoHojeService;
    @Autowired private EncerramentoSemanaService encerramentoService;
    @Autowired private br.com.menthoros.backend.services.CoachAttentionQueueService coachAttentionQueueService;
    @Autowired private RelogioDeTeste relogio;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private UUID subTecnico;

    @BeforeEach
    void setUp() {
        relogio.agora = DOMINGO_MEIO_DIA;

        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Pulo");
        assessoria.setDominio("pulo-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);
        tenantId = assessoria.getId();

        subAtleta = UUID.randomUUID();
        Usuario usuario = usuarioRepository.save(usuario(assessoria, subAtleta, UserRole.ATLETA));
        atleta = atletaRepository.save(novoAtleta(assessoria, usuario));

        subTecnico = UUID.randomUUID();
        usuarioRepository.save(usuario(assessoria, subTecnico, UserRole.TECNICO));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        relogio.agora = null;
        // Os stubs de save/saveAll de um teste não podem vazar para o próximo.
        org.mockito.Mockito.reset(treinoPlanejadoRepository);
    }

    /** O spy do repositório é um proxy JDK: o "método real" é o do proxy original, via resposta padrão do spy. */
    private Object real(org.mockito.invocation.InvocationOnMock inv) throws Throwable {
        return org.mockito.Mockito.mockingDetails(treinoPlanejadoRepository).getMockCreationSettings()
                .getDefaultAnswer().answer(inv);
    }

    @Nested
    @DisplayName("1.6: visibilidade")
    class Visibilidade {

        @ParameterizedTest
        @EnumSource(value = PlanoReviewStatus.class, names = {"AGUARDANDO_REVISAO", "REJEITADO"})
        @DisplayName("plano rejeitado ou em revisão inicial → 404, nada gravado")
        void planoNaoVisivel(PlanoReviewStatus reviewStatus) throws Exception {
            PlanoSemanal plano = salvarPlano(reviewStatus, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);

            mockMvc.perform(post(PULAR, treinoId).with(jwtAtleta())).andExpect(status().isNotFound());

            assertIntacto(treinoId);
        }

        @Test
        @DisplayName("Q13: plano reaberto aceita no treino não congelado e recusa no congelado")
        void reaberto() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO,
                    MotivoReaberturaRevisao.values()[0], DOMINGO,
                    treino(DOMINGO.minusDays(4), true), treino(DOMINGO.minusDays(3), false));
            UUID congelado = idDo(plano, 0);
            UUID livre = idDo(plano, 1);

            mockMvc.perform(post(PULAR, congelado).with(jwtAtleta())).andExpect(status().isNotFound());
            mockMvc.perform(post(PULAR, livre).with(jwtAtleta())).andExpect(status().isOk());

            assertIntacto(congelado);
            assertThat(treinoPlanejadoRepository.findById(livre).orElseThrow().getPuladoEm()).isNotNull();
        }

        @Test
        @DisplayName("treino de outro atleta do mesmo tenant → 404")
        void outroAtleta() throws Exception {
            Atleta outro = atletaRepository.save(novoAtleta(atleta.getAssessoria(), null));
            PlanoSemanal plano = salvarPlano(outro, PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);

            mockMvc.perform(post(PULAR, treinoId).with(jwtAtleta())).andExpect(status().isNotFound());

            assertIntacto(treinoId);
        }
    }

    @Nested
    @DisplayName("1.5/1.9: fechamento distingue e preserva o declarado")
    class Fechamento {

        @Test
        @DisplayName("declarado sai intacto (mesma versao); o pendente vira PERDIDO sem puladoEm; a fila separa os dois antes e depois")
        void fechamentoPreservaDeclarado() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO,
                    treino(DOMINGO.minusDays(3), false), treino(DOMINGO.minusDays(2), false));
            UUID declaradoId = idDo(plano, 0);
            UUID pendenteId = idDo(plano, 1);
            mockMvc.perform(post(PULAR, declaradoId).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"DOR\"}"))
                    .andExpect(status().isOk());
            TreinoPlanejado antes = treinoPlanejadoRepository.findById(declaradoId).orElseThrow();
            assertThat(evidenciasDeAderencia()).contains(
                    new CoachAttentionItemOutputDto.Evidencia("Treinos perdidos (14d)", "0"),
                    new CoachAttentionItemOutputDto.Evidencia("Pulos declarados (14d)", "1 (dor)"));

            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));

            TreinoPlanejado declarado = treinoPlanejadoRepository.findById(declaradoId).orElseThrow();
            assertThat(declarado.getVersao()).isEqualTo(antes.getVersao());
            assertThat(declarado.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(declarado.getPuladoEm()).isEqualTo(antes.getPuladoEm());
            assertThat(declarado.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
            TreinoPlanejado pendente = treinoPlanejadoRepository.findById(pendenteId).orElseThrow();
            assertThat(pendente.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(pendente.getPuladoEm()).isNull();
            assertThat(evidenciasDeAderencia()).contains(
                    new CoachAttentionItemOutputDto.Evidencia("Treinos perdidos (14d)", "1"),
                    new CoachAttentionItemOutputDto.Evidencia("Pulos declarados (14d)", "1 (dor)"));
        }

        /** A fila corta abaixo de ALTA: o pulo com DOR leva o item, com as evidências da aderência junto. */
        private List<CoachAttentionItemOutputDto.Evidencia> evidenciasDeAderencia() {
            return comTenant(() -> coachAttentionQueueService.getSinaisParaAtleta(atleta.getId(), 10)).stream()
                    .filter(i -> i.motivos().contains(MotivoAtencao.ADERENCIA))
                    .flatMap(i -> i.evidence().stream())
                    .toList();
        }
    }

    @Nested
    @DisplayName("1.15: realizado depois da declaração limpa o pulo")
    class LimpezaDoPulo {

        @Test
        @DisplayName("declaração retroativa → marcar-realizado: REALIZADO, puladoEm e motivoPulo nulos")
        void marcarRealizadoLimpaPulo() throws Exception {
            LocalDate dia = DOMINGO.minusDays(3);
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(dia, false));
            UUID treinoId = idDo(plano, 0);
            mockMvc.perform(post(PULAR, treinoId).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"CANSADO\"}"))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/v1/treinos/{id}/marcar-realizado", treinoId).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"atletaId":"%s","dataTreino":"%s","diaSemana":"SEGUNDA","tipoTreino":"CONTINUO",
                                     "duracaoMin":"00:40:00","distanciaKm":8.0,"fonteDados":"MANUAL"}
                                    """.formatted(atleta.getId(), dia)))
                    .andExpect(status().isCreated());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.REALIZADO);
            assertThat(tp.getPuladoEm()).isNull();
            assertThat(tp.getMotivoPulo()).isNull();
        }
    }

    @Nested
    @DisplayName("1.16: contrato")
    class Contrato {

        @Test
        @DisplayName("200 devolve o treino PERDIDO com carimbo e motivo; plano intacto")
        void declara() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);
            long versaoPlano = planoSemanalRepository.findById(plano.getId()).orElseThrow().getVersao();

            mockMvc.perform(post(PULAR, treinoId).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"DOR\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(treinoId.toString()))
                    .andExpect(jsonPath("$.motivoPulo").value("DOR"))
                    .andExpect(jsonPath("$.puladoEm").exists());

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            PlanoSemanal depois = planoSemanalRepository.findById(plano.getId()).orElseThrow();
            assertThat(depois.getStatus()).isEqualTo(PlanoStatus.PLANEJADO);
            assertThat(depois.getVersao()).isEqualTo(versaoPlano);
        }

        @Test
        @DisplayName("403 sem papel ATLETA/ADMIN")
        void semPapel() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));

            mockMvc.perform(post(PULAR, idDo(plano, 0)).with(jwtTecnico())).andExpect(status().isForbidden());

            assertIntacto(idDo(plano, 0));
        }

        @Test
        @DisplayName("422 depois do semanaFim, com plano ainda aberto")
        void foraDaJanela() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO.minusDays(1),
                    treino(DOMINGO.minusDays(3), false));

            mockMvc.perform(post(PULAR, idDo(plano, 0)).with(jwtAtleta())).andExpect(status().isUnprocessableEntity());

            assertIntacto(idDo(plano, 0));
        }

        @Test
        @DisplayName("treino PENDENTE de hoje pelo endpoint novo termina como pelo pularHoje")
        void hojeIgualAoPularHoje() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO,
                    treino(DOMINGO, false), treino(DOMINGO.minusDays(1), false));
            UUID deHoje = idDo(plano, 0);

            mockMvc.perform(post(PULAR, deHoje).with(jwtAtleta())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"SEM_TEMPO\"}"))
                    .andExpect(status().isOk());
            TreinoPlanejado peloNovo = treinoPlanejadoRepository.findById(deHoje).orElseThrow();

            // Reinicia o mesmo treino e pula pelo caminho de hoje.
            limparPulo(deHoje);
            comTenant(() -> treinoHojeService.pularHoje(atleta.getId(), MotivoPulo.SEM_TEMPO));
            TreinoPlanejado peloHoje = treinoPlanejadoRepository.findById(deHoje).orElseThrow();

            assertThat(peloNovo.getStatusTreino()).isEqualTo(peloHoje.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(peloNovo.getMotivoPulo()).isEqualTo(peloHoje.getMotivoPulo());
            assertThat(peloNovo.getPuladoEm()).isEqualTo(peloHoje.getPuladoEm());
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.PLANEJADO);
        }
    }

    @Nested
    @DisplayName("1.11: disputa com o fechamento semanal (R7)")
    class Disputa {

        @Test
        @DisplayName("(a) fechamento commita primeiro: a declaração relê, grava só carimbo e motivo, em 2 tentativas")
        void fechamentoPrimeiro() {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);
            boolean[] fechou = {false};
            doAnswer(inv -> {
                if (!fechou[0]) {
                    fechou[0] = true;
                    // A declaração já leu PENDENTE; o fechamento grava antes do commit dela.
                    CompletableFuture.runAsync(() -> comTenant(() -> encerramentoService.encerrarSemana(plano.getId()))).join();
                }
                return real(inv);
            }).when(treinoPlanejadoRepository).save(any(TreinoPlanejado.class));

            comTenant(() -> puloService.pular(atleta.getId(), treinoId, MotivoPulo.DOR));

            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getPuladoEm()).isNotNull();
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
            verify(treinoPlanejadoRepository, times(2)).save(any(TreinoPlanejado.class));
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.CONCLUIDO);
        }

        @Test
        @DisplayName("(b) declaração commita primeiro: o fechamento dá 409; o reprocesso no semanaFim não toca o declarado e fecha o plano")
        void declaracaoPrimeiro() {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);
            declararDuranteOFechamento(treinoId);

            assertThatThrownBy(() -> comTenant(() -> encerramentoService.encerrarSemana(plano.getId())))
                    .isInstanceOf(OptimisticLockingFailureException.class);

            TreinoPlanejado declarado = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(declarado.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(declarado.getPuladoEm()).isNotNull();
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.PLANEJADO);

            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));

            TreinoPlanejado depois = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(depois.getVersao()).isEqualTo(declarado.getVersao());
            assertThat(depois.getPuladoEm()).isEqualTo(declarado.getPuladoEm());
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.CONCLUIDO);
        }

        @Test
        @DisplayName("(b/C6) reprocesso antes do semanaFim sem outro PENDENTE: não toca o declarado e o status do plano fica")
        void reprocessoAntesDoFimSemOutroPendente() {
            relogio.agora = DOMINGO_MEIO_DIA.minus(Duration.ofDays(1));
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);
            comTenant(() -> puloService.pular(atleta.getId(), treinoId, MotivoPulo.DOR));
            long versao = treinoPlanejadoRepository.findById(treinoId).orElseThrow().getVersao();

            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));

            assertThat(treinoPlanejadoRepository.findById(treinoId).orElseThrow().getVersao()).isEqualTo(versao);
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.PLANEJADO);
        }

        @Test
        @DisplayName("(b2) com outro PENDENTE passado e hoje < semanaFim: o reprocesso finaliza o outro e mantém o declarado")
        void reprocessoComOutroPendente() {
            relogio.agora = DOMINGO_MEIO_DIA.minus(Duration.ofDays(1));
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO,
                    treino(DOMINGO.minusDays(3), false), treino(DOMINGO.minusDays(2), false));
            UUID declarado = idDo(plano, 0);
            UUID outro = idDo(plano, 1);
            comTenant(() -> puloService.pular(atleta.getId(), declarado, MotivoPulo.DOR));
            long versao = treinoPlanejadoRepository.findById(declarado).orElseThrow().getVersao();

            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));

            assertThat(treinoPlanejadoRepository.findById(declarado).orElseThrow().getVersao()).isEqualTo(versao);
            TreinoPlanejado finalizado = treinoPlanejadoRepository.findById(outro).orElseThrow();
            assertThat(finalizado.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(finalizado.getPuladoEm()).isNull();
        }

        @Test
        @DisplayName("(b3) relógios distintos: o encerramento segue o hoje de São Paulo, a janela segue o do atleta")
        void relogiosDistintos() {
            // 03:30Z de segunda: em São Paulo já é segunda (00:30); em Manaus ainda é domingo (23:30).
            relogio.agora = Instant.parse("2026-12-21T03:30:00Z");
            atleta.setTimezone("America/Manaus");
            atleta = atletaRepository.save(atleta);
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO,
                    treino(DOMINGO.minusDays(3), false), treino(DOMINGO, false));
            UUID declarado = idDo(plano, 0);
            UUID deDomingo = idDo(plano, 1);

            comTenant(() -> puloService.pular(atleta.getId(), declarado, MotivoPulo.DOR));
            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));

            assertThat(treinoPlanejadoRepository.findById(declarado).orElseThrow().getPuladoEm()).isNotNull();
            // Pelo hoje de São Paulo o domingo já passou: o encerramento finaliza o treino dele e fecha o plano.
            assertThat(treinoPlanejadoRepository.findById(deDomingo).orElseThrow().getStatusTreino())
                    .isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(planoSemanalRepository.findById(plano.getId()).orElseThrow().getStatus())
                    .isEqualTo(PlanoStatus.CONCLUIDO);
        }

        @Test
        @DisplayName("(c) conflito nas duas tentativas: 409 e o treino como o fechamento o deixou")
        void duasPerdas() throws Exception {
            PlanoSemanal plano = salvarPlano(PlanoReviewStatus.APROVADO, null, DOMINGO, treino(DOMINGO.minusDays(3), false));
            UUID treinoId = idDo(plano, 0);
            comTenant(() -> encerramentoService.encerrarSemana(plano.getId()));
            doThrow(new ObjectOptimisticLockingFailureException(TreinoPlanejado.class, treinoId))
                    .when(treinoPlanejadoRepository).save(any(TreinoPlanejado.class));

            mockMvc.perform(post(PULAR, treinoId).with(jwtAtleta())).andExpect(status().isConflict());

            verify(treinoPlanejadoRepository, times(2)).save(any(TreinoPlanejado.class));
            TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getPuladoEm()).isNull();
        }

        /** O fechamento já leu o treino PENDENTE; a declaração commita antes do saveAll dele. */
        private void declararDuranteOFechamento(UUID treinoId) {
            boolean[] declarou = {false};
            doAnswer(inv -> {
                if (!declarou[0]) {
                    declarou[0] = true;
                    CompletableFuture.runAsync(() -> comTenant(() -> puloService.pular(atleta.getId(), treinoId, MotivoPulo.DOR))).join();
                }
                return real(inv);
            }).when(treinoPlanejadoRepository).saveAll(any());
        }
    }

    /** Relógio fixo só enquanto o teste define {@code agora}; fora disso, o do sistema (subida do contexto). */
    static class RelogioDeTeste extends Clock {
        volatile Instant agora;
        private final ZoneId zona;

        RelogioDeTeste(ZoneId zona) {
            this.zona = zona;
        }

        @Override public ZoneId getZone() { return zona; }
        @Override public Clock withZone(ZoneId z) {
            RelogioDeTeste outro = new RelogioDeTeste(z);
            outro.agora = agora;
            return outro;
        }
        @Override public Instant instant() { return agora != null ? agora : Instant.now(); }
    }

    @TestConfiguration
    static class RelogioConfig {
        @Bean
        @Primary
        RelogioDeTeste relogioDeTeste() {
            return new RelogioDeTeste(ZoneId.systemDefault());
        }
    }

    // ---- helpers ----

    private TreinoPlanejado treino(LocalDate data, boolean revisaoPendente) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(data);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("treino-" + data);
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(new BigDecimal("8.000"));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setRevisaoPendente(revisaoPendente);
        return treino;
    }

    private PlanoSemanal salvarPlano(PlanoReviewStatus reviewStatus, MotivoReaberturaRevisao motivo,
                                     LocalDate semanaFim, TreinoPlanejado... treinos) {
        return salvarPlano(atleta, reviewStatus, motivo, semanaFim, treinos);
    }

    private PlanoSemanal salvarPlano(Atleta dono, PlanoReviewStatus reviewStatus, MotivoReaberturaRevisao motivo,
                                     LocalDate semanaFim, TreinoPlanejado... treinos) {
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(dono);
        meta.setAssessoria(dono.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(dono);
        plano.setAssessoria(dono.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(semanaFim.minusDays(6));
        plano.setSemanaFim(semanaFim);
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(reviewStatus);
        plano.setMotivoReabertura(motivo);
        for (TreinoPlanejado t : treinos) {
            t.setPlanoSemanal(plano);
            t.setAtleta(dono);
        }
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treinos)));
        return planoSemanalRepository.save(plano);
    }

    private static UUID idDo(PlanoSemanal plano, int i) {
        return plano.getTreinosPlanejados().get(i).getId();
    }

    private void limparPulo(UUID treinoId) {
        TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        tp.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        tp.limparPulo();
        treinoPlanejadoRepository.save(tp);
    }

    private void assertIntacto(UUID treinoId) {
        TreinoPlanejado tp = treinoPlanejadoRepository.findById(treinoId).orElseThrow();
        assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        assertThat(tp.getPuladoEm()).isNull();
        assertThat(tp.getMotivoPulo()).isNull();
    }

    private <T> T comTenant(java.util.function.Supplier<T> acao) {
        TenantContext.setTenantId(tenantId);
        try {
            return acao.get();
        } finally {
            TenantContext.clear();
        }
    }

    private void comTenant(Runnable acao) {
        comTenant(() -> {
            acao.run();
            return null;
        });
    }

    private static Usuario usuario(Assessoria assessoria, UUID sub, UserRole papel) {
        return Usuario.builder()
                .id(sub)
                .keycloakId(sub.toString())
                .assessoria(assessoria)
                .email(sub + "@menthoros.test")
                .nome("Usuario " + sub)
                .role(papel)
                .ativo(true)
                .build();
    }

    private static Atleta novoAtleta(Assessoria assessoria, Usuario usuario) {
        Atleta novo = new Atleta();
        novo.setNome("Atleta " + UUID.randomUUID());
        novo.setEmail(usuario != null ? usuario.getEmail() : UUID.randomUUID() + "@menthoros.test");
        novo.setObjetivo("Correr");
        novo.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        novo.setAtivo(AtletaStatus.ATIVO);
        novo.setAssessoria(assessoria);
        novo.setUsuario(usuario);
        return novo;
    }

    private RequestPostProcessor jwtAtleta() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_ATLETA"))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }

    private RequestPostProcessor jwtTecnico() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_TECNICO"))
                .jwt(j -> j.subject(subTecnico.toString()).claim("tenant_id", tenantId.toString()));
    }
}
