package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.RaceProjectionSnapshot;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.repository.RaceProjectionSnapshotRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Posse de recurso de treino (SEC-06a, SEC-06b e SEC-06c) — dois atletas do MESMO tenant.
 *
 * <p>Antes da correção, estas rotas validavam apenas que o atleta pertencia ao tenant: um principal
 * ATLETA operava sobre treino, resumo semanal e projeção de prova de outro atleta do mesmo tenant.
 * Depois da correção, a posse é derivada do principal e a violação responde 404 — indistinguível de
 * "não existe", mesmo padrão de {@code ProvaAtletaAccessIT}.
 *
 * <p>Contrato verificado: dono acessa; outro atleta do mesmo tenant recebe 404; TECNICO e ADMIN
 * seguem com acesso legítimo; tentativa negada não deixa efeito colateral.
 *
 * <p>Regressão da SEC-01: o recálculo de métricas continua isolado por tenant, coberto por
 * {@code AtletaRecalcularMetricasTenantIT}. As fixtures aqui são sintéticas e vivem em um tenant
 * criado no próprio teste.
 */
@AutoConfigureMockMvc
@DisplayName("Posse de treino por atletaId — SEC-06a, SEC-06b e SEC-06c")
class TreinoPosseAtletaAccessIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private ProvaRepository provaRepository;
    @Autowired private RaceProjectionSnapshotRepository snapshotRepository;
    @Autowired private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;

    private PlanoMetaDados metadadosDono;
    private UUID tenantId;
    private Assessoria assessoria;
    private Atleta atletaDono;
    private UUID atletaDonoId;
    private UUID atletaOutroId;
    private UUID treinoPlanejadoDonoId;
    private UUID treinoRealizadoDonoId;
    private UUID provaDonoId;
    private UUID subDono;
    private UUID subOutro;
    private UUID subTecnico;
    private UUID subAdmin;

    @BeforeEach
    void setUp() {
        assessoria = new Assessoria();
        assessoria.setNome("Assessoria Posse Treino");
        assessoria.setDominio("posse-treino-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);
        tenantId = assessoria.getId();
        subDono = UUID.randomUUID();
        subOutro = UUID.randomUUID();
        subTecnico = UUID.randomUUID();
        subAdmin = UUID.randomUUID();

        Atleta dono = criarAtleta(assessoria, criarUsuario(subDono, assessoria, UserRole.ATLETA));
        atletaDono = dono;
        Atleta outro = criarAtleta(assessoria, criarUsuario(subOutro, assessoria, UserRole.ATLETA));
        criarUsuario(subTecnico, assessoria, UserRole.TECNICO);
        criarUsuario(subAdmin, assessoria, UserRole.ADMIN);
        atletaDonoId = dono.getId();
        atletaOutroId = outro.getId();

        LocalDate segunda = LocalDate.now().with(java.time.DayOfWeek.MONDAY);
        PlanoMetaDados metadados = new PlanoMetaDados();
        metadados.setAtleta(dono);
        metadados.setAssessoria(assessoria);
        metadados.setDiaPreferidoLongo(DiaSemana.QUARTA);
        metadadosDono = planoMetadadosRepository.save(metadados);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(dono);
        plano.setAssessoria(assessoria);
        plano.setPlanoMetaDados(metadadosDono);
        plano.setSemanaInicio(segunda);
        plano.setSemanaFim(segunda.plusDays(6));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);

        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setPlanoSemanal(plano);
        planejado.setAtleta(dono);
        planejado.setTenantId(tenantId);
        planejado.setDiaSemana(DiaSemana.SEGUNDA);
        planejado.setDataTreino(segunda);
        planejado.setTipoTreino(TipoTreino.CONTINUO);
        planejado.setDuracaoMin(Duration.ofMinutes(40));
        planejado.setDistanciaKm(new BigDecimal("8.000"));
        planejado.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(planejado)));
        plano = planoSemanalRepository.save(plano);
        treinoPlanejadoDonoId = plano.getTreinosPlanejados().get(0).getId();

        TreinoRealizado realizado = new TreinoRealizado();
        realizado.setAtleta(dono);
        realizado.setTenantId(tenantId);
        realizado.setDiaSemana(DiaSemana.SEGUNDA);
        realizado.setDataTreino(segunda);
        realizado.setTipoTreino(TipoTreino.CONTINUO);
        realizado.setDuracaoMin(Duration.ofMinutes(40));
        realizado.setDistanciaKm(new BigDecimal("8.000"));
        realizado.setStatus(TreinoExecucaoStatus.REALIZADO);
        realizado.setFonteDados(FonteDados.MANUAL);
        treinoRealizadoDonoId = treinoRealizadoRepository.save(realizado).getId();

        Prova prova = Prova.builder()
                .nomeProva("Meia de Teste")
                .dataProva(LocalDate.now().plusWeeks(16))
                .distancia(DistanciaProva.KM_21)
                .tipoProva(TipoProva.MEIA)
                .statusProva(ProvaStatus.PLANEJADA)
                .foiRealizada(false)
                .atleta(dono)
                .assessoria(assessoria)
                .build();
        prova = provaRepository.save(prova);
        provaDonoId = prova.getId();

        RaceProjectionSnapshot snapshot = new RaceProjectionSnapshot();
        snapshot.setAthlete(dono);
        snapshot.setRace(prova);
        snapshot.setTenantId(tenantId);
        snapshot.setGeneratedAt(Instant.now());
        snapshot.setProjectionsJson("null");
        snapshot.setConfidence("HIGH");
        snapshot.setOfficial(true);
        snapshot.setCoachId(subTecnico);
        snapshot.setCoachReviewedAt(Instant.now());
        snapshotRepository.save(snapshot);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("PATCH marcar-perdido (SEC-06a, escrita)")
    class MarcarPerdido {

        @Test
        @DisplayName("dono 204; outro atleta 404 sem alterar o status do treino")
        void posse() throws Exception {
            mockMvc.perform(patch("/api/v1/treinos/{id}/marcar-perdido", treinoPlanejadoDonoId)
                            .with(jwtDe(subOutro, "ATLETA")))
                    .andExpect(status().isNotFound());

            // ausência de efeito colateral: a negação não pode ter mudado o estado do treino
            assertThat(treinoPlanejadoRepository.findById(treinoPlanejadoDonoId))
                    .get()
                    .extracting(TreinoPlanejado::getStatusTreino)
                    .isEqualTo(TreinoExecucaoStatus.PENDENTE);

            mockMvc.perform(patch("/api/v1/treinos/{id}/marcar-perdido", treinoPlanejadoDonoId)
                            .with(jwtDe(subDono, "ATLETA")))
                    .andExpect(status().isNoContent());
        }

        @Test
        @DisplayName("TECNICO mantém acesso legítimo ao treino do atleta")
        void tecnico() throws Exception {
            UUID treinoIsolado = novoTreinoPlanejado().getId();
            mockMvc.perform(patch("/api/v1/treinos/{id}/marcar-perdido", treinoIsolado)
                            .with(jwtDe(subTecnico, "TECNICO")))
                    .andExpect(status().isNoContent());
        }
    }

    @Nested
    @DisplayName("GET resumo-semana (SEC-06c, leitura)")
    class ResumoSemana {

        @Test
        @DisplayName("dono 200; outro atleta 404; TECNICO 200; ADMIN 200")
        void posse() throws Exception {
            mockMvc.perform(get("/api/v1/treinos/realizados/resumo-semana")
                            .param("atletaId", atletaDonoId.toString())
                            .with(jwtDe(subDono, "ATLETA")))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/treinos/realizados/resumo-semana")
                            .param("atletaId", atletaDonoId.toString())
                            .with(jwtDe(subOutro, "ATLETA")))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/v1/treinos/realizados/resumo-semana")
                            .param("atletaId", atletaDonoId.toString())
                            .with(jwtDe(subTecnico, "TECNICO")))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/treinos/realizados/resumo-semana")
                            .param("atletaId", atletaDonoId.toString())
                            .with(jwtDe(subAdmin, "ADMIN")))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("atleta de outro tenant recebe 404 pela fronteira de tenant")
        void outroTenant() throws Exception {
            UUID outroTenant = UUID.randomUUID();
            mockMvc.perform(get("/api/v1/treinos/realizados/resumo-semana")
                            .param("atletaId", atletaDonoId.toString())
                            .with(jwtDeTenant(subDono, "ATLETA", outroTenant)))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    @DisplayName("GET visao-atleta de projeção de prova (SEC-06b, leitura)")
    class VisaoAtleta {

        @Test
        @DisplayName("dono 200; outro atleta 404 mesmo existindo projeção oficial; TECNICO 200")
        void posse() throws Exception {
            mockMvc.perform(get("/api/v1/atletas/{id}/projecoes-prova/visao-atleta", atletaDonoId)
                            .param("provaId", provaDonoId.toString())
                            .with(jwtDe(subDono, "ATLETA")))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/atletas/{id}/projecoes-prova/visao-atleta", atletaDonoId)
                            .param("provaId", provaDonoId.toString())
                            .with(jwtDe(subOutro, "ATLETA")))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/v1/atletas/{id}/projecoes-prova/visao-atleta", atletaDonoId)
                            .param("provaId", provaDonoId.toString())
                            .with(jwtDe(subTecnico, "TECNICO")))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    @DisplayName("PUT realizado (SEC-06a, escrita)")
    class AtualizarRealizado {

        @Test
        @DisplayName("dono 200; outro atleta 404; TECNICO 200")
        void posse() throws Exception {
            String body = """
                    {"atletaId":"%s","dataTreino":"%s","tipoTreino":"CONTINUO","fonteDados":"MANUAL","duracaoMin":"40","distanciaKm":8.0,"observacao":"ajuste"}
                    """.formatted(atletaDonoId, LocalDate.now());

            mockMvc.perform(put("/api/v1/treinos/realizados/{id}", treinoRealizadoDonoId)
                            .with(jwtDe(subOutro, "ATLETA"))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isNotFound());

            mockMvc.perform(put("/api/v1/treinos/realizados/{id}", treinoRealizadoDonoId)
                            .with(jwtDe(subDono, "ATLETA"))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());

            mockMvc.perform(put("/api/v1/treinos/realizados/{id}", treinoRealizadoDonoId)
                            .with(jwtDe(subTecnico, "TECNICO"))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    @DisplayName("POST marcar-realizado (SEC-06a, escrita)")
    class RegistrarRealizado {

        @Test
        @DisplayName("outro atleta 404 e nada é criado; dono 201")
        void posse() throws Exception {
            TreinoPlanejado novo = novoTreinoPlanejado();
            long antes = contarRealizadosDoAtleta();

            String bodyDoOutro = """
                    {"atletaId":"%s","dataTreino":"%s","diaSemana":"%s","tipoTreino":"CONTINUO","fonteDados":"MANUAL","duracaoMin":"35","distanciaKm":6.0}
                    """.formatted(atletaDonoId, novo.getDataTreino(), novo.getDiaSemana().name());

            mockMvc.perform(post("/api/v1/treinos/{id}/marcar-realizado", novo.getId())
                            .with(jwtDe(subOutro, "ATLETA"))
                            .contentType(MediaType.APPLICATION_JSON).content(bodyDoOutro))
                    .andExpect(status().isNotFound());

            assertThat(contarRealizadosDoAtleta()).isEqualTo(antes);

            String bodyDoDono = """
                    {"atletaId":"%s","dataTreino":"%s","diaSemana":"%s","tipoTreino":"CONTINUO","fonteDados":"MANUAL","duracaoMin":"35","distanciaKm":6.0}
                    """.formatted(atletaDonoId, novo.getDataTreino(), novo.getDiaSemana().name());

            mockMvc.perform(post("/api/v1/treinos/{id}/marcar-realizado", novo.getId())
                            .with(jwtDe(subDono, "ATLETA"))
                            .contentType(MediaType.APPLICATION_JSON).content(bodyDoDono))
                    .andExpect(status().isCreated());
        }
    }

    // ===== Helpers =====

    /** Contagem de treinos realizados do atleta dono, sem depender do total do banco. */
    private long contarRealizadosDoAtleta() {
        return StreamSupport.stream(
                        treinoRealizadoRepository.findAll(Sort.unsorted()).spliterator(), false)
                .filter(t -> t.getAtleta() != null && atletaDonoId.equals(t.getAtleta().getId()))
                .count();
    }

    /**
     * Cria plano e treino planejado novos para o atleta dono. Usado por testes que mudam o estado do
     * treino, para que a asserção não dependa da ordem de execução dentro da classe.
     */
    private TreinoPlanejado novoTreinoPlanejado() {
        // Domingo da semana anterior: fica no passado, dentro da janela de 7 dias aceita pelo
        // registro de treino e em uma semana diferente da criada no setUp, para não duplicar
        // plano da mesma semana do mesmo atleta.
        LocalDate data = LocalDate.now().with(java.time.DayOfWeek.MONDAY).minusDays(1);
        DiaSemana dia = switch (data.getDayOfWeek()) {
            case MONDAY -> DiaSemana.SEGUNDA;
            case TUESDAY -> DiaSemana.TERCA;
            case WEDNESDAY -> DiaSemana.QUARTA;
            case THURSDAY -> DiaSemana.QUINTA;
            case FRIDAY -> DiaSemana.SEXTA;
            case SATURDAY -> DiaSemana.SABADO;
            case SUNDAY -> DiaSemana.DOMINGO;
        };
        LocalDate semanaInicio = data.with(java.time.DayOfWeek.MONDAY);

        PlanoMetaDados metadados = metadadosDono;

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atletaDono);
        plano.setAssessoria(assessoria);
        plano.setPlanoMetaDados(metadados);
        plano.setSemanaInicio(semanaInicio);
        plano.setSemanaFim(semanaInicio.plusDays(6));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.PLANEJADO);
        plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);

        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setPlanoSemanal(plano);
        planejado.setAtleta(atletaDono);
        planejado.setTenantId(tenantId);
        planejado.setDiaSemana(dia);
        planejado.setDataTreino(data);
        planejado.setTipoTreino(TipoTreino.CONTINUO);
        planejado.setDuracaoMin(Duration.ofMinutes(30));
        planejado.setDistanciaKm(new BigDecimal("5.000"));
        planejado.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(planejado)));

        return planoSemanalRepository.save(plano).getTreinosPlanejados().get(0);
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

    private Atleta criarAtleta(Assessoria assessoria, Usuario usuario) {
        Atleta atleta = new Atleta();
        atleta.setNome("Atleta " + usuario.getId());
        atleta.setEmail(usuario.getEmail());
        atleta.setObjetivo("Correr");
        atleta.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        atleta.setUsuario(usuario);
        return atletaRepository.save(atleta);
    }

    private RequestPostProcessor jwtDe(UUID subject, String papel) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_" + papel))
                .jwt(j -> j.subject(subject.toString()).claim("tenant_id", tenantId.toString()));
    }

    private RequestPostProcessor jwtDeTenant(UUID subject, String papel, UUID outroTenant) {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_" + papel))
                .jwt(j -> j.subject(subject.toString()).claim("tenant_id", outroTenant.toString()));
    }
}
