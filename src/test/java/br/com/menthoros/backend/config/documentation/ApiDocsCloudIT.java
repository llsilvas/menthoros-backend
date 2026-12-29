package br.com.menthoros.backend.config.documentation;

import br.com.menthoros.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** "integration" por último: sobrepõe o datasource e o Keycloak do perfil cloud. */
@ActiveProfiles(value = {"cloud", "integration"}, inheritProfiles = false)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"SMTP_HOST=localhost", "SMTP_USER=teste", "SMTP_PASSWORD=teste"})
@DisplayName("Perfil cloud: documentação da API fechada")
class ApiDocsCloudIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private Environment environment;

    @ParameterizedTest
    @ValueSource(strings = {"/api-docs", "/api-docs/swagger-config", "/swagger-ui.html",
            "/swagger-ui/index.html", "/swagger-ui/swagger-initializer.js", "/v3/api-docs"})
    void anonimoRecebe404(String rota) throws Exception {
        mockMvc.perform(get(rota)).andExpect(status().isNotFound());
    }

    @Test
    void integrationSobrepoeCloud() {
        assertThat(environment.getActiveProfiles()).containsExactly("cloud", "integration");
    }
}
