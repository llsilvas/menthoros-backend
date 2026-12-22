package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * fix-zone-estimated-disclosure (GAP-150, A2/N5): o sinal de zona estimada chega pelo endpoint que a
 * tela do atleta consome, com token de ATLETA, junto de z1..z5. Fixtures num tenant criado no teste.
 */
@AutoConfigureMockMvc
@DisplayName("GET /api/v1/atletas/me/metricas/zonas — sinal de zona estimada")
class AtletaZonasEstimadasIT extends AbstractIntegrationTest {

    private static final String URL = "/api/v1/atletas/me/metricas/zonas";

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;

    private UUID tenantId;
    private UUID subAtleta;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Zonas Estimadas");
        assessoria.setDominio("zonas-estimadas-" + UUID.randomUUID());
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
        novo.setFcMaxima(190);
        atleta = atletaRepository.save(novo);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("limiar não registrado → zonesEstimated = true, junto de z1..z5")
    void limiarAusenteEstimada() throws Exception {
        mockMvc.perform(get(URL).with(jwtDe("ROLE_ATLETA")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zonesEstimated").value(true))
                .andExpect(jsonPath("$.z1").value(0))
                .andExpect(jsonPath("$.duracaoTotalSegundos").value(0));
    }

    @Test
    @DisplayName("limiar registrado → zonesEstimated = false")
    void limiarRegistradoMedida() throws Exception {
        atleta.setFcLimiar(170);
        atletaRepository.save(atleta);

        mockMvc.perform(get(URL).with(jwtDe("ROLE_ATLETA")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zonesEstimated").value(false));
    }

    @Test
    @DisplayName("N5: token de treinador no endpoint do atleta continua recusado")
    void tokenTecnicoRecusado() throws Exception {
        mockMvc.perform(get(URL).with(jwtDe("ROLE_TECNICO")))
                .andExpect(status().isForbidden());
    }

    private RequestPostProcessor jwtDe(String papel) {
        return jwt()
                .authorities(new SimpleGrantedAuthority(papel))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
