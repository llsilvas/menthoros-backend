package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.enums.AlvoPrimario;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.dto.MatchingScoreResult;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.security.AuthenticatedPrincipalResolver;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import br.com.menthoros.backend.services.ManualReconciliationService;
import br.com.menthoros.backend.services.MatchingScoreCalculator;
import br.com.menthoros.backend.services.TreinoService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.services.helper.EtapaAlvoResolver;
import br.com.menthoros.backend.services.helper.IntervalsIcuFcAlvoResolver;
import br.com.menthoros.backend.services.helper.PartialProposalResolver;
import br.com.menthoros.backend.services.helper.ZonaTreinoService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AtletaTreinoHojeServiceImpl")
class AtletaTreinoHojeServiceImplTest {

    /** 03:50Z do dia 27 = 23:50 do dia 26 em Manaus — "hoje" do atleta é 26. */
    private static final Instant MADRUGADA_UTC = Instant.parse("2026-08-27T03:50:00Z");
    private static final LocalDate HOJE_DO_ATLETA = LocalDate.of(2026, 8, 26);
    private static final String SUB_ATLETA = "sub-do-jwt-do-atleta";

    @Mock private AtletaRepository atletaRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private TreinoService treinoService;
    @Mock private EntityManager entityManager;
    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private ManualReconciliationService manualReconciliationService;
    @Mock private MatchingScoreCalculator matchingScoreCalculator;
    @Mock private ActivityTypeCompatibilityMatrix activityTypeCompatibilityMatrix;
    @Mock private AuthenticatedPrincipalResolver principalResolver;
    @Mock private PartialProposalResolver partialProposalResolver;

