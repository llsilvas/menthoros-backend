package br.com.menthoros.backend.config.documentation;

import br.com.menthoros.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles(value = {"cloud", "integration"}, inheritProfiles = false)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"SMTP_HOST=localhost", "SMTP_USER=teste", "SMTP_PASSWORD=teste",
        "API_DOCS_ENABLED=true"})
@DisplayName("Perfil cloud com API_DOCS_ENABLED=true: JSON e UI reabrem juntos")
class ApiDocsCloudReabertoIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @ParameterizedTest
    @ValueSource(strings = {"/api-docs", "/swagger-ui/index.html"})
    void anonimoRecebe200(String rota) throws Exception {
        mockMvc.perform(get(rota)).andExpect(status().isOk());
    }
}
