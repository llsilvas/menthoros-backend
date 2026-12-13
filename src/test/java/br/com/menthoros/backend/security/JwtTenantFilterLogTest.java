package br.com.menthoros.backend.security;

import br.com.menthoros.backend.LogCapture;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.UsuarioSyncService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** O log de rejeição do filtro de tenant não carrega segredo de caminho (fix-log-secret-exposure). */
class JwtTenantFilterLogTest {

    private final JwtTenantFilter filter =
            new JwtTenantFilter(mock(UsuarioSyncService.class), mock(UsuarioRepository.class));

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Nested
    @DisplayName("doFilterInternal")
    class DoFilterInternal {

        @Test
        @DisplayName("webhook com JWT sem tenant_id: rejeita e loga a rota com o segredo mascarado")
        void jwtSemTenantNoWebhookNaoLogaOSegredo() throws Exception {
            String segredo = "segredo-sintetico-4b2d";
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                    Jwt.withTokenValue("token").header("alg", "none").subject(UUID.randomUUID().toString()).build()));
            MockHttpServletResponse response = new MockHttpServletResponse();

            try (LogCapture logs = new LogCapture()) {
                filter.doFilter(new MockHttpServletRequest("POST", "/api/v1/garmin/webhook/" + segredo),
                        response, new MockFilterChain());

                assertThat(response.getStatus()).isEqualTo(403);
                assertThat(logs.linhas()).noneMatch(l -> l.contains(segredo));
                assertThat(logs.linhas()).anyMatch(l -> l.contains("uri=/api/v1/garmin/webhook/***"));
            }
        }
    }
}
