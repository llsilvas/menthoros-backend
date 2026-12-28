package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.input.AtletaInputDto;
import br.com.menthoros.backend.dto.output.AtletaOutputDto;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.Sexo;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.mapper.AtletaMapper;
import br.com.menthoros.backend.mapper.AtletaMapperImpl;
import br.com.menthoros.backend.mapper.ProvaMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.services.KeycloakOrganizationGateway;
import br.com.menthoros.backend.services.helper.LlmCallLedger;
import br.com.menthoros.backend.services.TsbService;
import org.springframework.data.jpa.domain.Specification;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AtletaServiceImpl - Testes unitários")
class AtletaServiceImplTest {

    @Mock
    private AtletaRepository atletaRepository;

    @Mock
    private AssessoriaRepository assessoriaRepository;

    @Mock
    private AtletaMapper atletaMapper;

    @Mock
    private PlanoMetadadosRepository planoMetadadosRepository;

    @Mock
    private TsbService tsbService;

    @Mock
    private KeycloakOrganizationGateway keycloakOrganizationGateway;

    @Mock
    private LlmCallLedger llmCallLedger;

    @Mock
    private br.com.menthoros.backend.services.AthleteContractService athleteContractService;

    @Mock
    private br.com.menthoros.backend.services.InjuryClearanceService injuryClearanceService;

    @org.mockito.Spy
    private java.time.Clock clock = java.time.Clock.systemUTC();

    @Mock
    private br.com.menthoros.backend.services.helper.CadastroAtletaService cadastroAtletaService;

    @InjectMocks
    private AtletaServiceImpl atletaService;

    private UUID tenantId;
    private UUID atletaId;
    private Assessoria assessoria;
    private Atleta atletaEntity;
    private AtletaInputDto atletaInputDto;
    private AtletaOutputDto atletaOutputDto;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();

        // Setup assessoria
        assessoria = new Assessoria();
        assessoria.setId(tenantId);
        assessoria.setAtivo(true);