    private AtletaTreinoHojeServiceImpl service;
    private SimpleMeterRegistry meterRegistry;
    private UUID tenantId;
    private UUID atletaId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        atleta = Atleta.builder().id(atletaId).fcLimiar(170).timezone("America/Manaus").build();
        Clock clock = Clock.fixed(MADRUGADA_UTC, ZoneOffset.UTC);
        meterRegistry = new SimpleMeterRegistry();
        service = new AtletaTreinoHojeServiceImpl(
                atletaRepository, treinoPlanejadoRepository,
                new AtletaHojeResolver(clock),
                new EtapaAlvoResolver(new IntervalsIcuFcAlvoResolver(new ZonaTreinoService())),
                meterRegistry, treinoService, entityManager, treinoRealizadoRepository,
                manualReconciliationService, matchingScoreCalculator, activityTypeCompatibilityMatrix,
                principalResolver, partialProposalResolver);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("devolve o planejado de hoje (fuso do atleta) com etapas e alvos resolvidos")
    void treinoDeHoje() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        TreinoPlanejado tp = planejado(HOJE_DO_ATLETA);
        tp.setEtapas(List.of(
                EtapaTreino.builder().ordem(1).tipoEtapa("AQUECIMENTO").duracaoMin(10).build(),
                EtapaTreino.builder().ordem(2).tipoEtapa("INTERVALADO").duracaoMin(4)
                        .fcAlvoEtapa("85-89%").ritmoAlvo("4:30-4:45").build()));
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of(tp));

        TreinoHojeDto dto = service.getTreinoHoje(atletaId).orElseThrow();

        assertThat(dto.hoje()).isEqualTo(HOJE_DO_ATLETA);
        assertThat(dto.id()).isEqualTo(tp.getId());
        assertThat(dto.tipoTreino()).isEqualTo("INTERVALADO");
        assertThat(dto.duracaoMin()).isEqualTo(45);
        assertThat(dto.statusTreino()).isEqualTo("PENDENTE");
        assertThat(dto.etapas()).hasSize(2);
        assertThat(dto.etapas().get(0).alvoPrimario()).isEqualTo(AlvoPrimario.NENHUM);
        assertThat(dto.etapas().get(1).alvoPrimario()).isEqualTo(AlvoPrimario.FC);
        assertThat(dto.etapas().get(1).textoSecundario()).isEqualTo("4:30-4:45");
    }

    @Test
    @DisplayName("alvoPrimario=PACE explícito chega à tela do atleta mesmo com FC preenchida")
    void paceExplicitoComFcPreenchida() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        TreinoPlanejado tp = planejado(HOJE_DO_ATLETA);
        tp.setEtapas(List.of(
                EtapaTreino.builder().ordem(1).tipoEtapa("INTERVALADO").duracaoMin(4)
                        .fcAlvoEtapa("85-89%").ritmoAlvo("4:30-4:45").alvoPrimario(AlvoPrimario.PACE).build()));
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of(tp));

        TreinoHojeDto dto = service.getTreinoHoje(atletaId).orElseThrow();

        assertThat(dto.etapas().get(0).alvoPrimario()).isEqualTo(AlvoPrimario.PACE);
        assertThat(dto.etapas().get(0).paceAlvo()).isEqualTo("4:30-4:45");
    }

    @Test
    @DisplayName("sem planejado hoje → vazio")
    void semTreinoHoje() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of());

        assertThat(service.getTreinoHoje(atletaId)).isEmpty();
    }

    @Test
    @DisplayName("treino sem etapas → lista omitida (null), duração zero → omitida")
    void semEtapas() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        TreinoPlanejado tp = planejado(HOJE_DO_ATLETA);
        tp.setDuracaoMin(Duration.ZERO);
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of(tp));

        TreinoHojeDto dto = service.getTreinoHoje(atletaId).orElseThrow();

        assertThat(dto.etapas()).isNull();
        assertThat(dto.duracaoMin()).isNull();
    }

    @Test
    @DisplayName("atleta fora do tenant → 404 antes de qualquer leitura de plano")
    void atletaForaDoTenant() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getTreinoHoje(atletaId)).isInstanceOf(DomainNotFoundException.class);
        verify(treinoPlanejadoRepository, never()).findByAtletaIdAndDataBetween(any(), any(), any());
        verify(treinoPlanejadoRepository, never()).findVisiveisParaAtletaNoPeriodo(any(), any(), any(), any());
    }

    @Test
    @DisplayName("treino pulado expõe motivo e carimbo")
    void treinoPuladoExpoeMotivo() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        TreinoPlanejado tp = planejado(HOJE_DO_ATLETA);
        tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
        tp.setMotivoPulo(MotivoPulo.DOR);
        tp.setPuladoEm(LocalDateTime.of(2026, 8, 26, 22, 0));
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of(tp));

        TreinoHojeDto dto = service.getTreinoHoje(atletaId).orElseThrow();

        assertThat(dto.statusTreino()).isEqualTo("PERDIDO");
        assertThat(dto.motivoPulo()).isEqualTo("DOR");
        assertThat(dto.puladoEm()).isEqualTo(LocalDateTime.of(2026, 8, 26, 22, 0));
    }

    @Nested
    @DisplayName("pularHoje")
    class PularHoje {

        @Test
        @DisplayName("marca PERDIDO com motivo e carimbo, sem criar realizado")
        void pulaComMotivo() {
            TreinoPlanejado tp = hojeVisivel();
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            TreinoHojeDto dto = service.pularHoje(atletaId, MotivoPulo.SEM_TEMPO);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.SEM_TEMPO);
            // clock fixo em 03:50Z; o carimbo é LocalDateTime no fuso do atleta (23:50 em Manaus)
            assertThat(tp.getPuladoEm()).isEqualTo(LocalDateTime.of(2026, 8, 26, 23, 50));
            assertThat(dto.statusTreino()).isEqualTo("PERDIDO");
            assertThat(dto.motivoPulo()).isEqualTo("SEM_TEMPO");
            verify(treinoPlanejadoRepository).save(tp);
            assertThat(meterRegistry.get("atleta_treino_pulo_total").counter().count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("2.9/Q10: segundo pulo do mesmo treino troca o motivo e mantém o primeiro carimbo")
        void segundoPuloMantemCarimbo() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            tp.setMotivoPulo(MotivoPulo.SEM_TEMPO);
            LocalDateTime primeiro = LocalDateTime.of(2026, 8, 26, 7, 0);
            tp.setPuladoEm(primeiro);
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            service.pularHoje(atletaId, MotivoPulo.DOR);

            assertThat(tp.getPuladoEm()).isEqualTo(primeiro);
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
        }

        @Test
        @DisplayName("motivo é opcional")
        void pulaSemMotivo() {
            TreinoPlanejado tp = hojeVisivel();
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            TreinoHojeDto dto = service.pularHoje(atletaId, null);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getMotivoPulo()).isNull();
            assertThat(tp.getPuladoEm()).isNotNull();
            assertThat(dto.motivoPulo()).isNull();
        }

        @Test
        @DisplayName("sem treino hoje → regra de negócio (422)")
        void semTreinoHoje() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                    .thenReturn(List.of());

            assertThatThrownBy(() -> service.pularHoje(atletaId, MotivoPulo.CANSADO))
                    .isInstanceOf(DomainRuleViolationException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("treino já REALIZADO não pode ser pulado (422), nada muda")
        void jaRealizado() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.REALIZADO);

            assertThatThrownBy(() -> service.pularHoje(atletaId, MotivoPulo.DOR))
                    .isInstanceOf(DomainRuleViolationException.class);
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.REALIZADO);
            assertThat(tp.getMotivoPulo()).isNull();
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @ParameterizedTest
        @EnumSource(value = TreinoExecucaoStatus.class, names = {"PARCIAL", "REALIZADO"})
        @DisplayName("D18: trava e relê antes de avaliar; o estado commitado por outro escritor vale (422), nada muda")
        void travaAntesDeAvaliar(TreinoExecucaoStatus commitado) {
            TreinoPlanejado tp = hojeVisivel();
            doAnswer(inv -> {
                tp.setStatusTreino(commitado);
                return null;
            }).when(entityManager).refresh(tp);

            assertThatThrownBy(() -> service.pularHoje(atletaId, MotivoPulo.DOR))
                    .isInstanceOf(DomainRuleViolationException.class);
            InOrder ordem = inOrder(treinoPlanejadoRepository, entityManager);
            ordem.verify(treinoPlanejadoRepository).lockRow(tp.getId(), tenantId);
            ordem.verify(entityManager).refresh(tp);
            assertThat(tp.getMotivoPulo()).isNull();
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("atleta fora do tenant → 404, nada lido nem salvo")
        void tenant() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.pularHoje(atletaId, MotivoPulo.DOR))
                    .isInstanceOf(DomainNotFoundException.class);
            verify(treinoPlanejadoRepository, never()).findByAtletaIdAndDataBetween(any(), any(), any());
            verify(treinoPlanejadoRepository, never()).findVisiveisParaAtletaNoPeriodo(any(), any(), any(), any());
            verify(treinoPlanejadoRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("concluirHoje")
    class ConcluirHoje {

        @Test
        @DisplayName("1.1/C1: PENDENTE trava, relê, cria o realizado vinculado e devolve REALIZADO com o id")
        void pendenteConclui() {
            TreinoPlanejado tp = hojeVisivel();
            TreinoRealizado criado = realizado();
            when(treinoService.registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA)).thenAnswer(inv -> {
                tp.setStatusTreino(TreinoExecucaoStatus.REALIZADO);
                tp.setTreinoRealizado(criado);
                return criado;
            });

            TreinoHojeDto dto = service.concluirHoje(atletaId);

            assertThat(dto.statusTreino()).isEqualTo("REALIZADO");
            assertThat(dto.treinoRealizadoId()).isEqualTo(criado.getId());
            assertThat(dto.fracaoExecucao()).isNull();
            InOrder ordem = inOrder(treinoPlanejadoRepository, entityManager, treinoService);
            ordem.verify(treinoPlanejadoRepository).findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA);
            ordem.verify(treinoPlanejadoRepository).lockRow(tp.getId(), tenantId);
            ordem.verify(entityManager).refresh(tp);
            ordem.verify(treinoService).registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA);
        }

        @ParameterizedTest
        @EnumSource(value = TreinoExecucaoStatus.class, names = {"REALIZADO", "CONCLUIDO"})
        @DisplayName("N2/1.4: já fechado com vínculo devolve 200 idempotente com o realizado existente")
        void idempotente(TreinoExecucaoStatus status) {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(status);
            TreinoRealizado existente = realizado();
            tp.setTreinoRealizado(existente);

            TreinoHojeDto dto = service.concluirHoje(atletaId);

            assertThat(dto.treinoRealizadoId()).isEqualTo(existente.getId());
            verifyNoInteractions(treinoService);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("REALIZADO sem vínculo (legado) → 422 \"Treino já realizado\"")
        void realizadoLegado() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.REALIZADO);

            assertThatThrownBy(() -> service.concluirHoje(atletaId))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Treino já realizado");
            verifyNoInteractions(treinoService);
        }

        @Test
        @DisplayName("C3: PARCIAL → 422, o atleta não promove o próprio parcial")
        void parcialRecusado() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
            tp.setFracaoExecucao(new BigDecimal("0.500"));

            assertThatThrownBy(() -> service.concluirHoje(atletaId))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Execução parcial já declarada");
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
            verifyNoInteractions(treinoService);
        }

        @Test
        @DisplayName("C3/N3: PERDIDO (pulado) → 422 \"Treino marcado como não feito\"")
        void perdidoRecusado() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            tp.setMotivoPulo(MotivoPulo.DOR);

            assertThatThrownBy(() -> service.concluirHoje(atletaId))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Treino marcado como não feito");
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
            verifyNoInteractions(treinoService);
        }

        @Test
        @DisplayName("C4/N1: sem treino visível hoje → 422, sem trava nem escrita")
        void semTreinoVisivel() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                    .thenReturn(List.of());

            assertThatThrownBy(() -> service.concluirHoje(atletaId))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Não há treino planejado para hoje");
            verify(treinoPlanejadoRepository, never()).lockRow(any(), any());
            verifyNoInteractions(treinoService, entityManager);
        }

        @Test
        @DisplayName("D18: planejado sumiu entre a leitura e a trava → 409, sem refresh nem escrita")
        void linhaSumiu() {
            TreinoPlanejado tp = hojeVisivel();
            when(treinoPlanejadoRepository.lockRow(tp.getId(), tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.concluirHoje(atletaId)).isInstanceOf(DomainConflictException.class);
            verifyNoInteractions(treinoService, entityManager);
        }

        @Test
        @DisplayName("atleta fora do tenant → 404 antes de qualquer leitura")
        void tenant() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.concluirHoje(atletaId)).isInstanceOf(DomainNotFoundException.class);
            verifyNoInteractions(treinoPlanejadoRepository, treinoService, entityManager);
        }
    }

    @Nested
    @DisplayName("concluirHoje com avulso no dia (D22)")
    class ConcluirComAvulso {

        @ParameterizedTest
        @EnumSource(value = ReconciliationStatus.class, names = {"AMBIGUO", "NAO_PLANEJADO", "PENDENTE"})
        @DisplayName("1.29/1.5/N14: vincula o avulso elegível em vez de criar realizado")
        void vinculaAvulso(ReconciliationStatus status) {
            TreinoPlanejado tp = hojeVisivel();
            vinculoReal();
            TreinoRealizado avulso = avulso(status, "SYSTEM", LocalDateTime.of(2026, 8, 26, 7, 0));
            avulsosDoDia(avulso);
            when(activityTypeCompatibilityMatrix.isCompatible(avulso.getTipoTreino(), tp.getTipoTreino())).thenReturn(true);

            TreinoHojeDto dto = service.concluirHoje(atletaId);

            assertThat(dto.treinoRealizadoId()).isEqualTo(avulso.getId());
            verify(treinoService, never()).registrarConclusaoDoPlanejado(any(), any(), any());
            InOrder ordem = inOrder(treinoPlanejadoRepository, treinoRealizadoRepository, entityManager,
                    treinoService, manualReconciliationService);
            ordem.verify(treinoPlanejadoRepository).lockRow(tp.getId(), tenantId);
            ordem.verify(treinoRealizadoRepository).lockRow(avulso.getId(), tenantId);
            ordem.verify(entityManager).refresh(avulso);
            ordem.verify(treinoService).vincularPlanejado(tp, avulso);
            ordem.verify(manualReconciliationService)
                    .registrarVinculoPorConclusao(avulso.getId(), tp.getId(), tenantId, SUB_ATLETA);
            verifyNoInteractions(matchingScoreCalculator);
        }

        @Test
        @DisplayName("D22: avulso vinculado por outro escritor antes da trava → cria o realizado do prescrito")
        void avulsoVinculadoNaCorrida() {
            TreinoPlanejado tp = hojeVisivel();
            TreinoRealizado avulso = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 7, 0));
            avulsosDoDia(avulso);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            // lenient: o refresh também é chamado no planejado, com outro argumento.
            lenient().doAnswer(inv -> {
                avulso.setTreinoPlanejado(planejado(HOJE_DO_ATLETA.minusDays(1)));
                return null;
            }).when(entityManager).refresh(avulso);

            service.concluirHoje(atletaId);

            verify(treinoService).registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA);
            verify(treinoService, never()).vincularPlanejado(any(), any());
            verifyNoInteractions(manualReconciliationService);
        }

        @Test
        @DisplayName("D22: avulso apagado antes da trava → cria o realizado do prescrito, sem refresh do avulso")
        void avulsoSumiuNaCorrida() {
            TreinoPlanejado tp = hojeVisivel();
            TreinoRealizado avulso = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 7, 0));
            avulsosDoDia(avulso);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(treinoRealizadoRepository.lockRow(avulso.getId(), tenantId)).thenReturn(Optional.empty());

            service.concluirHoje(atletaId);

            verify(treinoService).registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA);
            verify(entityManager, never()).refresh(avulso);
            verifyNoInteractions(manualReconciliationService);
        }

        @Test
        @DisplayName("1.30/N14b: com dois elegíveis vincula o de maior score")
        void maiorScore() {
            TreinoPlanejado tp = hojeVisivel();
            vinculoReal();
            TreinoRealizado baixo = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 6, 0));
            TreinoRealizado alto = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 9, 0));
            avulsosDoDia(baixo, alto);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(matchingScoreCalculator.calculate(baixo, tp, atleta)).thenReturn(score("0.40"));
            when(matchingScoreCalculator.calculate(alto, tp, atleta)).thenReturn(score("0.90"));

            assertThat(service.concluirHoje(atletaId).treinoRealizadoId()).isEqualTo(alto.getId());
            verify(treinoService, never()).vincularPlanejado(tp, baixo);
        }

        @Test
        @DisplayName("1.30/N14b: score empatado vence o criadoEm mais antigo")
        void empateCriadoEm() {
            TreinoPlanejado tp = hojeVisivel();
            vinculoReal();
            TreinoRealizado novo = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 9, 0));
            TreinoRealizado antigo = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 6, 0));
            avulsosDoDia(novo, antigo);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(matchingScoreCalculator.calculate(any(), any(), any())).thenReturn(score("0.70"));

            assertThat(service.concluirHoje(atletaId).treinoRealizadoId()).isEqualTo(antigo.getId());
        }

        @Test
        @DisplayName("1.30/N14b: score e criadoEm empatados vence o menor id")
        void empateId() {
            TreinoPlanejado tp = hojeVisivel();
            vinculoReal();
            LocalDateTime mesmo = LocalDateTime.of(2026, 8, 26, 7, 0);
            TreinoRealizado a = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", mesmo);
            TreinoRealizado b = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", mesmo);
            a.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));
            b.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
            avulsosDoDia(a, b);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(matchingScoreCalculator.calculate(any(), any(), any())).thenReturn(score("0.70"));

            assertThat(service.concluirHoje(atletaId).treinoRealizadoId()).isEqualTo(b.getId());
        }

        @Test
        @DisplayName("1.30/N14c: tipo incompatível não é elegível → cria realizado novo, avulso intacto")
        void tipoIncompativel() {
            TreinoPlanejado tp = hojeVisivel();
            TreinoRealizado avulso = avulso(ReconciliationStatus.AMBIGUO, "SYSTEM", LocalDateTime.of(2026, 8, 26, 7, 0));
            avulsosDoDia(avulso);
            when(activityTypeCompatibilityMatrix.isCompatible(avulso.getTipoTreino(), tp.getTipoTreino())).thenReturn(false);

            service.concluirHoje(atletaId);

            verify(treinoService).registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA);
            verify(treinoService, never()).vincularPlanejado(any(), any());
            verifyNoInteractions(manualReconciliationService);
            assertThat(avulso.getReconciliationStatus()).isEqualTo(ReconciliationStatus.AMBIGUO);
        }

        @Test
        @DisplayName("1.30/N14c: NAO_PLANEJADO triado pelo treinador não é elegível → cria realizado novo")
        void triadoPeloTreinador() {
            TreinoPlanejado tp = hojeVisivel();
            TreinoRealizado avulso = avulso(ReconciliationStatus.NAO_PLANEJADO, UUID.randomUUID().toString(),
                    LocalDateTime.of(2026, 8, 26, 7, 0));
            avulsosDoDia(avulso);
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            service.concluirHoje(atletaId);

            verify(treinoService).registrarConclusaoDoPlanejado(atleta, tp, HOJE_DO_ATLETA);
            verifyNoInteractions(manualReconciliationService);
        }

        @Test
        @DisplayName("1.31/N15: parcial não consulta nem vincula avulsos")
        void parcialNaoVincula() {
            TreinoPlanejado tp = hojeVisivel();
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(null, 20));

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            verifyNoInteractions(treinoRealizadoRepository, manualReconciliationService, treinoService);
        }

        private void vinculoReal() {
            org.mockito.Mockito.doAnswer(inv -> {
                TreinoPlanejado planejado = inv.getArgument(0);
                planejado.setTreinoRealizado(inv.getArgument(1));
                return null;
            }).when(treinoService).vincularPlanejado(any(), any());
        }

        private void avulsosDoDia(TreinoRealizado... avulsos) {
            when(treinoRealizadoRepository.findAvulsosDoDia(atletaId, tenantId, HOJE_DO_ATLETA)).thenReturn(List.of(avulsos));
            // lenient: os casos sem elegível não chegam à trava do avulso nem ao ator.
            lenient().when(treinoRealizadoRepository.lockRow(any(), eq(tenantId)))
                    .thenAnswer(inv -> Optional.of(inv.<UUID>getArgument(0)));
            lenient().when(principalResolver.getCurrentSubject()).thenReturn(SUB_ATLETA);
        }

        private TreinoRealizado avulso(ReconciliationStatus status, String reconciledBy, LocalDateTime criadoEm) {
            TreinoRealizado tr = realizado();
            tr.setTipoTreino(TipoTreino.CONTINUO);
            tr.setReconciliationStatus(status);
            tr.setReconciledBy(reconciledBy);
            tr.setCriadoEm(criadoEm);
            return tr;
        }

        private MatchingScoreResult score(String overall) {
            BigDecimal v = new BigDecimal(overall);
            return new MatchingScoreResult(v, v, v, v);
        }
    }

    @Nested
    @DisplayName("declararParcialHoje")
    class DeclararParcialHoje {

        @Test
        @DisplayName("1.3/C2/A3: por etapas, 2 de 4 → PARCIAL 0.500, sem criar realizado (1.16)")
        void porEtapas() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(4));
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            TreinoHojeDto dto = service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(2, null));

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500").hasScaleOf(3);
            assertThat(tp.getTreinoRealizado()).isNull();
            assertThat(dto.statusTreino()).isEqualTo("PARCIAL");
            assertThat(dto.fracaoExecucao()).isEqualByComparingTo("0.5");
            assertThat(dto.treinoRealizadoId()).isNull();
            verifyNoInteractions(treinoService);
            InOrder ordem = inOrder(treinoPlanejadoRepository, entityManager);
            ordem.verify(treinoPlanejadoRepository).lockRow(tp.getId(), tenantId);
            ordem.verify(entityManager).refresh(tp);
            ordem.verify(treinoPlanejadoRepository).save(tp);
        }

        @Test
        @DisplayName("1.3/A3b: sem etapas usa a duração, 30 de 60 min → 0.500; etapas ignoradas")
        void porDuracao() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setDuracaoMin(Duration.ofMinutes(60));
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(7, 30));

            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
        }

        @Test
        @DisplayName("1/3 de etapas arredonda HALF_UP em escala 3 → 0.333")
        void arredonda() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(3));
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(1, null));

            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.333");
        }

        @Test
        @DisplayName("1.3/N10: sem etapas e prescrito zero → PARCIAL com fração nula, corpo vazio aceito")
        void prescritoZero() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setDuracaoMin(Duration.ZERO);
            when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);

            TreinoHojeDto dto = service.declararParcialHoje(atletaId, null);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(tp.getFracaoExecucao()).isNull();
            assertThat(dto.fracaoExecucao()).isNull();
        }

        @ParameterizedTest(name = "etapasConcluidas={0} de 4")
        @CsvSource({"0", "4", "5", "-1"})
        @DisplayName("1.16/C3: fração fora de (0, 1) por etapas → 422, nada salvo")
        void etapasForaDoIntervalo(int concluidas) {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(4));

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(concluidas, null)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Fração fora de (0, 1)");
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
            assertThat(tp.getFracaoExecucao()).isNull();
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @ParameterizedTest(name = "duracaoFeitaMin={0} de 60")
        @CsvSource({"0", "60", "90"})
        @DisplayName("C3: duração feita 0 ou ≥ prescrita → 422")
        void duracaoForaDoIntervalo(int feita) {
            TreinoPlanejado tp = hojeVisivel();
            tp.setDuracaoMin(Duration.ofMinutes(60));

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(null, feita)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Fração fora de (0, 1)");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("C3: com etapas e sem etapasConcluidas → 422 \"Informe etapas concluídas\"")
        void semEtapasConcluidas() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(4));

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(null, 30)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Informe etapas concluídas");
        }

        @Test
        @DisplayName("C3: sem etapas, com duração e sem duracaoFeitaMin → 422 \"Informe a duração feita\"")
        void semDuracaoFeita() {
            hojeVisivel();

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, null))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Informe a duração feita");
        }

        @Test
        @DisplayName("C5: PARCIAL com a mesma fração → 200 idempotente, sem regravar")
        void mesmaFracaoIdempotente() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(4));
            tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
            tp.setFracaoExecucao(new BigDecimal("0.500"));

            TreinoHojeDto dto = service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(2, null));

            assertThat(dto.fracaoExecucao()).isEqualByComparingTo("0.5");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("C3: PARCIAL com outra fração → 422, fração preservada")
        void outraFracao() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setEtapas(etapas(4));
            tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
            tp.setFracaoExecucao(new BigDecimal("0.500"));

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(3, null)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Execução parcial já declarada");
            assertThat(tp.getFracaoExecucao()).isEqualByComparingTo("0.500");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("C3: PERDIDO → 422")
        void perdido() {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(null, 10)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Treino marcado como não feito");
        }

        @ParameterizedTest
        @EnumSource(value = TreinoExecucaoStatus.class, names = {"REALIZADO", "CONCLUIDO"})
        @DisplayName("C3: já realizado → 422 \"Treino já realizado\"")
        void jaRealizado(TreinoExecucaoStatus status) {
            TreinoPlanejado tp = hojeVisivel();
            tp.setStatusTreino(status);
            tp.setTreinoRealizado(realizado());

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(null, 10)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Treino já realizado");
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("C4: sem treino visível hoje → 422")
        void semTreino() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                    .thenReturn(List.of());

            assertThatThrownBy(() -> service.declararParcialHoje(atletaId, new ExecucaoParcialInputDto(1, null)))
                    .isInstanceOf(DomainRuleViolationException.class).hasMessageContaining("Não há treino planejado para hoje");
            verify(treinoPlanejadoRepository, never()).save(any());
        }
    }

    private TreinoPlanejado hojeVisivel() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        TreinoPlanejado tp = planejado(HOJE_DO_ATLETA);
        when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE_DO_ATLETA, HOJE_DO_ATLETA))
                .thenReturn(List.of(tp));
        when(treinoPlanejadoRepository.lockRow(tp.getId(), tenantId)).thenReturn(Optional.of(tp.getId()));
        return tp;
    }

    private List<EtapaTreino> etapas(int n) {
        return java.util.stream.IntStream.rangeClosed(1, n)
                .mapToObj(i -> EtapaTreino.builder().ordem(i).tipoEtapa("INTERVALADO").duracaoMin(4).build())
                .toList();
    }

    private TreinoRealizado realizado() {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setId(UUID.randomUUID());
        return tr;
    }

    private TreinoPlanejado planejado(LocalDate data) {
        TreinoPlanejado tp = new TreinoPlanejado();
        tp.setId(UUID.randomUUID());
        tp.setDataTreino(data);
        tp.setTipoTreino(TipoTreino.INTERVALADO);
        tp.setDescricao("2x(4' forte)");
        tp.setDuracaoMin(Duration.ofMinutes(45));
        tp.setZonaAlvo("Z4");
        tp.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        tp.setAtleta(atleta);
        return tp;
    }
}
