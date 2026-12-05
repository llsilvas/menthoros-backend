package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.MetricasDiarias;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.MetricasDiariasRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SEC-01 / GAP-026 — isolamento de tenant em {@code POST /api/v1/atletas/{id}/recalcular-metricas}.
 *
 * <p>Antes da correção o endpoint só exigia papel (TECNICO/ADMIN): qualquer técnico autenticado
 * que soubesse o UUID de um atleta de outra assessoria disparava o recálculo, e o
 * {@code TsbServiceImpl} resolve o atleta por {@code findById} global — apagando e reconstruindo
 * as métricas diárias de dado de saúde de outro tenant.
 *
 * <p>Os três casos cobertos aqui são o contrato de aceitação da remediação:
 * <ol>
 *   <li>técnico autorizado, atleta do próprio tenant → 204 (comportamento preservado);</li>
 *   <li>técnico, atleta de outro tenant → 403 e <b>nenhum efeito colateral</b> no histórico alheio;</li>
 *   <li>ADMIN continua operando no próprio tenant (papel legítimo preservado) e também não
 *       atravessa a fronteira de tenant por esta rota.</li>
 * </ol>
 */
@AutoConfigureMockMvc
@DisplayName("POST /api/v1/atletas/{id}/recalcular-metricas — isolamento de tenant (SEC-01)")
class AtletaRecalcularMetricasTenantIT extends AbstractIntegrationTest {

    private static final LocalDate DIA_MARCADOR = LocalDate.of(2026, 1, 15);

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private MetricasDiariasRepository metricasDiariasRepository;

    private UUID tenantAId;
    private UUID tenantBId;
    private UUID atletaAId;
    private UUID atletaBId;
    private UUID tecnicoA;
    private UUID adminA;

    @BeforeEach
    void setUp() {
        Assessoria assessoriaA = novaAssessoria("A");
        Assessoria assessoriaB = novaAssessoria("B");
        tenantAId = assessoriaA.getId();
        tenantBId = assessoriaB.getId();

        Atleta atletaA = atletaDe("Atleta A", assessoriaA);
        Atleta atletaB = atletaDe("Atleta B", assessoriaB);
        atletaAId = atletaA.getId();
        atletaBId = atletaB.getId();

        tecnicoA = UUID.randomUUID();
        adminA = UUID.randomUUID();
        criarUsuario(tecnicoA, assessoriaA, UserRole.TECNICO);
        criarUsuario(adminA, assessoriaA, UserRole.ADMIN);

        // Linha-marcador no histórico do atleta de OUTRO tenant. Se o recálculo cross-tenant
        // chegasse a rodar, o TsbServiceImpl apagaria/reconstruiria este intervalo e o tss mudaria.
        MetricasDiarias marcador = new MetricasDiarias();
        marcador.setAtleta(atletaB);
        marcador.setTenantId(tenantBId);
        marcador.setData(DIA_MARCADOR);
        marcador.setTss(42);
        marcador.setCtl(50.0);
        marcador.setAtl(40.0);
        marcador.setTsb(10.0);
        metricasDiariasRepository.save(marcador);
    }

    @Test
    @DisplayName("técnico autorizado sobre atleta do próprio tenant → 204")
    void tecnicoDoTenantRecalculaAtletaDoProprioTenant() throws Exception {
        mockMvc.perform(post("/api/v1/atletas/{id}/recalcular-metricas", atletaAId)
                        .with(jwtDe(tecnicoA, tenantAId, "TECNICO")))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("técnico sobre atleta de outro tenant → 403 e histórico alheio intacto")
    void tecnicoNaoRecalculaAtletaDeOutroTenant() throws Exception {
        mockMvc.perform(post("/api/v1/atletas/{id}/recalcular-metricas", atletaBId)
                        .with(jwtDe(tecnicoA, tenantAId, "TECNICO")))
                .andExpect(status().isForbidden());

        assertThat(metricasDiariasRepository.findByAtletaIdAndData(atletaBId, DIA_MARCADOR))
                .as("recálculo negado não pode apagar/reconstruir métrica de outro tenant")
                .isPresent()
                .get()
                .extracting(MetricasDiarias::getTss)
                .isEqualTo(42);
    }

    @Test
    @DisplayName("ADMIN mantém a operação no próprio tenant → 204")
    void adminRecalculaAtletaDoProprioTenant() throws Exception {
        mockMvc.perform(post("/api/v1/atletas/{id}/recalcular-metricas", atletaAId)
                        .with(jwtDe(adminA, tenantAId, "ADMIN")))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("ADMIN não atravessa a fronteira de tenant por esta rota → 403")
    void adminNaoRecalculaAtletaDeOutroTenant() throws Exception {
        // Política: /api/v1/** é tenant-scoped e exige tenant no JWT (JwtTenantFilter). A superfície
        // cross-tenant legítima do operador é /api/admin/**, tenant-less por design (ADR de tenancy).
        mockMvc.perform(post("/api/v1/atletas/{id}/recalcular-metricas", atletaBId)
                        .with(jwtDe(adminA, tenantAId, "ADMIN")))
                .andExpect(status().isForbidden());

        assertThat(metricasDiariasRepository.findByAtletaIdAndData(atletaBId, DIA_MARCADOR))
                .isPresent();
    }

    @Test
    @DisplayName("ATLETA não executa a operação → 403")
    void atletaNaoExecutaRecalculo() throws Exception {
        UUID atletaSubject = UUID.randomUUID();
        criarUsuario(atletaSubject, assessoriaDe(tenantAId), UserRole.ATLETA);

        mockMvc.perform(post("/api/v1/atletas/{id}/recalcular-metricas", atletaAId)
                        .with(jwtDe(atletaSubject, tenantAId, "ATLETA")))
                .andExpect(status().isForbidden());
    }

    private Assessoria assessoriaDe(UUID id) {
        return assessoriaRepository.findById(id).orElseThrow();
    }

    private Assessoria novaAssessoria(String sufixo) {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria " + sufixo);
        assessoria.setDominio("assessoria-" + sufixo.toLowerCase() + "-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        return assessoriaRepository.save(assessoria);
    }

    private Atleta atletaDe(String nome, Assessoria assessoria) {
        Atleta atleta = new Atleta();
        atleta.setNome(nome);
        atleta.setEmail("atleta-" + UUID.randomUUID() + "@menthoros.test");
        atleta.setObjetivo("Correr 10km");
        atleta.setNivelExperiencia(NivelExperiencia.INICIANTE);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private Usuario criarUsuario(UUID subject, Assessoria assessoria, UserRole role) {
        Usuario usuario = Usuario.builder()
                .id(subject)
                .keycloakId(subject.toString())
                .assessoria(assessoria)
                .email(subject + "@menthoros.test")
                .nome("Usuario " + subject)
                .role(role)
                .ativo(true)
                .build();
        return usuarioRepository.save(usuario);
    }

    private RequestPostProcessor jwtDe(UUID subject, UUID tenantId, String papel) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_" + papel))
                .jwt(j -> j.subject(subject.toString()).claim("tenant_id", tenantId.toString()));
    }
}
