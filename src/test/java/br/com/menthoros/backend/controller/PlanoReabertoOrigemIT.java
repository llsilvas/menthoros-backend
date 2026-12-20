package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.services.plano.ProvaNoPlanoService;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.Usuario;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.enums.UserRole;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.UsuarioRepository;
import br.com.menthoros.backend.services.PlanoReviewService;
import br.com.menthoros.backend.services.TreinoPlanejadoService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * add-reopened-plan-derived-views contra Postgres real, com recarga do banco entre as etapas: a origem do
 * treino movido sobrevive à remoção do treino pela prova (D1, N7c'') e a distância só nas etapas fecha o
 * volume na edição e na aprovação (D1, D2).
 */
@AutoConfigureMockMvc
@DisplayName("Plano reaberto — origem do treino movido e distância efetiva")
class PlanoReabertoOrigemIT extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;
    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private ProvaRepository provaRepository;
    @Autowired private PlanoReviewService reviewService;
    @Autowired private TreinoPlanejadoService treinoService;
    @Autowired private ProvaNoPlanoService provaNoPlanoService;
    @Autowired private AtletaHojeResolver hojeResolver;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID tenantId;
    private Atleta atleta;
    private UUID subAtleta;
    private LocalDate hoje;

    @BeforeEach
    void setUp() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Origem Revisao");
        assessoria.setDominio("origem-revisao-" + UUID.randomUUID());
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
        atleta = atletaRepository.save(novo);
        hoje = hojeResolver.hojeDe(atleta);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("N7c'': A movido para B e substituído pela prova em B, prova removida: o dia A continua em revisão até a aprovação")
    void origemSobreviveARemocaoPelaProva() throws Exception {
        PlanoSemanal plano = salvarPlano(treinoComDistancia(hoje, "8.000"));
        UUID planoId = plano.getId();
        UUID treinoId = plano.getTreinosPlanejados().getFirst().getId();
        LocalDate dataB = hoje.plusDays(1);

        comoTreinador(() -> reviewService.reabrirRevisao(
                planoSemanalRepository.findById(planoId).orElseThrow(), MotivoReaberturaRevisao.PROVA_INSERIDA, tenantId));
        comoTreinador(() -> treinoService.editarTreino(planoId, treinoId, patchData(dataB)));
        assertThat(diasEmRevisaoDoAtleta()).containsExactly(hoje.toString(), dataB.toString());

        Prova prova = provaRepository.save(prova(dataB));
        comoTreinador(() -> emTransacao(() -> provaNoPlanoService.aplicarProvaEmSemanaExistente(prova)));
        assertThat(treinoPlanejadoRepository.findById(treinoId)).isEmpty();
        assertThat(diasEmRevisaoDoAtleta()).containsExactly(hoje.toString());

        comoTreinador(() -> emTransacao(() -> provaNoPlanoService.removerProvaDeSemanaExistente(prova, dataB)));
        assertThat(diasEmRevisaoDoAtleta()).containsExactly(hoje.toString());
        assertThat(planoSemanalRepository.findById(planoId).orElseThrow().getDiasOrigemRevisao())
                .isEqualTo(hoje.toString());

        comoTreinador(() -> reviewService.aprovarPlano(planoId, tenantId));
        assertThat(diasEmRevisaoDoAtleta()).isEmpty();
        assertThat(planoSemanalRepository.findById(planoId).orElseThrow().getDiasOrigemRevisao()).isNull();
    }

    @Test
    @DisplayName("D1, D2: treino com distância só nas etapas — editar a distância e aprovar mantém o volume do banco coerente")
    void distanciaSoNasEtapasFechaOVolume() {
        TreinoPlanejado treino = treinoComDistancia(hoje, null);
        treino.setEtapas(new ArrayList<>(List.of(etapa(treino, 1, "4.000"), etapa(treino, 2, "6.000"))));
        PlanoSemanal plano = salvarPlano(treino);
        UUID planoId = plano.getId();
        UUID treinoId = plano.getTreinosPlanejados().getFirst().getId();
        assertThat(planoSemanalRepository.findById(planoId).orElseThrow().getVolumePlanejadoKm()).isEqualByComparingTo("10");

        comoTreinador(() -> reviewService.reabrirRevisao(
                planoSemanalRepository.findById(planoId).orElseThrow(), MotivoReaberturaRevisao.PROVA_INSERIDA, tenantId));
        comoTreinador(() -> treinoService.editarTreino(planoId, treinoId, patchDistancia("12.000")));

        PlanoSemanal editado = planoSemanalRepository.findById(planoId).orElseThrow();
        assertThat(editado.getVolumePlanejadoKm()).isEqualByComparingTo("12");
        comoTreinador(() -> reviewService.aprovarPlano(planoId, tenantId));
        assertThat(planoSemanalRepository.findById(planoId).orElseThrow().getVolumePlanejadoKm()).isEqualByComparingTo("12");
    }

    // ---- helpers ----

    private List<String> diasEmRevisaoDoAtleta() throws Exception {
        String json = mockMvc.perform(get("/api/v1/planos/{id}", atleta.getId()).with(jwtAtleta()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> dias = new ArrayList<>();
        new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).path("diasEmRevisao")
                .forEach(n -> dias.add(n.asText()));
        return dias;
    }

    private TreinoPlanejadoPatchDto patchData(LocalDate data) {
        return new TreinoPlanejadoPatchDto(null, null, null, null, null, null, null, null, null, null, data);
    }

    private TreinoPlanejadoPatchDto patchDistancia(String km) {
        return new TreinoPlanejadoPatchDto(null, null, new BigDecimal(km), null, null, null, null, null, null, null);
    }

    private Prova prova(LocalDate data) {
        Prova prova = Prova.builder()
                .nomeProva("Prova da origem")
                .dataProva(data)
                .distancia(DistanciaProva.KM_10)
                .tipoProva(TipoProva.CORRIDA_RUA)
                .statusProva(ProvaStatus.PLANEJADA)
                .provaAlvo(false)
                .foiRealizada(false)
                .build();
        prova.setAtleta(atleta);
        prova.setAssessoria(atleta.getAssessoria());
        return prova;
    }

    private EtapaTreino etapa(TreinoPlanejado treino, int ordem, String km) {
        EtapaTreino etapa = new EtapaTreino();
        etapa.setTreinoPlanejado(treino);
        etapa.setOrdem(ordem);
        etapa.setTipoEtapa("PRINCIPAL");
        etapa.setDistanciaKm(new BigDecimal(km));
        return etapa;
    }

    private TreinoPlanejado treinoComDistancia(LocalDate data, String km) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setAtleta(atleta);
        treino.setTenantId(tenantId);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setDataTreino(data);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDescricao("treino-aprovado");
        treino.setDuracaoMin(Duration.ofMinutes(40));
        treino.setDistanciaKm(km == null ? null : new BigDecimal(km));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        return treino;
    }

    private PlanoSemanal salvarPlano(TreinoPlanejado treino) {
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(atleta);
        meta.setAssessoria(atleta.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(hoje.minusDays(3));
        plano.setSemanaFim(hoje.plusDays(3));
        plano.setVolumePlanejadoKm(new BigDecimal("10.000"));
        plano.setVolumeAlvoKm(new BigDecimal("10.000"));
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(PlanoReviewStatus.APROVADO);
        treino.setPlanoSemanal(plano);
        plano.setTreinosPlanejados(new ArrayList<>(List.of(treino)));
        return planoSemanalRepository.save(plano);
    }

    private void emTransacao(Runnable acao) {
        new TransactionTemplate(transactionManager).executeWithoutResult(s -> acao.run());
    }

    private void comoTreinador(Runnable acao) {
        Jwt jwt = Jwt.withTokenValue("token-it").header("alg", "none").subject("coach-it")
                .claim("tenant_id", tenantId.toString()).build();
        try {
            TenantContext.setTenantId(tenantId);
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
            acao.run();
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }
    }

    private RequestPostProcessor jwtAtleta() {
        return jwt()
                .authorities(new SimpleGrantedAuthority("ROLE_ATLETA"))
                .jwt(j -> j.subject(subAtleta.toString()).claim("tenant_id", tenantId.toString()));
    }
}
