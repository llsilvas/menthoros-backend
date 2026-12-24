package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.enums.AlvoPrimario;
import br.com.menthoros.backend.dto.input.EtapaInputDto;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoAddDto;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.WorkoutEditReason;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.EtapaMapper;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.helper.TssCalculatorService;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TreinoPlanejadoServiceTest {

    @Mock private PlanoSemanalRepository planoSemanalRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private TssCalculatorService tssCalculatorService;
    @Mock private TreinoMapper treinoMapper;
    @Mock private EtapaMapper etapaMapper;
    @Mock private PostApprovalEditCoordinator postApprovalEditCoordinator;
    @org.mockito.Spy private final io.micrometer.core.instrument.MeterRegistry meterRegistry =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();

    @InjectMocks private TreinoPlanejadoServiceImpl service;

    private UUID tenantId;
    private UUID planoId;
    private UUID treinoId;

    private static final LocalDate SEMANA_INICIO = LocalDate.of(2026, 7, 1);
    private static final LocalDate SEMANA_FIM = LocalDate.of(2026, 7, 7);
    private static final LocalDate DATA_SEXTA = LocalDate.of(2026, 7, 3);
    private static final LocalDate DATA_QUINTA = LocalDate.of(2026, 7, 2);

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        planoId = UUID.randomUUID();
        treinoId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("excluirTreino — dia sem prescrição")
    class ExcluirTreinoCobertura {

        @Test
        @DisplayName("/qa: excluir o último treino do dia registra o dia em branco (log + contador)")
        void diaFicaSemPrescricao() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDiaSemana(DiaSemana.SEXTA);
            plano.getTreinosPlanejados().add(treino);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treino.getId(), planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            service.excluirTreino(planoId, treino.getId());

            assertThat(contadorDiaEmBranco()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("dia que ainda tem descanso prescrito não conta como dia em branco")
        void diaComDescansoNaoConta() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDiaSemana(DiaSemana.SEXTA);
            plano.getTreinosPlanejados().add(treino);
            plano.setRestDays(new ArrayList<>(List.of(
                    new br.com.menthoros.backend.domain.plano.RestDay("SEXTA", "check-in de hoje: DESCANSAR"))));
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treino.getId(), planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            service.excluirTreino(planoId, treino.getId());

            assertThat(contadorDiaEmBranco()).isZero();
        }

        @Test
        @DisplayName("plano APROVADO recusa a exclusão: o treino já está no relógio e o registro da edição não pode sumir")
        void planoAprovadoRecusaExclusao() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.APROVADO, new ArrayList<>());
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));

            assertThatThrownBy(() -> service.excluirTreino(planoId, treinoId))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("aprovado");

            verify(treinoPlanejadoRepository, never()).delete(any());
            verify(planoSemanalRepository, never()).save(any());
        }

        private double contadorDiaEmBranco() {
            var c = meterRegistry.find("plano_dia_sem_prescricao").tag("origem", "coach").counter();
            return c == null ? 0.0 : c.count();
        }
    }

    @Nested
    @DisplayName("adicionarTreino")
    class AdicionarTreino {

        @Test
        @DisplayName("zonaAlvo vazia vira null no treino criado, nunca string vazia gravada")
        void zonaAlvoVaziaViraNull() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, 70, "", null, null, null, null));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getZonaAlvo()).isNull();
        }

        @Test
        @DisplayName("treino simples criado com adicionadoPeloCoach=true, PENDENTE e MANUAL")
        void treinoSimplesCriadoComFlagsCorretos() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            TreinoPlanejado treino = captor.getValue();
            assertThat(treino.isAdicionadoPeloCoach()).isTrue();
            assertThat(treino.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
            assertThat(treino.getFonteDados()).isEqualTo(FonteDados.MANUAL);
        }

        @Test
        @DisplayName("CA14: treino criado num dia de descanso remove aquele descanso do plano")
        void treinoEmDiaDeDescansoRemoveODescanso() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            plano.setRestDays(new ArrayList<>(List.of(
                    new br.com.menthoros.backend.domain.plano.RestDay("SEXTA", "check-in de hoje: DESCANSAR"),
                    new br.com.menthoros.backend.domain.plano.RestDay("QUINTA", "36h desde o último intensivo"))));
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            assertThat(plano.getRestDaysOuVazio())
                    .extracting(br.com.menthoros.backend.domain.plano.RestDay::dayOfWeek)
                    .containsExactly("QUINTA");
        }

        @Test
        @DisplayName("treino em dia sem descanso não mexe na lista de descansos")
        void treinoEmDiaSemDescansoNaoMexe() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            var descansos = List.of(new br.com.menthoros.backend.domain.plano.RestDay("QUINTA", "motivo"));
            plano.setRestDays(new ArrayList<>(descansos));
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            assertThat(plano.getRestDaysOuVazio()).isEqualTo(descansos);
        }

        @Test
        @DisplayName("etapas adicionadas com ordem=1 e ordem=2")
        void treinoComDuasEtapasPersistidoNaOrdemCorreta() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            List<EtapaInputDto> etapas = List.of(
                    new EtapaInputDto("AQUECIMENTO", null, 10, null, null, null, null, null, null),
                    new EtapaInputDto("PRINCIPAL", null, 60, null, null, null, null, null, null)
            );
            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, 70, null, null, null, null, etapas
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapasSalvas = captor.getValue().getEtapas();
            assertThat(etapasSalvas).hasSize(2);
            assertThat(etapasSalvas.get(0).getOrdem()).isEqualTo(1);
            assertThat(etapasSalvas.get(1).getOrdem()).isEqualTo(2);
        }

        @Test
        @DisplayName("TSS calculado quando duracaoMin informado e tssPlanejado ausente")
        void tssCalculadoQuandoDuracaoMinInformadaETssPlanejadoAusente() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            when(tssCalculatorService.calcularTssEstimado(Duration.ofMinutes(45), 6)).thenReturn(18);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, 45, null, 6, null, null, null
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(18);
            verify(tssCalculatorService).calcularTssEstimado(Duration.ofMinutes(45), 6);
        }

        @Test
        @DisplayName("duracaoMin ausente: duracaoMin=Duration.ZERO e tssPlanejado=null")
        void duracaoMinAusenteResultaNuloETssNulo() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getDuracaoMin()).isEqualTo(Duration.ZERO);
            assertThat(captor.getValue().getTssPlanejado()).isNull();
            verify(tssCalculatorService, never()).calcularTssEstimado(any(), any());
        }

        @Test
        @DisplayName("tssPlanejado explícito do coach prevalece sobre o cálculo automático")
        void tssPlanejadoExplicitoPrevaleceSobreCalculo() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, 45, null, 6, 99, null, null
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(99);
            verify(tssCalculatorService, never()).calcularTssEstimado(any(), any());
        }

        @Test
        @DisplayName("plano não encontrado lança DomainNotFoundException")
        void planoNaoEncontradoLancaNotFoundException() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(DomainNotFoundException.class)
                    .hasMessageContaining(planoId.toString());
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("plano APROVADO lança DomainRuleViolationException")
        void planoAprovadoLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.APROVADO, new ArrayList<>()));

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(DomainRuleViolationException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("plano REJEITADO lança DomainRuleViolationException")
        void planoRejeitadoLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.REJEITADO, new ArrayList<>()));

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(DomainRuleViolationException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("dataTreino após semanaFim lança DomainRuleViolationException")
        void dataTreinoAposSemanaFimLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>()));
            LocalDate foraDaJanela = SEMANA_FIM.plusDays(1);

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(foraDaJanela)))
                    .isInstanceOf(DomainRuleViolationException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("dataTreino antes de semanaInicio lança DomainRuleViolationException")
        void dataTreinoAntesSemanaInicioLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>()));
            LocalDate antesDoInicio = SEMANA_INICIO.minusDays(1);

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(antesDoInicio)))
                    .isInstanceOf(DomainRuleViolationException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("14 treinos existentes lança DomainRuleViolationException com mensagem de limite")
        void limiteQuatorzeTreinosLancaRuleViolation() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            when(treinoPlanejadoRepository.countByPlanoSemanalIdAndTenantId(plano.getId(), tenantId)).thenReturn(14L);

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("14");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("plano de outro tenant lança DomainNotFoundException (cross-tenant)")
        void crossTenantLancaNotFoundException() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(DomainNotFoundException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("diaSemana derivado de dataTreino=quinta-feira resulta em QUINTA")
        void diaSemanaDerivadoDeDataTreinoQuinta() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_QUINTA));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getDiaSemana()).isEqualTo(DiaSemana.QUINTA);
        }

        @Test
        @DisplayName("tipoTreino inválido lança DomainRuleViolationException")
        void tipoTreinoInvalidoLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>()));

            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "TIPO_INEXISTENTE", DATA_SEXTA, null, null, null, null, null, null, null, null
            );

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dto))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("TIPO_INEXISTENTE");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("planoId nulo lança IllegalArgumentException")
        void planoIdNuloLancaIllegalArgument() {
            assertThatThrownBy(() -> service.adicionarTreino(null, dtoSimples(DATA_SEXTA)))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("dto nulo lança IllegalArgumentException")
        void dtoNuloLancaIllegalArgument() {
            assertThatThrownBy(() -> service.adicionarTreino(planoId, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("adicionarTreino — blocos repetidos")
    class AdicionarTreinoBlocos {

        @Test
        @DisplayName("bloco com 3 repetições e 2 sub-etapas gera 6 etapas com mesma blocoId")
        void blocoTresRepsGeraSeisEtapasComMesmaBlocoId() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            List<EtapaInputDto> subs = List.of(
                    new EtapaInputDto("INTERVALADO", null, 3, null, null, null, null, null, null),
                    new EtapaInputDto("RECUPERACAO", null, 1, null, null, null, null, null, null)
            );
            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "INTERVALADO", DATA_SEXTA, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 3, subs))
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();
            assertThat(etapas).hasSize(6);
            UUID blocoId = etapas.get(0).getBlocoId();
            assertThat(blocoId).isNotNull();
            assertThat(etapas).allSatisfy(e -> assertThat(e.getBlocoId()).isEqualTo(blocoId));
            assertThat(etapas).allSatisfy(e -> assertThat(e.getBlocoRepeticoes()).isEqualTo(3));
            for (int i = 0; i < 6; i++) assertThat(etapas.get(i).getOrdem()).isEqualTo(i + 1);
        }

        @Test
        @DisplayName("bloco com blocoRepeticoes nulo usa 1 repetição por default")
        void blocoComRepeticoesNuloUsaDefaultUm() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, null,
                            List.of(new EtapaInputDto("PRINCIPAL", null, 30, null, null, null, null, null, null))))
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();
            assertThat(etapas).hasSize(1);
            assertThat(etapas.get(0).getBlocoRepeticoes()).isEqualTo(1);
        }

        @Test
        @DisplayName("bloco com subEtapas vazias lança DomainRuleViolationException")
        void blocoComSubEtapasVaziasLancaRuleViolation() {
            stubPlanoFound(planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>()));

            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "CONTINUO", DATA_SEXTA, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 3, List.of()))
            );

            assertThatThrownBy(() -> service.adicionarTreino(planoId, dto))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("sub-etapa");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("bloco intercalado com etapas simples mantém ordem global contínua")
        void blocoIntercaladoMantemOrdemGlobal() {
            PlanoSemanal plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            stubPlanoFound(plano);
            TreinoPlanejado saved = new TreinoPlanejado();
            when(treinoPlanejadoRepository.save(any())).thenReturn(saved);
            when(treinoMapper.toOutputDto(saved)).thenReturn(outputStub());
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            List<EtapaInputDto> subs = List.of(
                    new EtapaInputDto("INTERVALADO", null, 3, null, null, null, null, null, null),
                    new EtapaInputDto("RECUPERACAO", null, 1, null, null, null, null, null, null)
            );
            TreinoPlanejadoAddDto dto = new TreinoPlanejadoAddDto(
                    "INTERVALADO", DATA_SEXTA, null, null, null, null, null, null, null,
                    List.of(
                            new EtapaInputDto("AQUECIMENTO", null, 10, null, null, null, null, null, null),
                            new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, subs),
                            new EtapaInputDto("DESAQUECIMENTO", null, 10, null, null, null, null, null, null)
                    )
            );

            service.adicionarTreino(planoId, dto);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();
            assertThat(etapas).hasSize(6);
            assertThat(etapas.get(0).getOrdem()).isEqualTo(1);
            assertThat(etapas.get(0).getBlocoId()).isNull();
            assertThat(etapas.get(5).getOrdem()).isEqualTo(6);
            assertThat(etapas.get(5).getBlocoId()).isNull();
            UUID blocoId = etapas.get(1).getBlocoId();
            assertThat(blocoId).isNotNull();
            for (int i = 1; i <= 4; i++) {
                assertThat(etapas.get(i).getBlocoId()).isEqualTo(blocoId);
            }
        }
    }

    @Nested
    @DisplayName("editarTreino")
    class EditarTreino {

        @Test
        @DisplayName("patch com BLOCO grava blocoId compartilhado e blocoRepeticoes")
        void patchComBlocoGravaBlocoId() {
            // O caminho de adição já fazia isso; o de patch chamava toEntity direto e deixava
            // blocoId nulo, então editar um treino desfazia o agrupamento da série.
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            List<EtapaInputDto> subs = List.of(
                    new EtapaInputDto("INTERVALADO", null, 1, null, null, null, null, null, null),
                    new EtapaInputDto("RECUPERACAO", null, 2, null, null, null, null, null, null)
            );
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 4, subs)), null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();

            assertThat(etapas).hasSize(8);
            UUID blocoId = etapas.getFirst().getBlocoId();
            assertThat(blocoId).isNotNull();
            assertThat(etapas).allSatisfy(e -> assertThat(e.getBlocoId()).isEqualTo(blocoId));
            assertThat(etapas).allSatisfy(e -> assertThat(e.getBlocoRepeticoes()).isEqualTo(4));
            for (int i = 0; i < 8; i++) assertThat(etapas.get(i).getOrdem()).isEqualTo(i + 1);
        }

        @Test
        @DisplayName("dois blocos no mesmo patch recebem blocoId distintos")
        void doisBlocosRecebemBlocoIdDistintos() {
            // Série heterogênea: 2× (1min Z4 + 2min Z1) seguida de 2× (2min Z5 + 3min Z1).
            // É o caso que o editor colapsava e que motivou a change.
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(
                            new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(
                                    new EtapaInputDto("INTERVALADO", null, 1, null, null, null, null, null, null),
                                    new EtapaInputDto("RECUPERACAO", null, 2, null, null, null, null, null, null))),
                            new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(
                                    new EtapaInputDto("INTERVALADO", null, 2, null, null, null, null, null, null),
                                    new EtapaInputDto("RECUPERACAO", null, 3, null, null, null, null, null, null)))
                    ), null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();

            assertThat(etapas).hasSize(8);
            UUID primeiro = etapas.get(0).getBlocoId();
            UUID segundo  = etapas.get(4).getBlocoId();
            assertThat(primeiro).isNotNull();
            assertThat(segundo).isNotNull().isNotEqualTo(primeiro);
            assertThat(etapas.subList(0, 4)).allSatisfy(e -> assertThat(e.getBlocoId()).isEqualTo(primeiro));
            assertThat(etapas.subList(4, 8)).allSatisfy(e -> assertThat(e.getBlocoId()).isEqualTo(segundo));
        }

        @Test
        @DisplayName("patch preserva o ritmo por etapa — antes a edição apagava o que o planner prescreveu")
        void patchPreservaRitmoPorEtapa() {
            // O planner prescreve ritmo por etapa (o schema do structured output exige ritmoAlvo,
            // nullable, em cada etapa). Como aplicarEtapasPatch limpa as etapas e as reconstrói a
            // partir do EtapaInputDto, um campo ausente do DTO nascia nulo: editar qualquer coisa no
            // treino apagava o ritmo de todas as etapas, sem erro e sem aviso.
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any(TreinoPlanejado.class))).thenAnswer(inv -> inv.getArgument(0));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> etapaDe(inv.getArgument(0)));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("PRINCIPAL", "Tiro", 5, null,
                            "140-150 bpm", "5:00-5:15/km", 1, null, null)), null
            );

            service.editarTreino(planoId, treinoId, patch);

            assertThat(treino.getEtapas()).hasSize(1);
            assertThat(treino.getEtapas().get(0).getRitmoAlvo()).isEqualTo("5:00-5:15/km");
            assertThat(treino.getEtapas().get(0).getFcAlvoEtapa()).isEqualTo("140-150 bpm");
        }

        @Test
        @DisplayName("duracaoSeg atravessa etapa avulsa, bloco expandido e repeticoes legadas (a derivacao do minuto e do EtapaMapper)")
        void duracaoSegAtravessaTodosOsCaminhos() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any(TreinoPlanejado.class))).thenAnswer(inv -> inv.getArgument(0));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> etapaDe(inv.getArgument(0)));

            EtapaInputDto segundos = new EtapaInputDto("INTERVALADO", "Tiro", null, null, null, "4:10/km", null, null, null, null, 250);
            EtapaInputDto incoerente = new EtapaInputDto("RECUPERACAO", "Trote", 7, null, null, null, null, null, null, null, 250);
            EtapaInputDto curta = new EtapaInputDto("INTERVALADO", "Sprint", null, null, null, null, null, null, null, null, 10);
            EtapaInputDto soMinutos = new EtapaInputDto("DESAQUECIMENTO", "Solto", 5, null, null, null, null, null, null);
            EtapaInputDto sub = new EtapaInputDto("INTERVALADO", "Tiro", null, null, null, "4:10/km", null, null, null, null, 250);
            EtapaInputDto bloco = new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(sub));

            service.editarTreino(planoId, treinoId, new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(segundos, incoerente, curta, soMinutos, bloco), null));

            assertThat(treino.getEtapas()).extracting(EtapaTreino::getDuracaoSeg)
                    .containsExactly(250, 250, 10, null, 250, 250);
        }

        @Test
        @DisplayName("alvoPrimario atravessa etapa avulsa, cópias do bloco e a expansão legada por repeticoes")
        void preservaAlvoPrimario() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any(TreinoPlanejado.class))).thenAnswer(inv -> inv.getArgument(0));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> etapaDe(inv.getArgument(0)));

            EtapaInputDto avulsa = new EtapaInputDto("PRINCIPAL", "Base", 20, null, null, null, null, null, null,
                    AlvoPrimario.NENHUM);
            EtapaInputDto sub = new EtapaInputDto("INTERVALADO", "Tiro", 1, null, null, "4:00-4:10/km", null, null,
                    null, AlvoPrimario.PACE);
            EtapaInputDto bloco = new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(sub));
            EtapaInputDto legado = new EtapaInputDto("INTERVALADO", "Tiro", 2, null, "150-160 bpm", null, 2, null,
                    null, AlvoPrimario.FC);

            service.editarTreino(planoId, treinoId, new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(avulsa, bloco, legado), null));

            assertThat(treino.getEtapas()).extracting(EtapaTreino::getAlvoPrimario)
                    .containsExactly(AlvoPrimario.NENHUM, AlvoPrimario.PACE, AlvoPrimario.PACE,
                            AlvoPrimario.FC, AlvoPrimario.FC);
        }

        @Test
        @DisplayName("patch com zonaAlvo vazia limpa o campo; sem o campo, preserva")
        void zonaAlvoVaziaLimpa() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setZonaAlvo("Z2");

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any(TreinoPlanejado.class))).thenAnswer(inv -> inv.getArgument(0));

            service.editarTreino(planoId, treinoId, new TreinoPlanejadoPatchDto(
                    null, "nova descrição", null, null, null, null, null, null, null, null));
            assertThat(treino.getZonaAlvo()).isEqualTo("Z2");

            service.editarTreino(planoId, treinoId, new TreinoPlanejadoPatchDto(
                    null, null, null, null, "", null, null, null, null, null));
            assertThat(treino.getZonaAlvo()).isNull();
        }

        @Test
        @DisplayName("bloco expandido preserva o ritmo em cada cópia da série")
        void blocoExpandidoPreservaRitmo() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any(TreinoPlanejado.class))).thenAnswer(inv -> inv.getArgument(0));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> etapaDe(inv.getArgument(0)));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 3, List.of(
                            new EtapaInputDto("INTERVALADO", "Tiro", 1, null, null, "4:00-4:10/km", null, null, null)))), null
            );

            service.editarTreino(planoId, treinoId, patch);

            // comRepeticoes() reconstrói o DTO de cada cópia: sem o campo ali, a série perdia o
            // ritmo mesmo com o DTO de entrada carregando-o.
            assertThat(treino.getEtapas()).hasSize(3);
            assertThat(treino.getEtapas()).allSatisfy(e ->
                    assertThat(e.getRitmoAlvo()).isEqualTo("4:00-4:10/km"));
        }

        @Test
        @DisplayName("patch com BLOCO sem sub-etapas é rejeitado — antes o bloco sumia calado")
        void patchComBlocoVazioRejeitado() {
            // Mudança de contrato do PATCH, deliberada: o caminho antigo iterava uma lista vazia e
            // descartava o bloco sem erro. Perder etapa em silêncio é pior que 422.
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 3, List.of())), null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("ao menos uma sub-etapa");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("patch com blocoRepeticoes acima de 20 é rejeitado — antes não havia limite")
        void patchComRepeticoesAcimaDoLimiteRejeitado() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 21, List.of(
                            new EtapaInputDto("INTERVALADO", null, 1, null, null, null, null, null, null)))), null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("exceder 20");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("patch com sub-etapa aninhada é rejeitado")
        void patchComSubEtapaAninhadaRejeitado() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            EtapaInputDto aninhada = new EtapaInputDto("INTERVALADO", null, 1, null, null, null, null, null,
                    List.of(new EtapaInputDto("RECUPERACAO", null, 1, null, null, null, null, null, null)));
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(aninhada))), null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("aninhadas");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("patch de treino simples não cria bloco — etapas sem blocoId")
        void patchSimplesNaoCriaBloco() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setEtapas(new ArrayList<>());

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null,
                    List.of(
                            new EtapaInputDto("AQUECIMENTO", null, 10, null, null, null, null, null, null),
                            new EtapaInputDto("PRINCIPAL", null, 30, null, null, null, null, null, null),
                            new EtapaInputDto("DESAQUECIMENTO", null, 5, null, null, null, null, null, null)
                    ), null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();

            assertThat(etapas).hasSize(3);
            assertThat(etapas).allSatisfy(e -> assertThat(e.getBlocoId()).isNull());
            for (int i = 0; i < 3; i++) assertThat(etapas.get(i).getOrdem()).isEqualTo(i + 1);
        }

        @Test
        @DisplayName("atualiza campos não-nulos e seta editadoPeloCoach true")
        void atualizaCamposNaoNulosESetaEditadoPeloCoach() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            TreinoPlanejadoOutputDto outputEsperado = outputStub(treinoId, true);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputEsperado);

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(18.0), null, null, null, null, "Reduzido após prova", null, null
            );

            TreinoPlanejadoOutputDto result = service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            TreinoPlanejado salvo = captor.getValue();

            assertThat(salvo.getDistanciaKm()).isEqualByComparingTo(BigDecimal.valueOf(18.0));
            assertThat(salvo.getObservacao()).isEqualTo("Reduzido após prova");
            assertThat(salvo.isEditadoPeloCoach()).isTrue();
            assertThat(result).isEqualTo(outputEsperado);
        }

        @Test
        @DisplayName("aumentar a distância do treino soma o delta no volume do plano (CA1)")
        void aumentarDistanciaSomaDeltaNoVolumeDoPlano() {
            // Antes desta change, editarTreino nunca ajustava o volume do plano — só
            // adicionarTreino/excluirTreino faziam isso. O campo persistido do plano ficava
            // congelado no valor de quando o plano foi gerado.
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setVolumePlanejadoKm(BigDecimal.valueOf(20.0));
            plano.setVolumeAlvoKm(BigDecimal.valueOf(20.0));
            TreinoPlanejado treino = criarTreino(plano); // distanciaKm = 10.0

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(18.0), null, null, null, null, null, null, null);

            service.editarTreino(planoId, treinoId, patch);

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo(BigDecimal.valueOf(28.0));
            assertThat(plano.getVolumeAlvoKm()).isEqualByComparingTo(BigDecimal.valueOf(28.0));
            verify(planoSemanalRepository).save(plano);
        }

        @Test
        @DisplayName("reduzir a distância do treino subtrai o delta no volume do plano (CA2)")
        void reduzirDistanciaSubtraiDeltaNoVolumeDoPlano() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setVolumePlanejadoKm(BigDecimal.valueOf(20.0));
            plano.setVolumeAlvoKm(BigDecimal.valueOf(20.0));
            TreinoPlanejado treino = criarTreino(plano); // distanciaKm = 10.0

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(3.0), null, null, null, null, null, null, null);

            service.editarTreino(planoId, treinoId, patch);

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo(BigDecimal.valueOf(13.0));
            verify(planoSemanalRepository).save(plano);
        }

        @Test
        @DisplayName("patch sem distanciaKm não mexe no volume do plano nem salva o plano (CA3)")
        void patchSemDistanciaNaoMexeNoVolumeDoPlano() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setVolumePlanejadoKm(BigDecimal.valueOf(20.0));
            plano.setVolumeAlvoKm(BigDecimal.valueOf(20.0));
            TreinoPlanejado treino = criarTreino(plano); // distanciaKm = 10.0

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, "Ajuste de texto só", null, null, null, null, null, null, null, null);

            service.editarTreino(planoId, treinoId, patch);

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo(BigDecimal.valueOf(20.0));
            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("distância anterior nula não lança NPE e soma o volume normalmente (CA4)")
        void distanciaAnteriorNulaNaoLancaNpe() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setVolumePlanejadoKm(BigDecimal.ZERO);
            plano.setVolumeAlvoKm(BigDecimal.ZERO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDistanciaKm(null);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(4.0), null, null, null, null, null, null, null);

            service.editarTreino(planoId, treinoId, patch);

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo(BigDecimal.valueOf(4.0));
            verify(planoSemanalRepository).save(plano);
        }

        @Test
        @DisplayName("ignora campos null — patch semântico preserva valores existentes")
        void ignoraCamposNullPatchSemantico() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setTipoTreino(TipoTreino.LONGO);
            treino.setZonaAlvo("z2");

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(15.0), null, null, null, null, null, null, null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            TreinoPlanejado salvo = captor.getValue();

            assertThat(salvo.getTipoTreino()).isEqualTo(TipoTreino.LONGO);
            assertThat(salvo.getZonaAlvo()).isEqualTo("z2");
            assertThat(salvo.getDistanciaKm()).isEqualByComparingTo(BigDecimal.valueOf(15.0));
        }

        @Test
        @DisplayName("recalcula TSS quando duracaoMin muda sem tssPlanejado explícito")
        void recalculaTssQuandoDuracaoMudaSemTssExplicito() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDuracaoMin(Duration.ofMinutes(60));
            treino.setPercepcaoEsforcoEsperada(7);
            treino.setTssPlanejado(55);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            // 122 = o que o calculador real devolve para 90min RPE 7. Este teste é de wiring, então
            // o valor é stub — mas usar 49 aqui (o resultado da fórmula ANTIGA) plantava a escala
            // errada na cara de quem lê. A escala em si é afirmada em tssRecalculadoSaiNaEscalaDoRealizado.
            when(tssCalculatorService.calcularTssEstimado(Duration.ofMinutes(90), 7)).thenReturn(122);
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, Duration.ofMinutes(90), null, null, null, null, null, null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(122);
        }

        @Test
        @DisplayName("TSS recalculado sai na escala do realizado, não na da fórmula antiga (CA2)")
        void tssRecalculadoSaiNaEscalaDoRealizado() {
            // Calculador REAL de propósito. Com o mock, o valor recalculado é um stub arbitrário e a
            // asserção não prova escala nenhuma — e escala é exatamente o que o BUG-CONF-001 quebrava.
            TreinoPlanejadoServiceImpl servicoComCalculadorReal = new TreinoPlanejadoServiceImpl(
                    planoSemanalRepository, treinoPlanejadoRepository, new TssCalculatorService(),
                    treinoMapper, etapaMapper, meterRegistry, postApprovalEditCoordinator);

            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDuracaoMin(Duration.ofMinutes(60));
            treino.setPercepcaoEsforcoEsperada(7);
            treino.setTssPlanejado(81); // veio do gerador de plano, já na escala certa

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, Duration.ofMinutes(90), null, null, null, null, null, null
            );

            servicoComCalculadorReal.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            int recalculado = captor.getValue().getTssPlanejado();

            // 1,5h × IF(7)=0,90² × 100 = 121,5 -> 122. A fórmula antiga daria 90 × 7² / 90 = 49,
            // ou seja, um treino MAIS longo valendo MENOS que os 81 que o gerador tinha posto.
            assertThat(recalculado).isEqualTo(122);

            // O CA2 propriamente dito: o recalculado é o mesmo que o caminho realizado produz para
            // a mesma duração e esforço (RPE puro, sem tipo de treino — sem fator de impacto).
            TreinoRealizado realizadoMesmoEsforco = new TreinoRealizado();
            realizadoMesmoEsforco.setDuracaoMin(Duration.ofMinutes(90));
            realizadoMesmoEsforco.setPercepcaoEsforco(7);
            assertThat(recalculado)
                    .as("recalculado (%d) deve bater com o realizado equivalente", recalculado)
                    .isEqualTo(new TssCalculatorService().calcularTss(realizadoMesmoEsforco));
        }

        @Test
        @DisplayName("usa TSS do coach quando informado explicitamente")
        void usaTssDoCoachQuandoInformadoExplicitamente() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDuracaoMin(Duration.ofMinutes(60));

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, Duration.ofMinutes(90), null, 65, null, null, null, null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(65);
            verify(tssCalculatorService, never()).calcularTssEstimado(any(), any());
        }

        @Test
        @DisplayName("não recalcula TSS quando distanciaKm e duracaoMin não mudam")
        void naoRecalculaTssQuandoVolumeNaoMuda() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setTssPlanejado(55);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, "z3", null, null, null, null, null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(55);
            verify(tssCalculatorService, never()).calcularTssEstimado(any(), any());
        }

        @Test
        @DisplayName("plano REJEITADO lança DomainRuleViolationException (CA4)")
        void lancaExcecaoSePlanoRejeitado() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.REJEITADO);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, null, null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("revisão");

            verify(treinoPlanejadoRepository, never()).save(any());
            verifyNoInteractions(postApprovalEditCoordinator);
        }

        @Test
        @DisplayName("plano APROVADO: passa pelo coordinator antes e depois do patch, sem marcar editadoPeloCoach (CA1)")
        void planoAprovadoDelegaAoCoordinator() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.APROVADO);
            TreinoPlanejado treino = criarTreino(plano);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(treino)).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, false));
            when(postApprovalEditCoordinator.checkBeforePatch(plano, treino, null)).thenReturn("{antes}");
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, "Reduzido", null, null, null, null, null, null, null, WorkoutEditReason.LOAD);

            service.editarTreino(planoId, treinoId, patch);

            InOrder ordem = inOrder(postApprovalEditCoordinator, treinoPlanejadoRepository);
            ordem.verify(postApprovalEditCoordinator).checkBeforePatch(plano, treino, null);
            ordem.verify(postApprovalEditCoordinator).applyAfterPatch(plano, treino, "{antes}", WorkoutEditReason.LOAD);
            ordem.verify(treinoPlanejadoRepository).save(treino);
            assertThat(treino.getDescricao()).isEqualTo("Reduzido");
            assertThat(treino.isEditadoPeloCoach()).isFalse();
        }

        @Test
        @DisplayName("plano APROVADO com treino não editável: recusa sem aplicar o patch nem salvar (CA2)")
        void planoAprovadoRecusadoNaoSalva() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.APROVADO);
            TreinoPlanejado treino = criarTreino(plano);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            doThrow(new DomainRuleViolationException("Treino já realizado"))
                    .when(postApprovalEditCoordinator).checkBeforePatch(plano, treino, null);
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, "Reduzido", null, null, null, null, null, null, null, null);

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainRuleViolationException.class);

            assertThat(treino.getDescricao()).isNull();
            verify(postApprovalEditCoordinator, never()).applyAfterPatch(any(), any(), any(), any());
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("plano AGUARDANDO_REVISAO não passa pelo coordinator (CA5)")
        void revisaoNaoUsaCoordinator() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(treino)).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            service.editarTreino(planoId, treinoId, new TreinoPlanejadoPatchDto(
                    null, "Reduzido", null, null, null, null, null, null, null, null));

            verifyNoInteractions(postApprovalEditCoordinator);
            assertThat(treino.isEditadoPeloCoach()).isTrue();
            assertThat(treino.getEditedAfterApprovalAt()).isNull();
        }

        @Test
        @DisplayName("lança DomainNotFoundException se plano pertence a outro tenant")
        void lancaExcecaoSePlanoDeOutroTenant() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.empty());

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, null, null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainNotFoundException.class);

            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança DomainNotFoundException se treino não existe no tenant ou não pertence ao plano")
        void lancaExcecaoSeTreinoNaoEncontrado() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.empty());

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, null, null
            );

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patch))
                    .isInstanceOf(DomainNotFoundException.class);

            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando planoId é nulo")
        void lancaExcecaoParaPlanoIdNulo() {
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, null, null
            );
            assertThatThrownBy(() -> service.editarTreino(null, treinoId, patch))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando treinoId é nulo")
        void lancaExcecaoParaTreinoIdNulo() {
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, null, null
            );
            assertThatThrownBy(() -> service.editarTreino(planoId, null, patch))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando patch é nulo")
        void lancaExcecaoParaPatchNulo() {
            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("recalcula TSS quando distanciaKm muda sem tssPlanejado explícito")
        void recalculaTssQuandoDistanciaMudaSemTssExplicito() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDistanciaKm(BigDecimal.valueOf(10.0));
            treino.setPercepcaoEsforcoEsperada(6);
            treino.setTssPlanejado(45);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)).thenReturn(Optional.of(treino));
            when(tssCalculatorService.calcularTssEstimado(any(), any())).thenReturn(38);
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, BigDecimal.valueOf(20.0), null, null, null, null, null, null, null
            );

            service.editarTreino(planoId, treinoId, patch);

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getTssPlanejado()).isEqualTo(38);
        }
    }

    @Nested
    @DisplayName("expandirBlocos via editarTreino")
    class ExpandirBlocos {

        @Test
        @DisplayName("BLOCO com 2 reps e 1 sub-etapa gera 2 etapas com blocoRepeticoes=2")
        void expandeBlocoEmEtapasSimples() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            EtapaInputDto subEtapa = new EtapaInputDto("INTERVALADO", null, 5, null, null, null, null, null, null);
            EtapaInputDto bloco = new EtapaInputDto("BLOCO", null, null, null, null, null, null, 2, List.of(subEtapa));
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(bloco), null
            );

            treino.setEtapas(new ArrayList<>());
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(etapaMapper.toEntity(any(EtapaInputDto.class)))
                    .thenAnswer(inv -> etapaComTipo(inv.getArgument(0)));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            // Asserção na ENTIDADE, não no DTO passado ao mapper: a expansão em DTO intermediário
            // foi removida justamente porque EtapaInputDto não tem como carregar o blocoId — era a
            // causa de o patch desfazer o agrupamento da série.
            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            List<EtapaTreino> etapas = captor.getValue().getEtapas();

            assertThat(etapas).hasSize(2);
            assertThat(etapas).allSatisfy(e -> {
                assertThat(e.getTipoEtapa()).isEqualTo("INTERVALADO");
                assertThat(e.getBlocoRepeticoes()).isEqualTo(2);
                assertThat(e.getBlocoId()).isNotNull();
            });
        }

        @Test
        @DisplayName("BLOCO com 3 reps e 2 sub-etapas gera 6 etapas no total")
        void expandeBlocoComMultiplasSubEtapas() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            List<EtapaInputDto> subEtapas = List.of(
                    new EtapaInputDto("INTERVALADO", null, 3, null, null, null, null, null, null),
                    new EtapaInputDto("RECUPERACAO", null, 2, null, null, null, null, null, null)
            );
            EtapaInputDto bloco = new EtapaInputDto("BLOCO", null, null, null, null, null, null, 3, subEtapas);
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(bloco), null
            );

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            verify(etapaMapper, times(6)).toEntity(any(EtapaInputDto.class));
        }

        @Test
        @DisplayName("comRepeticoes preserva blocoRepeticoes ao expandir INTERVALADO")
        void comRepeticoesPreservaBlocoRepeticoes() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            EtapaInputDto intervalado = new EtapaInputDto("INTERVALADO", null, 4, null, null, null, 3, 3, null);
            EtapaInputDto recuperacao = new EtapaInputDto("RECUPERACAO", null, 2, null, null, null, null, null, null);
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(intervalado, recuperacao), null
            );

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            ArgumentCaptor<EtapaInputDto> captor = ArgumentCaptor.forClass(EtapaInputDto.class);
            verify(etapaMapper, times(6)).toEntity(captor.capture());
            assertThat(captor.getAllValues())
                    .filteredOn(e -> "INTERVALADO".equals(e.tipoEtapa()))
                    .allSatisfy(e -> assertThat(e.blocoRepeticoes()).isEqualTo(3));
        }
    }

    @Nested
    @DisplayName("expandirRepeticoes via editarTreino")
    class ExpandirRepeticoes {

        @Test
        @DisplayName("INTERVALADO(reps=3) sem RECUPERACAO expande em 3 singletons com reps=1")
        void intervaldoSemRecuperacaoExpandeEmSingletons() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            EtapaInputDto intervalado = new EtapaInputDto("INTERVALADO", null, 4, null, null, null, 3, null, null);
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(intervalado), null
            );

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            ArgumentCaptor<EtapaInputDto> captor = ArgumentCaptor.forClass(EtapaInputDto.class);
            verify(etapaMapper, times(3)).toEntity(captor.capture());
            assertThat(captor.getAllValues()).allSatisfy(e -> {
                assertThat(e.tipoEtapa()).isEqualTo("INTERVALADO");
                assertThat(e.repeticoes()).isEqualTo(1);
            });
        }

        @Test
        @DisplayName("INTERVALADO(reps=1) é passado diretamente sem expansão")
        void intervaldoComUmaRepNaoExpande() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            EtapaInputDto intervalado = new EtapaInputDto("INTERVALADO", null, 4, null, null, null, 1, null, null);
            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(intervalado), null
            );

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(etapaMapper.toEntity(any(EtapaInputDto.class))).thenAnswer(inv -> new EtapaTreino());
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            verify(etapaMapper, times(1)).toEntity(any(EtapaInputDto.class));
        }

        @Test
        @DisplayName("lista de etapas vazia não chama o mapper")
        void listaVaziaNaoChamaMapper() {
            PlanoSemanal plano = criarPlano(PlanoReviewStatus.AGUARDANDO_REVISAO);
            TreinoPlanejado treino = criarTreino(plano);

            TreinoPlanejadoPatchDto patch = new TreinoPlanejadoPatchDto(
                    null, null, null, null, null, null, null, null, List.of(), null
            );

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));

            try (MockedStatic<Hibernate> ignored = mockStatic(Hibernate.class)) {
                service.editarTreino(planoId, treinoId, patch);
            }

            verify(etapaMapper, never()).toEntity(any(EtapaInputDto.class));
        }
    }

    private void stubPlanoFound(PlanoSemanal plano) {
        when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                .thenReturn(Optional.of(plano));
        when(planoSemanalRepository.findByIdWithDependenciesAndTenant(planoId, tenantId))
                .thenReturn(Optional.of(plano));
    }

    @Nested
    @DisplayName("editarTreino — dataTreino (coach-alterar-data-treino)")
    class EditarTreinoData {

        private PlanoSemanal plano;
        private TreinoPlanejado treino;

        @BeforeEach
        void prepara() {
            plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            plano.setId(planoId);
            treino = criarTreino(plano);
            treino.setDataTreino(DATA_QUINTA);
            treino.setDiaSemana(DiaSemana.QUINTA);
            plano.getTreinosPlanejados().add(treino);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
        }

        private TreinoPlanejadoPatchDto patchData(LocalDate data) {
            return new TreinoPlanejadoPatchDto(null, null, null, null, null, null, null, null, null, null, data);
        }

        private void stubSave() {
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
        }

        @Test
        @DisplayName("CA1/CA3: grava a nova data e deriva o dia, mesmo fora da disponibilidade do atleta")
        void gravaDataEDerivaDia() {
            stubSave();
            LocalDate sabado = LocalDate.of(2026, 7, 4);

            service.editarTreino(planoId, treinoId, patchData(sabado));

            assertThat(treino.getDataTreino()).isEqualTo(sabado);
            assertThat(treino.getDiaSemana()).isEqualTo(DiaSemana.SABADO);
            assertThat(treino.isEditadoPeloCoach()).isTrue();
        }

        @Test
        @DisplayName("CA2: data fora da semana do plano é recusada com a mensagem da adição, sem salvar")
        void foraDaSemanaRecusa() {
            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patchData(SEMANA_FIM.plusDays(1))))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageStartingWith("Data do treino fora do intervalo do plano");

            assertThat(treino.getDataTreino()).isEqualTo(DATA_QUINTA);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("CA4: o descanso do dia de destino sai")
        void removeDescansoDoDestino() {
            stubSave();
            plano.setRestDays(new ArrayList<>(List.of(
                    new br.com.menthoros.backend.domain.plano.RestDay("SABADO", "descanso da IA"))));

            service.editarTreino(planoId, treinoId, patchData(LocalDate.of(2026, 7, 4)));

            assertThat(plano.getRestDaysOuVazio()).isEmpty();
            verify(planoSemanalRepository).save(plano);
        }

        @Test
        @DisplayName("CA5: origem que ficou sem treino e sem descanso conta como dia em branco")
        void origemSemPrescricaoConta() {
            stubSave();

            service.editarTreino(planoId, treinoId, patchData(LocalDate.of(2026, 7, 4)));

            var c = meterRegistry.find("plano_dia_sem_prescricao").tag("origem", "coach").counter();
            assertThat(c == null ? 0.0 : c.count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("CA7: data igual à atual não muda nada")
        void dataIgualNaoMuda() {
            stubSave();

            service.editarTreino(planoId, treinoId, patchData(DATA_QUINTA));

            assertThat(treino.getDiaSemana()).isEqualTo(DiaSemana.QUINTA);
            var c = meterRegistry.find("plano_dia_sem_prescricao").tag("origem", "coach").counter();
            assertThat(c == null ? 0.0 : c.count()).isZero();
        }

        @Test
        @DisplayName("CA6: plano aprovado passa a data de destino ao coordinator antes de mutar")
        void aprovadoPassaDestinoAoCoordinator() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            LocalDate sabado = LocalDate.of(2026, 7, 4);
            doThrow(new DomainRuleViolationException("Nova data: passado"))
                    .when(postApprovalEditCoordinator).checkBeforePatch(plano, treino, sabado);

            assertThatThrownBy(() -> service.editarTreino(planoId, treinoId, patchData(sabado)))
                    .isInstanceOf(DomainRuleViolationException.class);

            assertThat(treino.getDataTreino()).isEqualTo(DATA_QUINTA);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("CA6: plano aprovado com data movida registra a edição e reenvia")
        void aprovadoComDataMovidaReenvia() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            stubSave();
            LocalDate sabado = LocalDate.of(2026, 7, 4);
            when(postApprovalEditCoordinator.checkBeforePatch(plano, treino, sabado)).thenReturn("{antes}");
            when(postApprovalEditCoordinator.inalterado(treino, "{antes}")).thenReturn(false);

            service.editarTreino(planoId, treinoId, patchData(sabado));

            assertThat(treino.getDataTreino()).isEqualTo(sabado);
            verify(postApprovalEditCoordinator).applyAfterPatch(plano, treino, "{antes}", null);
        }

        @Test
        @DisplayName("CA7: plano aprovado com patch sem mudança não registra edição nem reinicia a sincronização")
        void aprovadoSemMudancaNaoReenvia() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            stubSave();
            when(postApprovalEditCoordinator.checkBeforePatch(plano, treino, null)).thenReturn("{antes}");
            when(postApprovalEditCoordinator.inalterado(treino, "{antes}")).thenReturn(true);

            service.editarTreino(planoId, treinoId, patchData(DATA_QUINTA));

            verify(postApprovalEditCoordinator, never()).applyAfterPatch(any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("add-reopened-plan-workout-freeze — treino em revisão (D2, D8, D9)")
    class RevisaoEmPlanoReaberto {

        private PlanoSemanal plano;
        private TreinoPlanejado treino;

        @BeforeEach
        void prepara() {
            plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            plano.setId(planoId);
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
            treino = criarTreino(plano);
            treino.setDataTreino(DATA_QUINTA);
            treino.setDiaSemana(DiaSemana.QUINTA);
            plano.getTreinosPlanejados().add(treino);
        }

        private void stubEdicao() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
        }

        private TreinoPlanejadoPatchDto patchDescricao() {
            return new TreinoPlanejadoPatchDto(null, "nova descrição", null, null, null, null, null, null, null, null);
        }

        private TreinoPlanejadoPatchDto patchTipo(TipoTreino tipo) {
            return new TreinoPlanejadoPatchDto(tipo, null, null, null, null, null, null, null, null, null);
        }

        private double contadorRevisao() {
            var c = meterRegistry.find(TreinoPlanejadoServiceImpl.METRICA_REVISAO_MARCADA).counter();
            return c == null ? 0.0 : c.count();
        }

        @Test
        @DisplayName("N7: editar treino de plano reaberto liga o marcador e conta a transição")
        void editarEmPlanoReabertoLiga() {
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDescricao());

            assertThat(treino.isRevisaoPendente()).isTrue();
            assertThat(contadorRevisao()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("N7c: mover o treino de data em plano reaberto liga o marcador")
        void moverEmPlanoReabertoLiga() {
            stubEdicao();

            service.editarTreino(planoId, treinoId,
                    new TreinoPlanejadoPatchDto(null, null, null, null, null, null, null, null, null, null, DATA_SEXTA));

            assertThat(treino.isRevisaoPendente()).isTrue();
        }

        @Test
        @DisplayName("segunda edição do treino já em revisão não conta de novo")
        void segundaEdicaoNaoContaDeNovo() {
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDescricao());
            service.editarTreino(planoId, treinoId, patchDescricao());

            assertThat(contadorRevisao()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("plano AGUARDANDO_REVISAO nunca aprovado não liga: o plano inteiro já é invisível")
        void planoNuncaAprovadoNaoLiga() {
            plano.setMotivoReabertura(null);
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDescricao());

            assertThat(treino.isRevisaoPendente()).isFalse();
        }

        @Test
        @DisplayName("N7d: plano APROVADO não liga — a edição publica na hora")
        void planoAprovadoNaoLiga() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            plano.setMotivoReabertura(null);
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDescricao());

            assertThat(treino.isRevisaoPendente()).isFalse();
        }

        @Test
        @DisplayName("N7c: treino criado em plano reaberto nasce em revisão")
        void adicionarEmPlanoReabertoLiga() {
            stubPlanoFound(plano);
            when(treinoPlanejadoRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(treinoMapper.toOutputDto(any(TreinoPlanejado.class))).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().isRevisaoPendente()).isTrue();
        }

        private TreinoPlanejadoPatchDto patchDistanciaEData(double km, LocalDate data) {
            return new TreinoPlanejadoPatchDto(null, null, BigDecimal.valueOf(km), null, null, null, null, null, null, null, data);
        }

        @Test
        @DisplayName("N7c', D1: a primeira edição em plano reaberto captura data e distância aprovadas, antes de mover e do patch")
        void primeiraEdicaoCapturaOAprovado() {
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDistanciaEData(20, DATA_SEXTA));

            assertThat(treino.getDataOrigemRevisao()).isEqualTo(DATA_QUINTA);
            assertThat(treino.getDistanciaAprovadaKm()).isEqualByComparingTo("10");
            assertThat(treino.getDistanciaKm()).isEqualByComparingTo("20");
            assertThat(treino.getDataTreino()).isEqualTo(DATA_SEXTA);
            assertThat(plano.getDiasOrigemRevisao()).isEqualTo(DATA_QUINTA.toString());
        }

        @Test
        @DisplayName("N7c': a captura congela quando o marcador liga — segunda edição e novo movimento não a alteram")
        void capturaCongelaDepoisDoMarcador() {
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDistanciaEData(20, DATA_SEXTA));
            service.editarTreino(planoId, treinoId, patchDistanciaEData(30, DATA_QUINTA));

            assertThat(treino.getDataOrigemRevisao()).isEqualTo(DATA_QUINTA);
            assertThat(treino.getDistanciaAprovadaKm()).isEqualByComparingTo("10");
            assertThat(plano.getDiasOrigemRevisao()).isEqualTo(DATA_QUINTA.toString());
        }

        @Test
        @DisplayName("N7c3: treino criado na reabertura nasce em revisão e sem captura nem origem")
        void treinoCriadoNaReaberturaNaoCaptura() {
            stubPlanoFound(plano);
            when(treinoPlanejadoRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(treinoMapper.toOutputDto(any(TreinoPlanejado.class))).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            ArgumentCaptor<TreinoPlanejado> captor = ArgumentCaptor.forClass(TreinoPlanejado.class);
            verify(treinoPlanejadoRepository).save(captor.capture());
            assertThat(captor.getValue().getDataOrigemRevisao()).isNull();
            assertThat(captor.getValue().getDistanciaAprovadaKm()).isNull();
            assertThat(plano.getDiasOrigemRevisao()).isNull();
        }

        private void stubTreinoDeProva() {
            treino.setTipoTreino(TipoTreino.PROVA);
            treino.setProva(new br.com.menthoros.backend.entity.Prova());
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
        }

        private void assertRecusaDeProva(org.assertj.core.api.ThrowableAssert.ThrowingCallable acao) {
            assertThatThrownBy(acao)
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessage(TreinoPlanejadoServiceImpl.MENSAGEM_TREINO_DE_PROVA);
            assertThat(treino.getDataTreino()).isEqualTo(DATA_QUINTA);
            assertThat(treino.getDataOrigemRevisao()).isNull();
            assertThat(treino.isRevisaoPendente()).isFalse();
            verify(treinoPlanejadoRepository, never()).save(any());
            verify(treinoPlanejadoRepository, never()).delete(any());
            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("P1: PATCH de distância, data ou descrição em treino de prova vinculado é recusado sem alterar nada")
        void patchEmTreinoDeProvaRecusa() {
            stubTreinoDeProva();

            assertRecusaDeProva(() -> service.editarTreino(planoId, treinoId, patchDistanciaEData(20, DATA_SEXTA)));
            assertRecusaDeProva(() -> service.editarTreino(planoId, treinoId, patchDescricao()));
            assertRecusaDeProva(() -> service.editarTreino(planoId, treinoId, patchTipo(TipoTreino.CONTINUO)));
        }

        @Test
        @DisplayName("P1: a recusa vem antes da validação da nova data")
        void recusaAntesDaValidacaoDeData() {
            stubTreinoDeProva();

            assertRecusaDeProva(() -> service.editarTreino(planoId, treinoId,
                    patchDistanciaEData(20, SEMANA_FIM.plusDays(3))));
        }

        @Test
        @DisplayName("P1: plano aprovado também recusa")
        void planoAprovadoRecusaTreinoDeProva() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            plano.setMotivoReabertura(null);
            stubTreinoDeProva();

            assertRecusaDeProva(() -> service.editarTreino(planoId, treinoId, patchDescricao()));
        }

        @Test
        @DisplayName("P2: excluir treino de prova vinculado é recusado, em revisão e em plano reaberto")
        void excluirTreinoDeProvaRecusa() {
            stubTreinoDeProva();
            assertRecusaDeProva(() -> service.excluirTreino(planoId, treinoId));

            plano.setMotivoReabertura(null);
            assertRecusaDeProva(() -> service.excluirTreino(planoId, treinoId));
        }

        @Test
        @DisplayName("D1: plano APROVADO não reaberto não captura — a edição publica na hora")
        void planoAprovadoNaoCaptura() {
            plano.setReviewStatus(PlanoReviewStatus.APROVADO);
            plano.setMotivoReabertura(null);
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchDistanciaEData(20, DATA_QUINTA));

            assertThat(treino.getDataOrigemRevisao()).isNull();
            assertThat(treino.getDistanciaAprovadaKm()).isNull();
        }

        @Test
        @DisplayName("D1: dois treinos movidos de dias diferentes acumulam as duas origens, sem repetir")
        void origensAcumulamSemRepetir() {
            TreinoPlanejado outro = criarTreino(plano);
            outro.setId(UUID.randomUUID());
            outro.setDataTreino(DATA_SEXTA);
            outro.setDiaSemana(DiaSemana.SEXTA);
            plano.getTreinosPlanejados().add(outro);
            stubEdicao();
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(outro.getId(), planoId, tenantId))
                    .thenReturn(Optional.of(outro));
            when(treinoPlanejadoRepository.save(outro)).thenReturn(outro);
            when(treinoMapper.toOutputDto(outro)).thenReturn(outputStub(outro.getId(), true));

            service.editarTreino(planoId, treinoId, patchDescricao());
            service.editarTreino(planoId, outro.getId(), patchDescricao());
            service.editarTreino(planoId, treinoId, patchDescricao());

            assertThat(plano.getDiasOrigemRevisao()).isEqualTo(DATA_QUINTA + "," + DATA_SEXTA);
        }

        @Test
        @DisplayName("N7f: excluir treino de plano reaberto é recusado e o treino permanece")
        void excluirEmPlanoReabertoRecusa() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            assertThatThrownBy(() -> service.excluirTreino(planoId, treinoId))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessage(TreinoPlanejadoServiceImpl.MENSAGEM_EXCLUSAO_PLANO_REABERTO);
            verify(treinoPlanejadoRepository, never()).delete(any());
        }

        @Test
        @DisplayName("N7i'': treino comum convertido em PROVA (sem vínculo) entra em revisão")
        void convertidoEmProvaSemVinculoLiga() {
            stubEdicao();

            service.editarTreino(planoId, treinoId, patchTipo(TipoTreino.PROVA));

            assertThat(treino.isRevisaoPendente()).isTrue();
        }
    }

    private PlanoSemanal planoStub(PlanoReviewStatus reviewStatus, List<TreinoPlanejado> treinos) {
        return PlanoSemanal.builder()
                .id(UUID.randomUUID())
                .semanaInicio(SEMANA_INICIO)
                .semanaFim(SEMANA_FIM)
                .reviewStatus(reviewStatus)
                .treinosPlanejados(treinos)
                .build();
    }

    @Nested
    @DisplayName("add-reopened-plan-derived-views — distância efetiva em toda escrita de volume (D1, D2)")
    class DistanciaEfetivaNoVolume {

        private PlanoSemanal plano;

        @BeforeEach
        void prepara() {
            plano = planoStub(PlanoReviewStatus.AGUARDANDO_REVISAO, new ArrayList<>());
            plano.setId(planoId);
            plano.setVolumePlanejadoKm(BigDecimal.valueOf(20));
        }

        private TreinoPlanejado treinoSoComEtapas(double... distancias) {
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDistanciaKm(null);
            List<EtapaTreino> etapas = new ArrayList<>();
            for (double d : distancias) {
                EtapaTreino etapa = new EtapaTreino();
                etapa.setDistanciaKm(BigDecimal.valueOf(d));
                etapas.add(etapa);
            }
            treino.setEtapas(etapas);
            plano.getTreinosPlanejados().add(treino);
            return treino;
        }

        private void stubEdicao(TreinoPlanejado treino) {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));
            when(treinoPlanejadoRepository.save(any())).thenReturn(treino);
            when(treinoMapper.toOutputDto(treino)).thenReturn(outputStub(treinoId, true));
        }

        private TreinoPlanejadoPatchDto patchDistancia(double km) {
            return new TreinoPlanejadoPatchDto(null, null, BigDecimal.valueOf(km), null, null, null, null, null, null, null);
        }

        @Test
        @DisplayName("3.2: edição que reduz a distância usa a variação líquida e um clamp só (planejado 5, 20 → 10 dá zero)")
        void variacaoLiquidaComClampUnico() {
            plano.setVolumePlanejadoKm(BigDecimal.valueOf(5));
            TreinoPlanejado treino = criarTreino(plano);
            treino.setDistanciaKm(BigDecimal.valueOf(20));
            plano.getTreinosPlanejados().add(treino);
            stubEdicao(treino);

            service.editarTreino(planoId, treinoId, patchDistancia(10));

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo("0");
            assertThat(plano.getVolumeAlvoKm()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("adicionar treino com distância só nas etapas soma as etapas ao volume")
        void adicionarSomaEtapas() {
            stubPlanoFound(plano);
            when(treinoPlanejadoRepository.save(any())).thenAnswer(inv -> {
                TreinoPlanejado salvo = inv.getArgument(0);
                salvo.setDistanciaKm(null);
                EtapaTreino etapa = new EtapaTreino();
                etapa.setDistanciaKm(BigDecimal.valueOf(8));
                salvo.setEtapas(new ArrayList<>(List.of(etapa)));
                return salvo;
            });
            when(treinoMapper.toOutputDto(any(TreinoPlanejado.class))).thenReturn(outputStub());

            service.adicionarTreino(planoId, dtoSimples(DATA_SEXTA));

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo("28");
        }

        @Test
        @DisplayName("editar a distância de treino que só tinha etapas troca o total das etapas pela nova distância")
        void editarTrocaEtapasPelaDistancia() {
            TreinoPlanejado treino = treinoSoComEtapas(4, 6);
            stubEdicao(treino);

            service.editarTreino(planoId, treinoId, patchDistancia(12));

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo("22");
        }

        @Test
        @DisplayName("patch com distância igual ao total das etapas não muda o volume")
        void editarComMesmaDistanciaEfetivaNaoMuda() {
            TreinoPlanejado treino = treinoSoComEtapas(4, 6);
            stubEdicao(treino);

            service.editarTreino(planoId, treinoId, patchDistancia(10));

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo("20");
        }

        @Test
        @DisplayName("excluir treino que só tinha etapas subtrai o total das etapas")
        void excluirSubtraiEtapas() {
            TreinoPlanejado treino = treinoSoComEtapas(4, 6);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId))
                    .thenReturn(Optional.of(treino));

            service.excluirTreino(planoId, treinoId);

            assertThat(plano.getVolumePlanejadoKm()).isEqualByComparingTo("10");
        }
    }

    private TreinoPlanejadoAddDto dtoSimples(LocalDate dataTreino) {
        return new TreinoPlanejadoAddDto(
                "CONTINUO", dataTreino, null, null, null, null, null, null, null, null
        );
    }

    private PlanoSemanal criarPlano(PlanoReviewStatus reviewStatus) {
        PlanoSemanal plano = new PlanoSemanal();
        plano.setId(planoId);
        plano.setReviewStatus(reviewStatus);
        return plano;
    }

    /** Entidade com o tipoEtapa do DTO — o mapper real faz isso; aqui só o suficiente para asserir. */
    private EtapaTreino etapaComTipo(EtapaInputDto dto) {
        EtapaTreino etapa = new EtapaTreino();
        etapa.setTipoEtapa(dto.tipoEtapa());
        etapa.setDuracaoMin(dto.duracaoMin());
        return etapa;
    }

    private TreinoPlanejado criarTreino(PlanoSemanal plano) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setId(treinoId);
        treino.setTenantId(tenantId);
        treino.setPlanoSemanal(plano);
        treino.setDiaSemana(DiaSemana.SEGUNDA);
        treino.setTipoTreino(TipoTreino.CONTINUO);
        treino.setDuracaoMin(Duration.ofMinutes(60));
        treino.setDistanciaKm(BigDecimal.valueOf(10.0));
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setDataTreino(LocalDate.now().plusDays(1));
        return treino;
    }

    /** Espelha o {@link EtapaMapper} real nos campos que o teste observa. */
    private EtapaTreino etapaDe(EtapaInputDto dto) {
        EtapaTreino etapa = new EtapaTreino();
        etapa.setTipoEtapa(dto.tipoEtapa());
        etapa.setDescricaoEtapa(dto.descricaoEtapa());
        etapa.setDuracaoMin(dto.duracaoMin());
        etapa.setDuracaoSeg(dto.duracaoSeg());
        etapa.setFcAlvoEtapa(dto.fcAlvoEtapa());
        etapa.setRitmoAlvo(dto.ritmoAlvo());
        etapa.setAlvoPrimario(dto.alvoPrimario());
        return etapa;
    }

    private TreinoPlanejadoOutputDto outputStub() {
        return new TreinoPlanejadoOutputDto(
                UUID.randomUUID(), null, null, null, TipoTreino.CONTINUO, null, null, null, null,
                null, null, null, null, null, null, null, null, null, false,
                false, null, TreinoExecucaoStatus.PENDENTE, null, null, null, null, null, null,
                null, null
        ,
                false, null, null, null, null);
    }

    private TreinoPlanejadoOutputDto outputStub(UUID id, boolean editadoPeloCoach) {
        return new TreinoPlanejadoOutputDto(
                id, null, null, null, TipoTreino.CONTINUO, null, null, "60:00", 10.0,
                null, null, null, null, null, null, 55, null, null, editadoPeloCoach,
                false, null, TreinoExecucaoStatus.PENDENTE, null, null, null, null, null, null,
                null, null
        ,
                false, null, null, null, null);
    }
}
