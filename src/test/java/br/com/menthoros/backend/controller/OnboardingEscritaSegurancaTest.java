package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.mapper.OnboardingMapper;
import br.com.menthoros.backend.security.JwtTenantFilter;
import br.com.menthoros.backend.security.StructuredLoggingFilter;
import br.com.menthoros.backend.services.onboarding.OnboardingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Classe separada: com method security ligada, os mocks do slice deixam de ser resetados entre testes
@WebMvcTest(controllers = OnboardingController.class, excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE,
        classes = {JwtTenantFilter.class, StructuredLoggingFilter.class}))
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("OnboardingController: autorização das escritas")
class OnboardingEscritaSegurancaTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class SegurancaDeMetodo {}

    @Autowired private MockMvc mockMvc;
    @MockitoBean private OnboardingService onboardingService;
    @MockitoBean private OnboardingMapper onboardingMapper;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("403 para quem é só treinador ou admin nas duas escritas (CA11)")
    void treinadorSemRoleAtletaNaoEscreve() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                "coach", "n/a", List.of(new SimpleGrantedAuthority("ROLE_TECNICO"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"))));

        for (String rota : List.of("/api/v1/atletas/{atletaId}/onboarding",
                "/api/v1/atletas/{atletaId}/onboarding/concluir")) {
            mockMvc.perform(post(rota, UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(onboardingService);
    }
}