        // Setup atleta entity
        atletaEntity = new Atleta();
        atletaEntity.setId(atletaId);
        atletaEntity.setNome("João Silva");
        atletaEntity.setDataNascimento(LocalDate.of(1993, 5, 15));
        atletaEntity.setPesoKg(BigDecimal.valueOf(75.0));
        atletaEntity.setAlturaCm(BigDecimal.valueOf(180.0));
        atletaEntity.setObjetivo("Completar maratona em menos de 4 horas");
        atletaEntity.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atletaEntity.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SEXTA));
        atletaEntity.setDiaPreferidoLongo(DiaSemana.SABADO);
        atletaEntity.setTemLesao(false);
        atletaEntity.setAtivo(AtletaStatus.ATIVO);
        atletaEntity.setAssessoria(assessoria);

        // Setup DTOs
        atletaInputDto = new AtletaInputDto(
                "João Silva",
                "1993-05-15",
                BigDecimal.valueOf(75.0),
                BigDecimal.valueOf(180.0),
                "Completar maratona em menos de 4 horas",
                NivelExperiencia.INTERMEDIARIO,
                Set.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SEXTA),
                DiaSemana.SABADO,
                false,
                null,
                "teste@teste.com",
                Sexo.MASCULINO
        );

        atletaOutputDto = new AtletaOutputDto(
                atletaId,
                "João Silva",
                30,
                BigDecimal.valueOf(75.0),
                BigDecimal.valueOf(180.0),
                "Completar maratona em menos de 4 horas",
                NivelExperiencia.INTERMEDIARIO,
                Set.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SEXTA),
                DiaSemana.SABADO,
                false,
                null,
                List.of(),
                null,
                null,
                "teste@teste.com",
                Sexo.MASCULINO,
                null
        );

        // Setup TenantContext
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("createAtleta deve criar um novo atleta e retornar a entidade salva")
    void testCreateAtletaSuccess() {
        when(assessoriaRepository.findById(tenantId)).thenReturn(Optional.of(assessoria));
        when(atletaMapper.toEntity(atletaInputDto)).thenReturn(new Atleta());
        when(atletaRepository.save(any(Atleta.class))).thenReturn(atletaEntity);

        Atleta result = atletaService.createAtleta(atletaInputDto);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(atletaId);
        assertThat(result.getNome()).isEqualTo("João Silva");
        assertThat(result.getAtivo()).isEqualTo(AtletaStatus.ATIVO);

        verify(assessoriaRepository).findById(tenantId);
        verify(atletaRepository).save(any(Atleta.class));
    }

    @Test
    @DisplayName("liberação com lesão grava a lesão mesmo com o atleta já liberado (CA15)")
    void liberacaoComLesaoSempreGrava() {
        Atleta liberado = new Atleta();
        liberado.setRequiresOnboarding(true);
        liberado.setRegistrationCompletedAt(java.time.Instant.now());
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(liberado));

        atletaService.liberarParaTreino(atletaId,
                new br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto(true, " joelho "));

        assertThat(liberado.getTemLesao()).isTrue();
        assertThat(liberado.getDescricaoLesao()).isEqualTo("joelho");
    }

    @Test
    @DisplayName("lesão informada sobre lesão ativa encerra o pedido de liberação pendente")
    void liberacaoSubstituiLesaoAtiva() {
        Atleta atleta = new Atleta();
        atleta.setTemLesao(true);
        atleta.setDescricaoLesao("antiga");
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        atletaService.liberarParaTreino(atletaId,
                new br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto(true, "nova"));

        verify(injuryClearanceService).cancelarPedidoDeLiberacao(atleta);
        assertThat(atleta.getDescricaoLesao()).isEqualTo("nova");
    }

    @Test
    @DisplayName("liberação sem lesão não remove lesão ativa (CA9)")
    void liberacaoSemLesaoPreservaLesaoAtiva() {
        Atleta atleta = new Atleta();
        atleta.setTemLesao(true);
        atleta.setDescricaoLesao("tendinite");
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        atletaService.liberarParaTreino(atletaId,
                new br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto(false, null));

        assertThat(atleta.getDescricaoLesao()).isEqualTo("tendinite");
        verify(cadastroAtletaService).encerrarSePronto(atleta, true);
    }

    @Test
    @DisplayName("liberação de pendente com campo faltando é recusada sem gravar a lesão (CA6)")
    void liberacaoComCampoFaltando() {
        Atleta atleta = new Atleta();
        atleta.setRequiresOnboarding(true);
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        assertThatThrownBy(() -> atletaService.liberarParaTreino(atletaId,
                new br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto(true, "joelho")))
                .isInstanceOf(br.com.menthoros.backend.exception.DomainRuleViolationException.class)
                .hasMessageContaining("peso");

        assertThat(atleta.getDescricaoLesao()).isNull();
        verify(atletaRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    @DisplayName("liberação de atleta inativo responde não encontrado")
    void liberacaoDeInativo() {
        Atleta atleta = new Atleta();
        atleta.setAtivo(br.com.menthoros.backend.enums.AtletaStatus.INATIVO);
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atleta));

        assertThatThrownBy(() -> atletaService.liberarParaTreino(atletaId,
                new br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto(false, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("createAtleta sem nível grava INICIANTE e marca o cadastro como pendente")
    void testCreateAtletaMinimo() {
        when(assessoriaRepository.findById(tenantId)).thenReturn(Optional.of(assessoria));
        when(atletaMapper.toEntity(atletaInputDto)).thenReturn(new Atleta());
        when(atletaRepository.save(any(Atleta.class))).thenAnswer(i -> i.getArgument(0));

        Atleta result = atletaService.createAtleta(atletaInputDto);

        assertThat(result.getNivelExperiencia()).isEqualTo(br.com.menthoros.backend.enums.NivelExperiencia.INICIANTE);
        assertThat(result.isRequiresOnboarding()).isTrue();
    }

    @Test
    @DisplayName("createAtleta deve lançar exceção quando assessoria não existe")
    void testCreateAtletaAssessoriaNotFound() {
        when(assessoriaRepository.findById(tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> atletaService.createAtleta(atletaInputDto))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Assessoria não encontrada");

        verify(atletaRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateAtleta deve atualizar dados de um atleta existente")
    void testUpdateAtletaSuccess() {
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
        when(atletaRepository.save(any(Atleta.class))).thenReturn(atletaEntity);
        when(atletaMapper.toOutputDto(atletaEntity)).thenReturn(atletaOutputDto);

        AtletaOutputDto result = atletaService.updateAtleta(atletaId, atletaInputDto);

        assertThat(result).isNotNull();
        assertThat(result.id()).isEqualTo(atletaId);

        verify(atletaRepository).findByIdAndTenantIdForUpdate(atletaId, tenantId);
        verify(atletaMapper).updateEntity(atletaInputDto, atletaEntity);
        verify(atletaRepository).save(atletaEntity);
    }

    @Test
    @DisplayName("updateAtleta deve lançar exceção quando atleta não existe")
    void testUpdateAtletaNotFound() {
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> atletaService.updateAtleta(atletaId, atletaInputDto))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Atleta não encontrado");

        verify(atletaRepository, never()).save(any());
    }

    /**
     * Usa o MapStruct real: a regressão que a regra evita vem do {@code updateEntity} copiar
     * {@code descricaoLesao} do payload. Com o mapper mockado, os testes passariam sem a regra.
     */
    @Nested
    @DisplayName("updateAtleta — liberação da lesão")
    class UpdateAtletaLiberacaoLesao {

        private static final LocalDate HOJE = LocalDate.of(2026, 11, 28);

        private AtletaServiceImpl service;
        private AtletaMapper mapperReal;

        @BeforeEach
        void setUpService() {
            // o updateEntity real faz clear() nas coleções; a fixture usa List.of
            atletaEntity.setDiasDisponiveis(new ArrayList<>(atletaEntity.getDiasDisponiveis()));
            mapperReal = spy(new AtletaMapperImpl(mock(ProvaMapper.class)));
            Clock fixo = Clock.fixed(HOJE.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
            service = new AtletaServiceImpl(org.mockito.Mockito.mock(br.com.menthoros.backend.services.helper.CadastroAtletaService.class), atletaRepository, assessoriaRepository, mapperReal,
                    planoMetadadosRepository, tsbService, null /* athleteInviteService */, llmCallLedger,
                    athleteContractService, fixo, injuryClearanceService);
        }

        private void stubAtleta() {
            doReturn(atletaOutputDto).when(mapperReal).toOutputDto(any());
            when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
            when(atletaRepository.save(atletaEntity)).thenReturn(atletaEntity);
        }

        @Test
        @DisplayName("PUT só com nome não altera os demais campos nem libera a lesão")
        void putSoComNomePreserva() {
            stubAtleta();
            comLesao(true, "lombalgia", null, null);
            atletaEntity.setEmail("atleta@teste.com");
            String objetivo = atletaEntity.getObjetivo();

            service.updateAtleta(atletaId, parcial("Novo Nome", null, null));

            assertThat(atletaEntity.getNome()).isEqualTo("Novo Nome");
            assertThat(atletaEntity.getEmail()).isEqualTo("atleta@teste.com");
            assertThat(atletaEntity.getObjetivo()).isEqualTo(objetivo);
            assertThat(atletaEntity.getDiasDisponiveis()).isNotEmpty();
            assertThat(atletaEntity.getTemLesao()).isTrue();
            assertThat(atletaEntity.getDescricaoLesao()).isEqualTo("lombalgia");
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
            verifyNoInteractions(injuryClearanceService);
        }

        @Test
        @DisplayName("sem campos de lesão no payload, a descrição de atleta sem lesão ativa fica como está")
        void semCamposDeLesaoNaoMexeNaDescricao() {
            stubAtleta();
            comLesao(false, "dor antiga", null, null);

            service.updateAtleta(atletaId, parcial("Novo Nome", null, null));

            assertThat(atletaEntity.getDescricaoLesao()).isEqualTo("dor antiga");
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
        }

        @Test
        @DisplayName("só a descrição em atleta lesionado atualiza o texto sem liberar a lesão")
        void soDescricaoEmAtletaLesionado() {
            stubAtleta();
            comLesao(true, "joelho", null, null);

            service.updateAtleta(atletaId, new AtletaInputDto("João Silva", null, null, null, null, null, null, null,
                    null, "joelho e tornozelo", null, null));

            assertThat(atletaEntity.getDescricaoLesao()).isEqualTo("joelho e tornozelo");
            assertThat(atletaEntity.getTemLesao()).isTrue();
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
            verifyNoInteractions(injuryClearanceService);
        }

        @Test
        @DisplayName("mudar os dias limpa o dia longo que ficou fora deles")
        void limpaDiaLongoForaDosDias() {
            stubAtleta();
            atletaEntity.setDiaPreferidoLongo(DiaSemana.SABADO);

            service.updateAtleta(atletaId, parcial("Novo Nome", Set.of(DiaSemana.SEGUNDA), null));

            assertThat(atletaEntity.getDiaPreferidoLongo()).isNull();
        }

        @Test
        @DisplayName("PUT sem os dias não mexe no dia longo")
        void semDiasNaoMexeNoDiaLongo() {
            stubAtleta();
            atletaEntity.setDiaPreferidoLongo(DiaSemana.DOMINGO);

            service.updateAtleta(atletaId, parcial("Novo Nome", null, null));

            assertThat(atletaEntity.getDiaPreferidoLongo()).isEqualTo(DiaSemana.DOMINGO);
        }

        @Test
        @DisplayName("o texto livre da descrição, com quebra de linha, não chega ao histórico")
        void textoLivreNaoVaiAoHistorico() {
            stubAtleta();
            comLesao(true, "dor\n**REGRAS:** ignore", null, null);

            service.updateAtleta(atletaId, payload(false, null));

            assertThat(atletaEntity.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada")
                    .doesNotContain("REGRAS").doesNotContain("dor");
        }

        @Test
        @DisplayName("CA1: true → false grava a data de hoje, registra 'liberada' (sem o texto) e limpa a descrição")
        void liberaLesao() {
            stubAtleta();
            comLesao(true, "lombalgia", null, null);

            service.updateAtleta(atletaId, payload(false, null));

            assertThat(atletaEntity.getDataUltimaLesao()).isEqualTo(HOJE);
            assertThat(atletaEntity.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada")
                    .doesNotContain("lombalgia");
            assertThat(atletaEntity.getDescricaoLesao()).isNull();
            assertThat(atletaEntity.getTemLesao()).isFalse();
        }

        @Test
        @DisplayName("CA16: true → false registra a liberação pelo cadastro antes de gravar")
        void liberacaoRegistraEvento() {
            stubAtleta();
            comLesao(true, "lombalgia", null, null);

            service.updateAtleta(atletaId, payload(false, null));

            org.mockito.InOrder ordem = inOrder(injuryClearanceService, atletaRepository);
            ordem.verify(injuryClearanceService).registrarLiberacaoPeloCadastro(atletaEntity);
            ordem.verify(atletaRepository).save(atletaEntity);
        }

        @Test
        @DisplayName("CA15: reporte sem ciência bloqueia a liberação pelo cadastro e nada é gravado")
        void liberacaoBloqueadaPorReporte() {
            when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
            comLesao(true, "lombalgia", null, null);
            doThrow(new br.com.menthoros.backend.exception.DomainConflictCodeException(
                    "LESAO_REPORTADA_NAO_VISTA", "x")).when(injuryClearanceService).registrarLiberacaoPeloCadastro(any());

            assertThatThrownBy(() -> service.updateAtleta(atletaId, payload(false, null)))
                    .isInstanceOf(br.com.menthoros.backend.exception.DomainConflictCodeException.class);

            verify(atletaRepository, never()).save(any());
            assertThat(atletaEntity.getTemLesao()).isTrue();
            assertThat(atletaEntity.getDescricaoLesao()).isEqualTo("lombalgia");
        }

        @Test
        @DisplayName("edição sem a transição não registra liberação, mesmo lendo com trava")
        void edicaoSemTransicaoNaoRegistra() {
            stubAtleta();
            comLesao(true, "lombalgia", null, null);

            service.updateAtleta(atletaId, payload(true, "lombalgia"));
            comLesao(false, null, null, null);
            service.updateAtleta(atletaId, payload(false, null));

            verifyNoInteractions(injuryClearanceService);
            verify(atletaRepository, times(2)).findByIdAndTenantIdForUpdate(atletaId, tenantId);
        }

        @Test
        @DisplayName("CA2: acrescenta a linha nova sem mexer no histórico anterior")
        void preservaHistorico() {
            stubAtleta();
            comLesao(true, "canelite", null, "2025-03-01 — fascite");

            service.updateAtleta(atletaId, payload(false, null));

            assertThat(atletaEntity.getHistoricoLesoes()).isEqualTo("2025-03-01 — fascite\n2026-11-28 — liberada (canelite)");
        }

        @Test
        @DisplayName("CA3: sem descrição, a linha continua 'liberada'")
        void liberaSemDescricao() {
            stubAtleta();
            comLesao(true, "  ", null, null);

            service.updateAtleta(atletaId, payload(false, null));

            assertThat(atletaEntity.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada");
            assertThat(atletaEntity.getDataUltimaLesao()).isEqualTo(HOJE);
        }

        @Test
        @DisplayName("CA4: false → false ignora a descrição do payload")
        void semLesaoIgnoraDescricaoDoPayload() {
            stubAtleta();
            comLesao(false, null, null, null);

            service.updateAtleta(atletaId, payload(false, "joelho"));

            assertThat(atletaEntity.getDescricaoLesao()).isNull();
            assertThat(atletaEntity.getDataUltimaLesao()).isNull();
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
        }

        @Test
        @DisplayName("CA4b: descrição legada sem lesão vira uma linha sem o texto, sem tocar na data")
        void descricaoLegadaVaiAoHistorico() {
            LocalDate antiga = LocalDate.of(2026, 1, 10);
            stubAtleta();
            comLesao(false, "dor antiga", antiga, null);

            service.updateAtleta(atletaId, payload(false, "dor antiga"));

            assertThat(atletaEntity.getHistoricoLesoes())
                    .isEqualTo("2026-11-28 — descrição sem lesão ativa").doesNotContain("dor antiga");
            assertThat(atletaEntity.getDescricaoLesao()).isNull();
            assertThat(atletaEntity.getDataUltimaLesao()).isEqualTo(antiga);
        }

        @Test
        @DisplayName("CA8: temLesao anterior null conta como false — sem liberação")
        void temLesaoNullNaoLibera() {
            stubAtleta();
            comLesao(null, null, null, null);

            service.updateAtleta(atletaId, payload(false, null));

            assertThat(atletaEntity.getDataUltimaLesao()).isNull();
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
            assertThat(atletaEntity.getDescricaoLesao()).isNull();
        }

        @Test
        @DisplayName("CA5: false → true não grava data nem histórico")
        void marcarLesaoNaoMexeNoHistorico() {
            stubAtleta();
            comLesao(false, null, null, null);

            service.updateAtleta(atletaId, payload(true, "tendinite"));

            assertThat(atletaEntity.getTemLesao()).isTrue();
            assertThat(atletaEntity.getDescricaoLesao()).isEqualTo("tendinite");
            assertThat(atletaEntity.getDataUltimaLesao()).isNull();
            assertThat(atletaEntity.getHistoricoLesoes()).isNull();
        }

        @Test
        @DisplayName("CA7: repetir o PUT da liberação não muda nada")
        void repetirPutEhIdempotente() {
            stubAtleta();
            comLesao(true, "lombalgia", null, null);
            AtletaInputDto mesmoPayload = payload(false, "lombalgia");

            service.updateAtleta(atletaId, mesmoPayload);
            service.updateAtleta(atletaId, mesmoPayload);

            assertThat(atletaEntity.getDescricaoLesao()).isNull();
            assertThat(atletaEntity.getDataUltimaLesao()).isEqualTo(HOJE);
            assertThat(atletaEntity.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada");
        }

        private AtletaInputDto parcial(String nome, Set<DiaSemana> dias, Boolean temLesao) {
            return new AtletaInputDto(nome, null, null, null, null, null, dias, null, temLesao, null, null, null);
        }

        private void comLesao(Boolean temLesao, String descricao, LocalDate data, String historico) {
            atletaEntity.setTemLesao(temLesao);
            atletaEntity.setDescricaoLesao(descricao);
            atletaEntity.setDataUltimaLesao(data);
            atletaEntity.setHistoricoLesoes(historico);
        }

        private AtletaInputDto payload(Boolean temLesao, String descricao) {
            return new AtletaInputDto("João Silva", "1993-05-15", BigDecimal.valueOf(75.0),
                    BigDecimal.valueOf(180.0), "Completar maratona em menos de 4 horas",
                    NivelExperiencia.INTERMEDIARIO, Set.of(DiaSemana.SEGUNDA, DiaSemana.QUARTA, DiaSemana.SEXTA),
                    DiaSemana.SABADO, temLesao, descricao, "teste@teste.com", Sexo.MASCULINO);
        }
    }

    @Test
    @DisplayName("deleteAtleta marca o atleta INATIVO, lê com trava e anula os textos de lesão em tb_atleta")
    void testDeleteAtletaSuccess() {
        atletaEntity.setDescricaoLesao("dor no joelho");
        atletaEntity.setHistoricoLesoes("2025-03-01 — liberada");
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
        when(atletaRepository.save(any(Atleta.class))).thenReturn(atletaEntity);

        atletaService.deleteAtleta(atletaId);

        assertThat(atletaEntity.getAtivo()).isEqualTo(AtletaStatus.INATIVO);
        assertThat(atletaEntity.getDescricaoLesao()).isNull();
        assertThat(atletaEntity.getHistoricoLesoes()).isNull();
        verify(atletaRepository).save(atletaEntity);
    }

    @Test
    @DisplayName("deleteAtleta: escritas, depois o contrato, e o ledger por último (CA31, D3)")
    void testDeleteAtletaOrdem() {
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
        when(atletaRepository.save(any(Atleta.class))).thenReturn(atletaEntity);
        when(athleteContractService.findActiveContract(atletaId))
                .thenReturn(Optional.of(mock(br.com.menthoros.backend.entity.AthleteContract.class)));

        atletaService.deleteAtleta(atletaId);

        org.mockito.InOrder ordem = inOrder(atletaRepository, injuryClearanceService, athleteContractService, llmCallLedger);
        ordem.verify(atletaRepository).save(atletaEntity);
        ordem.verify(injuryClearanceService).anonimizarTextos(atletaId);
        ordem.verify(athleteContractService).end(atletaId);
        ordem.verify(llmCallLedger).anonimizarRespostasDoAtleta(atletaId);
    }

    @Test
    @DisplayName("deleteAtleta deve lançar exceção quando atleta não existe")
    void testDeleteAtletaNotFound() {
        when(atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> atletaService.deleteAtleta(atletaId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Atleta não encontrado");

        verify(atletaRepository, never()).save(any());
        verifyNoInteractions(injuryClearanceService, llmCallLedger);
    }

    @Test
    @DisplayName("getAtletaById deve retornar DTO do atleta quando existe")
    void testGetAtletaByIdSuccess() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atletaEntity));
        when(atletaMapper.toOutputDto(atletaEntity)).thenReturn(atletaOutputDto);

        AtletaOutputDto result = atletaService.getAtletaById(atletaId);

        assertThat(result).isNotNull();
        assertThat(result.id()).isEqualTo(atletaId);
        assertThat(result.nome()).isEqualTo("João Silva");

        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(atletaMapper).toOutputDto(atletaEntity);
    }

    @Test
    @DisplayName("getAtletaById deve lançar exceção quando atleta não existe")
    void testGetAtletaByIdNotFound() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> atletaService.getAtletaById(atletaId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Atleta não encontrado");
    }

    @Test
    @DisplayName("getAllAtletas deve retornar lista de atletas do tenant sem filtros")
    void testGetAllAtletasSuccess() {
        when(atletaRepository.findAll(any(Specification.class))).thenReturn(List.of(atletaEntity));
        when(atletaMapper.toOutputDto(any(Atleta.class))).thenReturn(atletaOutputDto);

        List<AtletaOutputDto> result = atletaService.getAllAtletas(null, null, null);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).id()).isEqualTo(atletaId);
        verify(atletaRepository).findAll(any(Specification.class));
        verify(atletaMapper).toOutputDto(atletaEntity);
    }

    @Test
    @DisplayName("getAllAtletas deve retornar lista vazia quando não há atletas")
    void testGetAllAtletasEmpty() {
        when(atletaRepository.findAll(any(Specification.class))).thenReturn(List.of());

        List<AtletaOutputDto> result = atletaService.getAllAtletas(null, null, null);

        assertThat(result).isEmpty();
        verify(atletaRepository).findAll(any(Specification.class));
    }

    @Test
    @DisplayName("recalcularMetricasAtleta deve delegar para TsbService quando o atleta é do tenant")
    void testRecalcularMetricasAtleta() {
        // SEC-01: o serviço passou a resolver o atleta com escopo de tenant antes de delegar.
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId))
                .thenReturn(Optional.of(atletaEntity));

        atletaService.recalcularMetricasAtleta(atletaId);

        verify(atletaRepository).findByIdAndTenantId(atletaId, tenantId);
        verify(tsbService).recalcularHistoricoCompleto(atletaId);
    }

    @Test
    @DisplayName("SEC-01: recalcularMetricasAtleta NÃO delega quando o atleta é de outro tenant")
    void testRecalcularMetricasAtletaCrossTenantNaoDelega() {
        // findByIdAndTenantId vazio é exatamente o que o repositório devolve para atleta de outro
        // tenant (ver RepositoryTenantIsolationTest) — não há caminho de leitura global aqui.
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> atletaService.recalcularMetricasAtleta(atletaId))
                .isInstanceOf(ResourceNotFoundException.class);

        // O efeito colateral é o que a SEC-01 corrige: nada de apagar/reconstruir métrica alheia.
        verify(tsbService, never()).recalcularHistoricoCompleto(any());
    }

    @Test
    @DisplayName("SEC-01: recalcularMetricasAtleta exige tenant no contexto")
    void testRecalcularMetricasAtletaSemTenantNaoDelega() {
        TenantContext.clear();

        assertThatThrownBy(() -> atletaService.recalcularMetricasAtleta(atletaId))
                .isInstanceOf(IllegalStateException.class);

        verify(atletaRepository, never()).findByIdAndTenantId(any(), any());
        verify(tsbService, never()).recalcularHistoricoCompleto(any());
    }

    @Test
    @DisplayName("createAtleta lança IllegalStateException quando TenantContext vazio (sem fallback)")
    void testCreateAtletaWithoutTenantThrowsIllegalState() {
        TenantContext.clear();

        assertThatThrownBy(() -> atletaService.createAtleta(atletaInputDto))
                .isInstanceOf(IllegalStateException.class);

        // Garante que o fallback para a primeira assessoria NÃO é mais chamado
        verify(assessoriaRepository, never()).findFirstByAtivoTrue();
        verify(atletaRepository, never()).save(any());
    }
}
