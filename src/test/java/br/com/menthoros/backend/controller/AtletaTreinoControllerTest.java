package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.enums.AlvoPrimario;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.security.JwtTenantFilter;
import br.com.menthoros.backend.security.StructuredLoggingFilter;
import br.com.menthoros.backend.services.AtletaProgressService;
import br.com.menthoros.backend.services.AtletaTreinoFeedbackService;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
import br.com.menthoros.backend.services.AtletaWorkoutAnalysisService;
import br.com.menthoros.backend.services.TreinoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AtletaTreinoController.class, excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE,
        classes = {JwtTenantFilter.class, StructuredLoggingFilter.class}))
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("AtletaTreinoController")
class AtletaTreinoControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private TreinoService treinoService;
    @MockitoBean private AtletaProgressService atletaProgressService;
    @MockitoBean private AtletaTreinoHojeService treinoHojeService;
    @MockitoBean private br.com.menthoros.backend.services.AtletaPuloRetroativoService puloRetroativoService;
    @MockitoBean private AtletaTreinoFeedbackService treinoFeedbackService;
    @MockitoBean private AtletaWorkoutAnalysisService atletaWorkoutAnalysisService;
    @MockitoBean private br.com.menthoros.backend.services.MelhorEsforcoService melhorEsforcoService;
    @MockitoBean private br.com.menthoros.backend.services.AtletaGpsTraceService atletaGpsTraceService;

    private final UUID atletaId = UUID.randomUUID();
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        when(atletaProgressService.resolverAtletaIdAtual()).thenReturn(atletaId);
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/treinos")
    class PostRegistrarTreinoManual {

        @Test
        @DisplayName("201 com body válido e treino salvo")
        void retorna201QuandoDadosValidos() throws Exception {
            var outputDto = stubOutputDto();
            when(treinoService.registrarTreinoManualAtleta(any(), any())).thenReturn(outputDto);

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bodyValido()))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fonteDados.value").value("MANUAL"))
                    .andExpect(jsonPath("$.status.value").value("REALIZADO"));

            verify(atletaProgressService).resolverAtletaIdAtual();
        }

        @Test
        @DisplayName("201 com tipo=PROVA (prova-no-plano-semanal, 4.3: registro manual do treino de prova)")
        void retorna201ComTipoProva() throws Exception {
            var outputDto = stubOutputDto();
            when(treinoService.registrarTreinoManualAtleta(any(), any())).thenReturn(outputDto);

            var body = mapper.writeValueAsString(Map.of(
                    "tipo", "PROVA",
                    "data", LocalDate.now().toString(),
                    "duracaoMinutos", 105,
                    "distanciaKm", 21.1,
                    "percepcaoEsforco", 8
            ));

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isCreated());
        }

        @Test
        @DisplayName("400 quando campo obrigatório tipo está ausente")
        void retorna400QuandoTipoAusente() throws Exception {
            var bodySemTipo = mapper.writeValueAsString(Map.of(
                    "data", LocalDate.now().toString(),
                    "duracaoMinutos", 45,
                    "percepcaoEsforco", 6
            ));

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bodySemTipo))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("400 quando percepcaoEsforco excede limite (RPE > 10)")
        void retorna400QuandoRpeInvalido() throws Exception {
            var bodyRpeInvalido = mapper.writeValueAsString(Map.of(
                    "tipo", "CONTINUO",
                    "data", LocalDate.now().toString(),
                    "duracaoMinutos", 45,
                    "percepcaoEsforco", 11
            ));

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bodyRpeInvalido))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("400 quando data é no futuro")
        void retorna400QuandoDataNoFuturo() throws Exception {
            var bodyDataFutura = mapper.writeValueAsString(Map.of(
                    "tipo", "CONTINUO",
                    "data", LocalDate.now().plusDays(1).toString(),
                    "duracaoMinutos", 45,
                    "percepcaoEsforco", 6
            ));

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bodyDataFutura))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("422 quando serviço lança DomainRuleViolationException (data > 7 dias)")
        void retorna422QuandoDataMaisQue7Dias() throws Exception {
            when(treinoService.registrarTreinoManualAtleta(any(), any()))
                    .thenThrow(new DomainRuleViolationException("Data do treino não pode ser anterior a 7 dias"));

            mockMvc.perform(post("/api/v1/atletas/me/treinos")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bodyValido()))
                    .andExpect(status().isUnprocessableEntity());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/atletas/me/treinos")
    class GetListarTreinosRecentes {

        @Test
        @DisplayName("200 com lista de treinos")
        void retorna200ComListaDeTreinos() throws Exception {
            when(treinoService.listarTreinosRecentes(any(), anyInt()))
                    .thenReturn(List.of(stubOutputDto()));

            mockMvc.perform(get("/api/v1/atletas/me/treinos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    .andExpect(jsonPath("$[0].fonteDados.value").value("MANUAL"));

            verify(atletaProgressService).resolverAtletaIdAtual();
        }

        @Test
        @DisplayName("200 com lista vazia quando não há treinos")
        void retorna200ComListaVazia() throws Exception {
            when(treinoService.listarTreinosRecentes(any(), anyInt())).thenReturn(List.of());

            mockMvc.perform(get("/api/v1/atletas/me/treinos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    .andExpect(jsonPath("$").isEmpty());
        }

        @Test
        @DisplayName("200 quando parâmetro dias é informado")
        void retorna200QuandoDiasInformado() throws Exception {
            when(treinoService.listarTreinosRecentes(any(), anyInt())).thenReturn(List.of());

            mockMvc.perform(get("/api/v1/atletas/me/treinos").param("dias", "14"))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("400 quando dias=0 (abaixo do mínimo permitido)")
        void retorna400QuandoDiasZero() throws Exception {
            mockMvc.perform(get("/api/v1/atletas/me/treinos").param("dias", "0"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("400 quando dias=31 (acima do máximo permitido)")
        void retorna400QuandoDias31() throws Exception {
            mockMvc.perform(get("/api/v1/atletas/me/treinos").param("dias", "31"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("200 quando dias=1 (valor mínimo permitido)")
        void retorna200QuandoDiasMinimo() throws Exception {
            when(treinoService.listarTreinosRecentes(any(), anyInt())).thenReturn(List.of());
            mockMvc.perform(get("/api/v1/atletas/me/treinos").param("dias", "1"))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("200 quando dias=30 (valor máximo permitido)")
        void retorna200QuandoDiasMaximo() throws Exception {
            when(treinoService.listarTreinosRecentes(any(), anyInt())).thenReturn(List.of());
            mockMvc.perform(get("/api/v1/atletas/me/treinos").param("dias", "30"))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/atletas/me/treinos/hoje")
    class GetTreinoHoje {

        @Test
        @DisplayName("200 com o treino de hoje, 'hoje' e as etapas com alvo")
        void retorna200ComTreino() throws Exception {
            UUID treinoId = UUID.randomUUID();
            when(treinoHojeService.getTreinoHoje(atletaId)).thenReturn(Optional.of(new TreinoHojeDto(
                    LocalDate.of(2026, 8, 27), treinoId, "INTERVALADO", "2x(4' forte)", 45, "Z4", 70, "PENDENTE",
                    null, null,
                    List.of(new TreinoHojeDto.EtapaAlvoDto(1, "INTERVALADO", "Tiro", 4, null, null, null,
                            AlvoPrimario.FC, 145, 151, null, "4:30-4:45")), null, null, null)));

            mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.hoje").value("2026-08-27"))
                    .andExpect(jsonPath("$.id").value(treinoId.toString()))
                    .andExpect(jsonPath("$.etapas[0].alvoPrimario").value("FC"))
                    .andExpect(jsonPath("$.etapas[0].fcAlvoMin").value(145))
                    .andExpect(jsonPath("$.etapas[0].paceAlvo").doesNotExist())
                    .andExpect(jsonPath("$.etapas[0].textoSecundario").value("4:30-4:45"));
        }

        @Test
        @DisplayName("204 quando não há treino planejado hoje")
        void retorna204SemTreino() throws Exception {
            when(treinoHojeService.getTreinoHoje(atletaId)).thenReturn(Optional.empty());

            mockMvc.perform(get("/api/v1/atletas/me/treinos/hoje"))
                    .andExpect(status().isNoContent());
        }
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/treinos/hoje/concluir")
    class PostConcluirHoje {

        @Test
        @DisplayName("1.24/C1: 200 com REALIZADO e treinoRealizadoId, sem corpo")
        void conclui() throws Exception {
            UUID realizadoId = UUID.randomUUID();
            when(treinoHojeService.concluirHoje(atletaId)).thenReturn(new TreinoHojeDto(
                    LocalDate.of(2026, 8, 27), UUID.randomUUID(), "FACIL", null, 40, null, null,
                    "REALIZADO", null, null, null, null, realizadoId, null));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/concluir"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("REALIZADO"))
                    .andExpect(jsonPath("$.treinoRealizadoId").value(realizadoId.toString()))
                    .andExpect(jsonPath("$.fracaoExecucao").doesNotExist());
        }

        @Test
        @DisplayName("1.24/C3: regra de domínio → 422 com a mensagem do serviço")
        void regraDeNegocio() throws Exception {
            when(treinoHojeService.concluirHoje(atletaId))
                    .thenThrow(new DomainRuleViolationException("Execução parcial já declarada"));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/concluir"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.message").value("Execução parcial já declarada"));
        }
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/treinos/hoje/parcial")
    class PostParcialHoje {

        @Test
        @DisplayName("1.24/C2: 200 com PARCIAL, fracaoExecucao e sem treinoRealizadoId")
        void parcial() throws Exception {
            when(treinoHojeService.declararParcialHoje(atletaId,
                    new br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto(2, null)))
                    .thenReturn(new TreinoHojeDto(LocalDate.of(2026, 8, 27), UUID.randomUUID(), "INTERVALADO",
                            null, 40, null, null, "PARCIAL", null, null, null,
                            new java.math.BigDecimal("0.500"), null, null));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/parcial")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"etapasConcluidas\":2}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("PARCIAL"))
                    .andExpect(jsonPath("$.fracaoExecucao").value(0.5))
                    .andExpect(jsonPath("$.treinoRealizadoId").doesNotExist());
        }

        @Test
        @DisplayName("200 sem corpo (prescrito zero): o serviço recebe nulo")
        void semCorpo() throws Exception {
            when(treinoHojeService.declararParcialHoje(atletaId, null)).thenReturn(new TreinoHojeDto(
                    LocalDate.of(2026, 8, 27), UUID.randomUUID(), "FACIL", null, null, null, null,
                    "PARCIAL", null, null, null, null, null, null));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/parcial"))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("1.24/C3: etapasConcluidas ou duracaoFeitaMin negativos → 400 sem chamar o serviço")
        void negativo() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/parcial")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"etapasConcluidas\":-1}"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/parcial")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"duracaoFeitaMin\":-1}"))
                    .andExpect(status().isBadRequest());
            verify(treinoHojeService, never()).declararParcialHoje(any(), any());
        }

        @Test
        @DisplayName("1.24/C3: fração fora de (0, 1) → 422 com a mensagem")
        void foraDoIntervalo() throws Exception {
            when(treinoHojeService.declararParcialHoje(eq(atletaId), any()))
                    .thenThrow(new DomainRuleViolationException("Fração fora de (0, 1)"));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/parcial")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"etapasConcluidas\":0}"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.message").value("Fração fora de (0, 1)"));
        }
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/treinos/hoje/pular")
    class PostPularHoje {

        private TreinoHojeDto pulado(String motivo) {
            return new TreinoHojeDto(LocalDate.of(2026, 8, 27), UUID.randomUUID(), "FACIL", null, 40, null, null,
                    "PERDIDO", motivo, java.time.LocalDateTime.of(2026, 8, 27, 7, 0), null, null, null, null);
        }

        @Test
        @DisplayName("200 com motivo: devolve o planejado PERDIDO com motivo e carimbo")
        void pulaComMotivo() throws Exception {
            when(treinoHojeService.pularHoje(atletaId, MotivoPulo.DOR)).thenReturn(pulado("DOR"));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"motivo\":\"DOR\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.statusTreino").value("PERDIDO"))
                    .andExpect(jsonPath("$.motivoPulo").value("DOR"))
                    .andExpect(jsonPath("$.puladoEm").exists());
        }

        @Test
        @DisplayName("200 sem corpo: motivo é opcional")
        void pulaSemCorpo() throws Exception {
            when(treinoHojeService.pularHoje(atletaId, null)).thenReturn(pulado(null));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.motivoPulo").doesNotExist());
        }

        @Test
        @DisplayName("400 quando o motivo não está na lista")
        void motivoInvalido() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"motivo\":\"PREGUICA\"}"))
                    .andExpect(status().isBadRequest());
            verify(treinoHojeService, never()).pularHoje(any(), any());
        }

        @Test
        @DisplayName("422 quando não há treino hoje ou já foi realizado")
        void regraDeNegocio() throws Exception {
            when(treinoHojeService.pularHoje(any(), any()))
                    .thenThrow(new DomainRuleViolationException("Não há treino planejado hoje"));

            mockMvc.perform(post("/api/v1/atletas/me/treinos/hoje/pular")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isUnprocessableEntity());
        }
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/treinos/{treinoPlanejadoId}/pular")
    class PostPularTreino {

        private final UUID treinoId = UUID.randomUUID();
        private static final String URL = "/api/v1/atletas/me/treinos/{id}/pular";

        private br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto declarado(MotivoPulo motivo) {
            return br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto.builder()
                    .id(treinoId)
                    .statusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PERDIDO)
                    .motivoPulo(motivo)
                    .puladoEm(java.time.LocalDateTime.of(2026, 12, 20, 12, 0))
                    .build();
        }

        @Test
        @DisplayName("1.16: 200 com motivo, atleta do token e treino da rota")
        void comMotivo() throws Exception {
            when(puloRetroativoService.pular(atletaId, treinoId, MotivoPulo.DOR)).thenReturn(declarado(MotivoPulo.DOR));

            mockMvc.perform(post(URL, treinoId).contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"DOR\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(treinoId.toString()))
                    .andExpect(jsonPath("$.motivoPulo").value("DOR"))
                    .andExpect(jsonPath("$.puladoEm").exists());
        }

        @Test
        @DisplayName("1.16: 200 sem corpo, motivo nulo")
        void semCorpo() throws Exception {
            when(puloRetroativoService.pular(atletaId, treinoId, null)).thenReturn(declarado(null));

            mockMvc.perform(post(URL, treinoId)).andExpect(status().isOk());

            verify(puloRetroativoService).pular(atletaId, treinoId, null);
        }

        @Test
        @DisplayName("1.16: 400 com motivo fora da lista, sem chamar o serviço")
        void motivoInvalido() throws Exception {
            mockMvc.perform(post(URL, treinoId).contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"PREGUICA\"}"))
                    .andExpect(status().isBadRequest());
            verify(puloRetroativoService, never()).pular(any(), any(), any());
        }

        @Test
        @DisplayName("1.16: 404 para treino não visível ou de outro atleta")
        void naoEncontrado() throws Exception {
            when(puloRetroativoService.pular(any(), any(), any()))
                    .thenThrow(new br.com.menthoros.backend.exception.DomainNotFoundException("Treino não encontrado"));

            mockMvc.perform(post(URL, treinoId)).andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("1.16: 422 fora da janela, futuro ou estado recusado")
        void regra() throws Exception {
            when(puloRetroativoService.pular(any(), any(), any()))
                    .thenThrow(new DomainRuleViolationException("A semana deste treino já fechou"));

            mockMvc.perform(post(URL, treinoId)).andExpect(status().isUnprocessableEntity());
        }

        @Test
        @DisplayName("1.16: 409 na segunda perda do conflito")
        void conflito() throws Exception {
            when(puloRetroativoService.pular(any(), any(), any()))
                    .thenThrow(new org.springframework.orm.ObjectOptimisticLockingFailureException(
                            br.com.menthoros.backend.entity.TreinoPlanejado.class, treinoId));

            mockMvc.perform(post(URL, treinoId)).andExpect(status().isConflict());
        }
    }

    @Nested
    @DisplayName("POST /api/v1/atletas/me/realizados/{id}/feedback")
    class PostFeedback {

        private final UUID treinoId = UUID.randomUUID();

        @Test
        @DisplayName("200 com RPE e sensações válidos")
        void retorna200() throws Exception {
            var outputDto = stubOutputDto();
            when(treinoFeedbackService.registrarFeedback(eq(atletaId), eq(treinoId), any())).thenReturn(outputDto);

            mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", treinoId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "percepcaoEsforco", 6, "sensacoes", List.of("PERNAS_PESADAS")))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fonteDados.value").value("MANUAL"));
        }

        @Test
        @DisplayName("400 quando percepcaoEsforco está ausente")
        void retorna400SemRpe() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", treinoId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("sensacoes", List.of("DOR")))))
                    .andExpect(status().isBadRequest());
            verify(treinoFeedbackService, never()).registrarFeedback(any(), any(), any());
        }

        @Test
        @DisplayName("400 quando percepcaoEsforco excede 10")
        void retorna400RpeInvalido() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", treinoId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("percepcaoEsforco", 11))))
                    .andExpect(status().isBadRequest());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.CsvSource({
                "nivelDor,0", "nivelDor,11", "nivelFadiga,0", "nivelFadiga,11",
                "qualidadeSonoNoiteAnterior,0", "qualidadeSonoNoiteAnterior,11",
                "nivelRecuperacao,0", "nivelRecuperacao,11"})
        @DisplayName("1.26/C6 — 400 quando dor, fadiga, sono ou recuperação saem de 1 a 10")
        void retorna400SinalForaDaFaixa(String campo, int valor) throws Exception {
            mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", treinoId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("percepcaoEsforco", 6, campo, valor))))
                    .andExpect(status().isBadRequest());
            verify(treinoFeedbackService, never()).registrarFeedback(any(), any(), any());
        }

        @Test
        @DisplayName("404 quando o realizado não existe, é de outro atleta ou de outro tenant")
        void retorna404() throws Exception {
            when(treinoFeedbackService.registrarFeedback(any(), any(), any()))
                    .thenThrow(new DomainNotFoundException("Treino realizado não encontrado"));

            mockMvc.perform(post("/api/v1/atletas/me/realizados/{id}/feedback", treinoId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("percepcaoEsforco", 5))))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/atletas/me/realizados/{id}/trajeto (add-activity-gps-trace)")
    class GetTrajeto {

        @Test
        @DisplayName("200 com polyline, arrays paralelos e deviceName")
        void retorna200ComTrajeto() throws Exception {
            UUID treinoId = UUID.randomUUID();
            when(atletaGpsTraceService.buscarTrajeto(atletaId, treinoId))
                    .thenReturn(new br.com.menthoros.backend.dto.output.GpsTraceOutputDto(
                            1, 3, "_p~iF~ps|U_ulLnnqC_mqNvxq`@", List.of(0, 4, 9),
                            java.util.Arrays.asList(112, null, 118), "Forerunner 265"));

            mockMvc.perform(get("/api/v1/atletas/me/realizados/{id}/trajeto", treinoId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.v").value(1))
                    .andExpect(jsonPath("$.n").value(3))
                    .andExpect(jsonPath("$.polyline").value("_p~iF~ps|U_ulLnnqC_mqNvxq`@"))
                    .andExpect(jsonPath("$.tSeg[2]").value(9))
                    .andExpect(jsonPath("$.fc[1]").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.deviceName").value("Forerunner 265"));
        }

        @Test
        @DisplayName("404 quando o serviço não encontra (outro atleta, outro tenant ou sem trajeto)")
        void retorna404() throws Exception {
            UUID treinoId = UUID.randomUUID();
            when(atletaGpsTraceService.buscarTrajeto(atletaId, treinoId))
                    .thenThrow(new DomainNotFoundException("Trajeto não encontrado para este treino"));

            mockMvc.perform(get("/api/v1/atletas/me/realizados/{id}/trajeto", treinoId))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    @DisplayName("GET /api/v1/atletas/me/melhores-esforcos")
    class GetMelhoresEsforcos {

        @Test
        @DisplayName("200 com janela default 42d quando não informada")
        void retorna200ComJanelaDefault() throws Exception {
            when(melhorEsforcoService.buscarParaAtleta(atletaId, "42d"))
                    .thenReturn(new br.com.menthoros.backend.dto.output.MelhoresEsforcosOutputDto(
                            List.of(new br.com.menthoros.backend.dto.output.MelhorEsforcoDto(
                                    "5k", 5000.0, 1796, "5:59/km")),
                            true));

            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.integracaoConectada").value(true))
                    .andExpect(jsonPath("$.marcas[0].distanciaLabel").value("5k"));
        }

        @Test
        @DisplayName("200 com janela custom repassada ao serviço")
        void repassaJanelaCustomAoServico() throws Exception {
            when(melhorEsforcoService.buscarParaAtleta(atletaId, "1y"))
                    .thenReturn(new br.com.menthoros.backend.dto.output.MelhoresEsforcosOutputDto(List.of(), true));

            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos").param("janela", "1y"))
                    .andExpect(status().isOk());

            verify(melhorEsforcoService).buscarParaAtleta(atletaId, "1y");
        }

        @Test
        @DisplayName("200 com integracaoConectada=false quando o atleta não tem integração (CA2)")
        void retorna200SemIntegracao() throws Exception {
            when(melhorEsforcoService.buscarParaAtleta(atletaId, "42d"))
                    .thenReturn(new br.com.menthoros.backend.dto.output.MelhoresEsforcosOutputDto(List.of(), false));

            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.integracaoConectada").value(false))
                    .andExpect(jsonPath("$.marcas").isEmpty());
        }

        @Test
        @DisplayName("200 com marcas parciais quando o atleta está conectado mas sem dado suficiente (CA3)")
        void retorna200ComMarcasParciais() throws Exception {
            when(melhorEsforcoService.buscarParaAtleta(atletaId, "42d"))
                    .thenReturn(new br.com.menthoros.backend.dto.output.MelhoresEsforcosOutputDto(List.of(), true));

            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.integracaoConectada").value(true))
                    .andExpect(jsonPath("$.marcas").isEmpty());
        }

        @Test
        @DisplayName("400 quando janela não é 42d/1y/all")
        void retorna400JanelaInvalida() throws Exception {
            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos").param("janela", "90d"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        @DisplayName("502 quando o intervals.icu falha")
        void retorna502QuandoIntervalsIcuFalha() throws Exception {
            when(melhorEsforcoService.buscarParaAtleta(atletaId, "42d"))
                    .thenThrow(new br.com.menthoros.backend.exception.IntervalsIcuApiException(
                            org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "falhou"));

            mockMvc.perform(get("/api/v1/atletas/me/melhores-esforcos"))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.status").value(502));
        }
    }

    // -------------------------------------------------------------------------

    private String bodyValido() throws Exception {
        return mapper.writeValueAsString(Map.of(
                "tipo", "CONTINUO",
                "data", LocalDate.now().toString(),
                "duracaoMinutos", 45,
                "percepcaoEsforco", 6
        ));
    }

    private TreinoRealizadoOutputDto stubOutputDto() {
        return new TreinoRealizadoOutputDto(
                UUID.randomUUID(), LocalDate.now(), null, TipoTreino.CONTINUO,
                null, null, "00:45:00", null, null, null,
                null, null, null, null, null, null, null, null,
                6, null, null, null, // percepcaoEsforco..intensidadeReal
                null, // runningDynamics
                null, null, null, null, null, null, // decouplingPercentual..nivelEstresse
                null, null, null, // nivelDor, nivelFadiga, nivelRecuperacao
                FonteDados.MANUAL, null, TreinoExecucaoStatus.REALIZADO, null, null, null, null, null, null, null, null, null, null);
    }
}
