package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.config.core.JacksonConfig;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.mapper.AtletaMapper;
import br.com.menthoros.backend.repository.TenantValidationRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.AtletaService;
import br.com.menthoros.backend.services.UsuarioSyncService;
import br.com.menthoros.backend.testsupport.AuthWebMvcTestConfig;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static br.com.menthoros.backend.testsupport.JwtTestSupport.adminJwt;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.atletaJwt;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.stubUsuarioAtivo;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.tecnicoJwt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contrato HTTP de {@code POST /api/v1/atletas/{id}/release}, com a cadeia de segurança real. */
@WebMvcTest(controllers = AtletaController.class)
@Import({JacksonConfig.class, AuthWebMvcTestConfig.class})
class AtletaControllerLiberacaoTest {

    private static final String SEM_LESAO = "{\"temLesao\":false}";

    @Autowired private MockMvc mockMvc;

    @MockitoBean private AtletaService atletaService;
    @MockitoBean private AtletaMapper atletaMapper;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private UsuarioSyncService usuarioSyncService;
    @MockitoBean private UsuarioRepository usuarioRepository;
    @MockitoBean private TenantValidationRepository tenantValidationRepository;

    private final UUID atletaId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        stubUsuarioAtivo(usuarioSyncService);
        when(tenantValidationRepository.resourceBelongsToTenant(any(), any())).thenReturn(true);
    }

    private ResultActions liberar(RequestPostProcessor papel, String corpo) throws Exception {
        return mockMvc.perform(post("/api/v1/atletas/{id}/release", atletaId).with(papel)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    @Test
    @DisplayName("treinador e admin liberam com 204")
    void libera() throws Exception {
        liberar(tecnicoJwt(), SEM_LESAO).andExpect(status().isNoContent());
        liberar(adminJwt(), "{\"temLesao\":true,\"descricaoLesao\":\"joelho\"}").andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("sem temLesao, ou lesão sem descrição, devolve 400 sem chamar o serviço")
    void corpoInvalido() throws Exception {
        liberar(tecnicoJwt(), "{}").andExpect(status().isBadRequest());
        liberar(tecnicoJwt(), "{\"temLesao\":true,\"descricaoLesao\":\" \"}").andExpect(status().isBadRequest());
        verifyNoInteractions(atletaService);
    }

    @Test
    @DisplayName("papel ATLETA e atleta de outra assessoria recebem 403")
    void proibido() throws Exception {
        liberar(atletaJwt(), SEM_LESAO).andExpect(status().isForbidden());
        when(tenantValidationRepository.resourceBelongsToTenant(any(), any())).thenReturn(false);
        liberar(tecnicoJwt(), SEM_LESAO).andExpect(status().isForbidden());
        verifyNoInteractions(atletaService);
    }

    @Test
    @DisplayName("campo faltando sai como 422 e atleta inativo como 404")
    void recusas() throws Exception {
        doThrow(new DomainRuleViolationException("Não é possível liberar: falta peso."))
                .when(atletaService).liberarParaTreino(any(), any());
        liberar(tecnicoJwt(), SEM_LESAO).andExpect(status().isUnprocessableEntity());

        doThrow(new ResourceNotFoundException("Atleta não encontrado"))
                .when(atletaService).liberarParaTreino(any(), any());
        liberar(tecnicoJwt(), SEM_LESAO).andExpect(status().isNotFound());
    }
}
