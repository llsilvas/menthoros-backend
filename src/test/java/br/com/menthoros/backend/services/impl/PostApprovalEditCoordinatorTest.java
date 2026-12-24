package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.enums.WorkoutEditReason;
import br.com.menthoros.backend.events.WorkoutEditedAfterApprovalEvent;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.repository.IntegracaoExternaRepository;
import br.com.menthoros.backend.services.GarminConnectionService;
import br.com.menthoros.backend.services.helper.ApprovedWorkoutEditPolicy;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.services.helper.IntervalsIcuWorkoutConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostApprovalEditCoordinatorTest {

    private static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");
    private static final Instant AGORA = Instant.parse("2026-11-04T15:00:00Z");
    private static final LocalDate HOJE = LocalDate.of(2026, 11, 4);

    @Mock private AtletaHojeResolver atletaHojeResolver;
    @Mock private IntegracaoExternaRepository integracaoExternaRepository;
    @Mock private GarminConnectionService garminConnectionService;
    @Mock private IntervalsIcuWorkoutConverter converter;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private PostApprovalEditRecorder recorder;

    private PostApprovalEditCoordinator coordinator;
    private final Clock clock = Clock.fixed(AGORA, FUSO);
    private final UUID tenantId = UUID.randomUUID();
    private Atleta atleta;
    private PlanoSemanal plano;

    @BeforeEach
    void setUp() {
        coordinator = new PostApprovalEditCoordinator(atletaHojeResolver, new ApprovedWorkoutEditPolicy(),
                integracaoExternaRepository, garminConnectionService, converter, eventPublisher, recorder, clock);
        atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        plano = new PlanoSemanal();
        plano.setId(UUID.randomUUID());
        plano.setAtleta(atleta);
    }

    @Nested
    @DisplayName("checkBeforePatch")
    class CheckBeforePatch {

        @Test
        @DisplayName("treino pendente de amanhã passa")
        void amanhaPassa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);

            when(recorder.snapshot(any())).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(1)))).isEqualTo("{antes}");
        }

        @Test
        @DisplayName("treino realizado: 422 (CA2)")
        void realizadoRecusa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(false);
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusTreino(TreinoExecucaoStatus.REALIZADO);

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("realizado");
        }

        @Test
        @DisplayName("treino de ontem no fuso do atleta: 422 (CA3)")
        void ontemRecusa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(false);

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino(HOJE.minusDays(1))))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("passado");
        }

        @Test
        @DisplayName("treino de hoje com conexão revogada conta como relógio: 422 (CA3a)")
        void hojeComConexaoRevogadaRecusa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            IntegracaoExterna revogada = new IntegracaoExterna();
            revogada.setAtivo(false);
            when(integracaoExternaRepository.findFirstByAtletaIdAndPlataformaInAndTenantIdOrderByAtivoDescAtualizadoEmDesc(
                    atleta.getId(), List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                    .thenReturn(Optional.of(revogada));

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino(HOJE)))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("relógio");
        }

        @Test
        @DisplayName("treino de hoje de atleta que nunca conectou passa (CA3a)")
        void hojeSemRelogioPassa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(false);

            when(recorder.snapshot(any())).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino(HOJE))).isEqualTo("{antes}");
        }

        @Test
        @DisplayName("SINCRONIZANDO dentro da janela: 409 (CA3c)")
        void sincronizandoRecenteConflita() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZANDO);
            treino.setUltimaTentativaSincronizacao(agoraLocal().minusMinutes(1));

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino))
                    .isInstanceOf(DomainConflictException.class)
                    .hasMessageContaining("andamento");
        }

        @Test
        @DisplayName("SINCRONIZANDO preso além da janela não bloqueia (R3)")
        void sincronizandoPresoPassa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZANDO);
            treino.setUltimaTentativaSincronizacao(agoraLocal().minus(TreinoPlanejado.JANELA_SINCRONIZANDO));

            when(recorder.snapshot(treino)).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino)).isEqualTo("{antes}");
        }

        @Test
        @DisplayName("AGUARDANDO_RETRY recente não bloqueia: segunda edição seguida passa")
        void aguardandoRetryPassa() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.AGUARDANDO_RETRY);
            treino.setUltimaTentativaSincronizacao(agoraLocal());

            when(recorder.snapshot(treino)).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino)).isEqualTo("{antes}");
        }
    }

    @Nested
    @DisplayName("applyAfterPatch")
    class ApplyAfterPatch {

        @Test
        @DisplayName("com canal: reinicia a sincronização, mantém externalId, marca a edição e publica o evento (CA1)")
        void comCanal() {
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
            treino.setExternalId("123");
            when(converter.converter(treino)).thenReturn(Optional.of(exportavel()));
            when(garminConnectionService.conexaoDeCanal(atleta.getId(), tenantId))
                    .thenReturn(Optional.of(new IntegracaoExterna()));

            coordinator.applyAfterPatch(plano, treino, "{antes}", WorkoutEditReason.LOAD);

            assertThat(treino.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(treino.getTentativasSincronizacao()).isZero();
            assertThat(treino.getExternalId()).isEqualTo("123");
            assertThat(treino.getEditedAfterApprovalAt()).isEqualTo(AGORA);
            verify(recorder).record(plano, treino, "{antes}", WorkoutEditReason.LOAD, AGORA);
            ArgumentCaptor<WorkoutEditedAfterApprovalEvent> evento =
                    ArgumentCaptor.forClass(WorkoutEditedAfterApprovalEvent.class);
            verify(eventPublisher).publishEvent(evento.capture());
            assertThat(evento.getValue()).isEqualTo(new WorkoutEditedAfterApprovalEvent(
                    treino.getId(), plano.getId(), atleta.getId(), tenantId));
        }

        @Test
        @DisplayName("o registro vê o treino antes de reiniciar a sincronização: o 'depois' não mistura mudança de canal")
        void registraAntesDeReiniciarSincronizacao() {
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
            when(converter.converter(treino)).thenReturn(Optional.of(exportavel()));
            when(garminConnectionService.conexaoDeCanal(atleta.getId(), tenantId))
                    .thenReturn(Optional.of(new IntegracaoExterna()));
            StatusSincronizacao[] statusNoRegistro = new StatusSincronizacao[1];
            org.mockito.Mockito.doAnswer(inv -> {
                statusNoRegistro[0] = treino.getStatusSincronizacao();
                return null;
            }).when(recorder).record(plano, treino, "{antes}", null, AGORA);

            coordinator.applyAfterPatch(plano, treino, "{antes}", null);

            assertThat(statusNoRegistro[0]).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(treino.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
        }

        @Test
        @DisplayName("sem canal: marca a edição, não toca na sincronização e não publica (CA8)")
        void semCanal() {
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
            treino.setExternalId("123");
            treino.setTentativasSincronizacao(1);
            when(converter.converter(treino)).thenReturn(Optional.of(exportavel()));
            when(garminConnectionService.conexaoDeCanal(atleta.getId(), tenantId)).thenReturn(Optional.empty());

            coordinator.applyAfterPatch(plano, treino, "{antes}", WorkoutEditReason.LOAD);

            assertThat(treino.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(treino.getTentativasSincronizacao()).isEqualTo(1);
            assertThat(treino.getEditedAfterApprovalAt()).isEqualTo(AGORA);
            verify(recorder).record(plano, treino, "{antes}", WorkoutEditReason.LOAD, AGORA);
            verify(eventPublisher, never()).publishEvent(any());
        }

        @Test
        @DisplayName("resultado não exportável: 422 sem tocar na sincronização nem publicar (CA3b)")
        void naoExportavelRecusa() {
            TreinoPlanejado treino = treino(HOJE.plusDays(1));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
            when(converter.converter(treino)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> coordinator.applyAfterPatch(plano, treino, "{antes}", null))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("relógio");

            assertThat(treino.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(treino.getEditedAfterApprovalAt()).isNull();
            verifyNoInteractions(garminConnectionService, eventPublisher, recorder);
        }
    }

    @Nested
    @DisplayName("checkBeforePatch com data de destino (coach-alterar-data-treino)")
    class CheckBeforePatchDestino {

        @BeforeEach
        void hoje() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
        }

        @Test
        @DisplayName("destino no passado é recusado antes de qualquer mutação")
        void destinoPassadoRecusa() {
            stubRelogio(false);

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(2)), HOJE.minusDays(1)))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Nova data");
            verify(recorder, never()).snapshot(any());
        }

        @Test
        @DisplayName("destino hoje com relógio é recusado como a origem seria")
        void destinoHojeComRelogioRecusa() {
            stubRelogio(true);

            assertThatThrownBy(() -> coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(2)), HOJE))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Nova data");
        }

        @Test
        @DisplayName("destino hoje sem relógio passa")
        void destinoHojeSemRelogioPassa() {
            stubRelogio(false);
            when(recorder.snapshot(any())).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(2)), HOJE)).isEqualTo("{antes}");
        }

        @Test
        @DisplayName("destino futuro passa")
        void destinoFuturoPassa() {
            stubRelogio(true);
            when(recorder.snapshot(any())).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(1)), HOJE.plusDays(3)))
                    .isEqualTo("{antes}");
        }

        @Test
        @DisplayName("hoje é o do atleta, não o do servidor: servidor já em amanhã não recusa o destino de hoje")
        void hojeDoAtleta() {
            // AGORA (15:00Z) é 2026-11-05 em UTC+10, mas o atleta está em HOJE = 2026-11-04
            stubRelogio(false);
            when(recorder.snapshot(any())).thenReturn("{antes}");

            assertThat(coordinator.checkBeforePatch(plano, treino(HOJE.plusDays(1)), HOJE)).isEqualTo("{antes}");
        }

    }

    @Test
    @DisplayName("inalterado: snapshot igual ao anterior (CA7)")
    void inalterado() {
        TreinoPlanejado treino = treino(HOJE.plusDays(1));
        when(recorder.snapshot(treino)).thenReturn("{x}");

        assertThat(coordinator.inalterado(treino, "{x}")).isTrue();
        assertThat(coordinator.inalterado(treino, "{y}")).isFalse();
        assertThat(coordinator.inalterado(treino, null)).isFalse();
    }

    private void stubRelogio(boolean temConexao) {
        when(integracaoExternaRepository.findFirstByAtletaIdAndPlataformaInAndTenantIdOrderByAtivoDescAtualizadoEmDesc(
                atleta.getId(), List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                .thenReturn(temConexao ? Optional.of(new IntegracaoExterna()) : Optional.empty());
    }

    private LocalDateTime agoraLocal() {
        return LocalDateTime.now(clock);
    }

    private TreinoPlanejado treino(LocalDate data) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setId(UUID.randomUUID());
        treino.setTenantId(tenantId);
        treino.setPlanoSemanal(plano);
        treino.setAtleta(atleta);
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setDataTreino(data);
        return treino;
    }

    private static IntervalsIcuWorkoutConverter.ResultadoConversao exportavel() {
        return new IntervalsIcuWorkoutConverter.ResultadoConversao(null, false, false);
    }

    @Nested
    @DisplayName("reenvio pela Prova (fix-prova-treino-somente-leitura, D3)")
    class ReenvioPelaProva {

        private final IntervalsIcuWorkoutConverter conversorReal = new IntervalsIcuWorkoutConverter(
                new br.com.menthoros.backend.services.helper.IntervalsIcuFcAlvoResolver(
                        org.mockito.Mockito.mock(br.com.menthoros.backend.services.helper.ZonaTreinoService.class)));
        private PostApprovalEditCoordinator comConversorReal;

        @BeforeEach
        void prepara() {
            comConversorReal = new PostApprovalEditCoordinator(atletaHojeResolver, new ApprovedWorkoutEditPolicy(),
                    integracaoExternaRepository, garminConnectionService, conversorReal, eventPublisher, recorder, clock);
            when(recorder.snapshot(any())).thenReturn("{antes}");
        }

        private TreinoPlanejado prova(LocalDate data) {
            TreinoPlanejado treino = treino(data);
            treino.setAtleta(atleta);
            treino.setTipoTreino(br.com.menthoros.backend.enums.TipoTreino.PROVA);
            treino.setProva(new br.com.menthoros.backend.entity.Prova());
            treino.setDistanciaKm(new java.math.BigDecimal("10"));
            treino.setDuracaoMin(java.time.Duration.ofMinutes(50));
            treino.setDescricao("10K de teste");
            treino.setZonaAlvo("Zona 3-4");
            return treino;
        }

        private void stubCanal() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);
            when(garminConnectionService.conexaoDeCanal(atleta.getId(), tenantId))
                    .thenReturn(Optional.of(new IntegracaoExterna()));
        }

        private void atualizar(TreinoPlanejado treino, java.util.function.Consumer<TreinoPlanejado> mudanca) {
            var antes = comConversorReal.capturarAntesDaProva(treino);
            mudanca.accept(treino);
            comConversorReal.reenviarSeAProvaMudouORelogio(plano, treino, antes);
        }

        private void assertSemReenvio(TreinoPlanejado treino) {
            verifyNoInteractions(eventPublisher);
            verify(recorder, never()).record(any(), any(), any(), any(), any());
            assertThat(treino.getEditedAfterApprovalAt()).isNull();
        }

        @Test
        @DisplayName("P6: distância e nome alterados registram, reiniciam a sincronização e publicam o evento")
        void distanciaENomeReenviam() {
            stubCanal();
            TreinoPlanejado porDistancia = prova(HOJE.plusDays(2));
            atualizar(porDistancia, t -> t.setDistanciaKm(new java.math.BigDecimal("21.1")));
            TreinoPlanejado porNome = prova(HOJE.plusDays(2));
            atualizar(porNome, t -> t.setDescricao("Meia do Rio"));

            assertThat(porDistancia.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(porNome.getEditedAfterApprovalAt()).isEqualTo(AGORA);
            verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(any(WorkoutEditedAfterApprovalEvent.class));
        }

        @Test
        @DisplayName("P6: sem canal só marca e registra a edição")
        void semCanalSoMarca() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(false);
            when(garminConnectionService.conexaoDeCanal(atleta.getId(), tenantId)).thenReturn(Optional.empty());
            TreinoPlanejado treino = prova(HOJE.plusDays(2));

            atualizar(treino, t -> t.setDistanciaKm(new java.math.BigDecimal("21.1")));

            assertThat(treino.getEditedAfterApprovalAt()).isEqualTo(AGORA);
            verify(recorder).record(any(), any(), any(), any(), any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("P7: só o tempo objetivo (duração e ritmo) ou nada mudado não reenvia")
        void tempoObjetivoNaoReenvia() {
            TreinoPlanejado treino = prova(HOJE.plusDays(2));

            atualizar(treino, t -> {
                t.setDuracaoMin(java.time.Duration.ofMinutes(45));
                t.setRitmoAlvo("4:30");
            });

            assertSemReenvio(treino);
        }

        @Test
        @DisplayName("P7: dia passado, hoje com relógio, PERDIDO e prova sem distância nem tempo não reenviam")
        void foraDaJanelaNaoReenvia() {
            when(atletaHojeResolver.hojeDe(atleta)).thenReturn(HOJE);
            stubRelogio(true);
            for (LocalDate data : new LocalDate[] {HOJE.minusDays(1), HOJE}) {
                TreinoPlanejado treino = prova(data);
                atualizar(treino, t -> t.setDistanciaKm(new java.math.BigDecimal("21.1")));
                assertSemReenvio(treino);
            }
            TreinoPlanejado perdido = prova(HOJE.plusDays(2));
            perdido.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            atualizar(perdido, t -> t.setDistanciaKm(new java.math.BigDecimal("21.1")));
            assertSemReenvio(perdido);

            TreinoPlanejado semAlvo = prova(HOJE.plusDays(2));
            atualizar(semAlvo, t -> {
                t.setDistanciaKm(null);
                t.setDuracaoMin(null);
            });
            assertSemReenvio(semAlvo);
        }

        @Test
        @DisplayName("P8: com envio no ar, registra mas não publica outro evento nem mexe no status")
        void envioEmAndamentoNaoDispara() {
            stubCanal();
            TreinoPlanejado treino = prova(HOJE.plusDays(2));
            treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZANDO);
            treino.setUltimaTentativaSincronizacao(LocalDateTime.now(clock));

            atualizar(treino, t -> t.setDistanciaKm(new java.math.BigDecimal("21.1")));

            assertThat(treino.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZANDO);
            assertThat(treino.getEditedAfterApprovalAt()).isEqualTo(AGORA);
            verifyNoInteractions(eventPublisher);
        }
    }
}
