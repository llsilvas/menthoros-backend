package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.config.core.JacksonConfig;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.mapper.AtletaMapper;
import br.com.menthoros.backend.repository.TenantValidationRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.AtletaService;
import br.com.menthoros.backend.services.UsuarioSyncService;
import br.com.menthoros.backend.testsupport.AuthWebMvcTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static br.com.menthoros.backend.testsupport.JwtTestSupport.atletaJwt;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.stubUsuarioAtivo;
import static br.com.menthoros.backend.testsupport.JwtTestSupport.tecnicoJwt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contrato HTTP de {@code POST /api/v1/atletas/{id}/convite}: o 409 de atleta já vinculado sai com
 * {@code code} no corpo (o roster decide por ele), o 409 da corrida de emissões sai sem {@code code},
 * e id de outro tenant responde 404.
 */
@WebMvcTest(controllers = AtletaController.class)
@Import({JacksonConfig.class, AuthWebMvcTestConfig.class})
class AtletaControllerConviteTest {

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

    @Nested
    @DisplayName("convidarAtleta")
    class ConvidarAtleta {

        @Test
        @DisplayName("convite emitido devolve 202 sem corpo")
        void emitido() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/{id}/convite", atletaId).with(tecnicoJwt()))
                    .andExpect(status().isAccepted());

            verify(atletaService).gerarConvite(atletaId);
        }

        @Test
        @DisplayName("atleta já vinculado devolve 409 com code ATLETA_JA_VINCULADO e a mensagem")
        void atletaVinculado() throws Exception {
            doThrow(new DomainConflictCodeException("ATLETA_JA_VINCULADO", "Este atleta já tem conta de acesso"))
                    .when(atletaService).gerarConvite(atletaId);

            mockMvc.perform(post("/api/v1/atletas/{id}/convite", atletaId).with(tecnicoJwt()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409))
                    .andExpect(jsonPath("$.code").value("ATLETA_JA_VINCULADO"))
                    .andExpect(jsonPath("$.message").value("Este atleta já tem conta de acesso"));
        }

        @Test
        @DisplayName("409 da corrida de emissões sai sem code, para o roster não confundir com atleta vinculado")
        void corridaDeEmissaoSemCode() throws Exception {
            doThrow(new DomainConflictException("Já existe um convite sendo emitido para este atleta; tente de novo"))
                    .when(atletaService).gerarConvite(atletaId);

            mockMvc.perform(post("/api/v1/atletas/{id}/convite", atletaId).with(tecnicoJwt()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").doesNotExist());
        }

        @Test
        @DisplayName("atleta de outro tenant (o service não encontra no tenant) responde 404")
        void outroTenant() throws Exception {
            doThrow(new DomainNotFoundException("Atleta não encontrado: " + atletaId))
                    .when(atletaService).gerarConvite(atletaId);

            mockMvc.perform(post("/api/v1/atletas/{id}/convite", atletaId).with(tecnicoJwt()))
                    .andExpect(status().isNotFound());
        }

        @Test
        @DisplayName("papel ATLETA não convida: 403 e o service nem é consultado")
        void atletaNaoConvida() throws Exception {
            mockMvc.perform(post("/api/v1/atletas/{id}/convite", atletaId).with(atletaJwt()))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(atletaService);
        }
    }
}
