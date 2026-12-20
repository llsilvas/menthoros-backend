package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.config.core.JacksonConfig;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.dto.output.ReporteLesaoOutputDto;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.exception.SubjectInvalidoException;
import br.com.menthoros.backend.repository.TenantValidationRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.security.AuthenticatedAtletaResolver;
import br.com.menthoros.backend.services.InjuryClearanceService;
import br.com.menthoros.backend.services.UsuarioSyncService;
import br.com.menthoros.backend.testsupport.AuthWebMvcTestConfig;
import br.com.menthoros.backend.testsupport.JwtTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static br.com.menthoros.backend.testsupport.JwtTestSupport.adminJwt;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.atletaJwt;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.tecnicoJwt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Autorização, contrato HTTP e mapeamento de erro dos endpoints de lesão, com a cadeia de segurança real. */
@WebMvcTest(InjuryClearanceController.class)
@Import({JacksonConfig.class, AuthWebMvcTestConfig.class})
class InjuryClearanceControllerAuthTest {

    private static final String ME = "/api/v1/atletas/me/lesao";

    @Autowired private MockMvc mockMvc;
    @MockitoBean private InjuryClearanceService service;
    @MockitoBean private AuthenticatedAtletaResolver atletaResolver;
    @MockitoBean private TenantValidationRepository tenantValidationRepository;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private UsuarioSyncService usuarioSyncService;
    @MockitoBean private UsuarioRepository usuarioRepository;

    private final UUID atleta = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        JwtTestSupport.stubUsuarioAtivo(usuarioSyncService);
        when(atletaResolver.resolverAtletaIdAtual()).thenReturn(atleta);
    }

    @Test
    @DisplayName("POST /me/lesao devolve 200 com o estado gravado e resolve o atleta pelo token")
    void reportarDevolveEstado() throws Exception {
        when(service.report(atleta, "dor no joelho")).thenReturn(new ReporteLesaoOutputDto(true, "dor no joelho"));

        mockMvc.perform(post(ME).with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"descricao\":\"dor no joelho\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.temLesao").value(true))
                .andExpect(jsonPath("$.descricaoLesao").value("dor no joelho"));
    }

    @Test
    @DisplayName("POST /me/lesao com descrição de 501 caracteres devolve 400 sem chamar o serviço")
    void descricaoLonga() throws Exception {
        mockMvc.perform(post(ME).with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"descricao\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("POST /me/lesao/sinal-liberacao devolve 204 sem corpo e repassa o tipo")
    void sinal() throws Exception {
        mockMvc.perform(post(ME + "/sinal-liberacao").with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tipo\":\"SEM_DOR\"}"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(service).requestClearance(atleta, ClearanceSignal.SEM_DOR);
    }

    @Test
    @DisplayName("sinal com tipo fora do enum ou ausente devolve 400")
    void sinalInvalido() throws Exception {
        for (String corpo : new String[]{"{\"tipo\":\"OUTRO\"}", "{}"}) {
            mockMvc.perform(post(ME + "/sinal-liberacao").with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                            .content(corpo))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("409 do serviço sai com status, error, message e code no corpo")
    void conflitoComCode() throws Exception {
        doThrow(new DomainConflictCodeException("PEDIDO_JA_PENDENTE", "Já existe um pedido de liberação em aberto."))
                .when(service).requestClearance(any(), any());

        mockMvc.perform(post(ME + "/sinal-liberacao").with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tipo\":\"SEM_DOR\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("PEDIDO_JA_PENDENTE"))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    @DisplayName("sub que não é UUID devolve 400 com mensagem fixa, sem code e sem ecoar o valor")
    void subInvalido() throws Exception {
        doThrow(new SubjectInvalidoException()).when(service).report(any(), any());

        mockMvc.perform(post(ME).with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"descricao\":\"dor\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Token com identificador de usuário inválido."))
                .andExpect(jsonPath("$.code").doesNotExist());
    }

    @Test
    @DisplayName("treinador nos endpoints /me recebe 403 (CA12)")
    void treinadorNoMe() throws Exception {
        for (RequestPostProcessor papel : new RequestPostProcessor[]{tecnicoJwt(), adminJwt()}) {
            mockMvc.perform(post(ME).with(papel).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(ME + "/sinal-liberacao").with(papel).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"tipo\":\"SEM_DOR\"}"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("atleta nos endpoints do treinador recebe 403 (CA12)")
    void atletaNoTreinador() throws Exception {
        UUID id = UUID.randomUUID();
        for (String caminho : new String[]{"/liberacao", "/sinal-liberacao/recusa", "/ciencia"}) {
            mockMvc.perform(post("/api/v1/atletas/" + id + "/lesao" + caminho).with(atletaJwt())
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("treinador e admin liberam, recusam e dão ciência com 204")
    void treinadorDecide() throws Exception {
        UUID id = UUID.randomUUID();
        for (RequestPostProcessor papel : new RequestPostProcessor[]{tecnicoJwt(), adminJwt()}) {
            mockMvc.perform(post("/api/v1/atletas/" + id + "/lesao/liberacao").with(papel)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"observacao\":\"ok\"}"))
                    .andExpect(status().isNoContent());
            mockMvc.perform(post("/api/v1/atletas/" + id + "/lesao/sinal-liberacao/recusa").with(papel))
                    .andExpect(status().isNoContent());
            mockMvc.perform(post("/api/v1/atletas/" + id + "/lesao/ciencia").with(papel))
                    .andExpect(status().isNoContent());
        }
        verify(service, never()).report(any(), any());
    }

    @Test
    @DisplayName("atleta de outro tenant no /{id} devolve 404")
    void outroTenant() throws Exception {
        UUID id = UUID.randomUUID();
        doThrow(new ResourceNotFoundException("Atleta não encontrado: " + id)).when(service).acknowledge(eq(id));

        mockMvc.perform(post("/api/v1/atletas/" + id + "/lesao/ciencia").with(tecnicoJwt()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("atleta INATIVO: reporte e pedido de liberação devolvem 404 (CA37)")
    void atletaInativo() throws Exception {
        doThrow(new ResourceNotFoundException("Atleta não encontrado: " + atleta)).when(service).report(any(), any());
        doThrow(new ResourceNotFoundException("Atleta não encontrado: " + atleta)).when(service)
                .requestClearance(any(), any());

        mockMvc.perform(post(ME).with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"descricao\":\"dor\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(ME + "/sinal-liberacao").with(atletaJwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tipo\":\"SEM_DOR\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("sem autenticação devolve 401")
    void semAutenticacao() throws Exception {
        mockMvc.perform(post(ME).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
