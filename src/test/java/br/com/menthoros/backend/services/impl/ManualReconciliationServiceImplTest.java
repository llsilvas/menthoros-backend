package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoReconciliacaoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.IngestaoTreinoRealizadoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Migração para o seam de ingestão (task 7.4, {@code ingestao-treino-realizado}): os três gestos
 * de reconciliação manual chamam {@code reprocessar(id, null)} após persistir — por completude
 * (D2/D9), mesmo quando o gesto em si não altera {@code tssCalculado}/carga.
 */
@ExtendWith(MockitoExtension.class)
class ManualReconciliationServiceImplTest {

    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private TreinoReconciliacaoRepository treinoReconciliacaoRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private IngestaoTreinoRealizadoService ingestaoTreinoRealizadoService;
    @Mock private br.com.menthoros.backend.services.plano.ProvaResultadoSyncer provaResultadoSyncer;

    private ManualReconciliationServiceImpl service;

    private UUID tenantId;
    private UUID treinoRealizadoId;
    private Atleta atleta;
    private TreinoRealizado realizado;

    @BeforeEach
    void setUp() {
        service = new ManualReconciliationServiceImpl(
                treinoRealizadoRepository, treinoReconciliacaoRepository,
                treinoPlanejadoRepository, ingestaoTreinoRealizadoService, provaResultadoSyncer);

        tenantId = UUID.randomUUID();
        treinoRealizadoId = UUID.randomUUID();

        atleta = new Atleta();
        atleta.setId(UUID.randomUUID());

        realizado = new TreinoRealizado();
        realizado.setId(treinoRealizadoId);
        realizado.setTenantId(tenantId);
        realizado.setAtleta(atleta);
        realizado.setEtapasRealizadas(java.util.List.of());

        when(treinoRealizadoRepository.findById(treinoRealizadoId)).thenReturn(Optional.of(realizado));
        // lenient: os testes de rejeição antecipada (ex.: planejado de outro tenant) nunca
        // chegam a salvar nem a buscar de novo com etapas.
        org.mockito.Mockito.lenient().when(treinoRealizadoRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(treinoRealizadoRepository.findByIdWithEtapas(treinoRealizadoId))
                .thenReturn(Optional.of(realizado));
    }

    @Nested
    @DisplayName("linkManually")
    class LinkManually {

        @Test
        @DisplayName("reprocessa com dataAnterior nula após vincular")
        void reprocessaAposVincular() {
            UUID treinoPlanejadoId = UUID.randomUUID();
            TreinoPlanejado planejado = new TreinoPlanejado();
            planejado.setId(treinoPlanejadoId);
            planejado.setAtleta(atleta);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoPlanejadoId, tenantId)).thenReturn(Optional.of(planejado));

            service.linkManually(treinoRealizadoId, treinoPlanejadoId, tenantId, "coach-1");

            verify(ingestaoTreinoRealizadoService).reprocessar(treinoRealizadoId, null);
            verify(provaResultadoSyncer).aoVincular(planejado, realizado);
        }

        @Test
        @DisplayName("vincular a um planejado pulado reverte o pulo (motivo e carimbo saem)")
        void revertePuloAoVincular() {
            UUID treinoPlanejadoId = UUID.randomUUID();
            TreinoPlanejado planejado = new TreinoPlanejado();
            planejado.setId(treinoPlanejadoId);
            planejado.setAtleta(atleta);
            planejado.setStatusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PERDIDO);
            planejado.setMotivoPulo(br.com.menthoros.backend.enums.MotivoPulo.SEM_TEMPO);
            planejado.setPuladoEm(java.time.LocalDateTime.of(2026, 8, 27, 7, 0));
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoPlanejadoId, tenantId)).thenReturn(Optional.of(planejado));

            service.linkManually(treinoRealizadoId, treinoPlanejadoId, tenantId, "coach-1");

            org.assertj.core.api.Assertions.assertThat(planejado.getStatusTreino())
                    .isEqualTo(br.com.menthoros.backend.enums.TreinoExecucaoStatus.REALIZADO);
            org.assertj.core.api.Assertions.assertThat(planejado.getMotivoPulo()).isNull();
            org.assertj.core.api.Assertions.assertThat(planejado.getPuladoEm()).isNull();
        }

        @Test
        @DisplayName("D16: promoção de PARCIAL sem fração diz que valia 0,5 na auditoria, sem \"null\"")
        void promocaoDeParcialSemFracao() {
            UUID treinoPlanejadoId = UUID.randomUUID();
            TreinoPlanejado planejado = new TreinoPlanejado();
            planejado.setId(treinoPlanejadoId);
            planejado.setAtleta(atleta);
            planejado.setStatusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PARCIAL);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoPlanejadoId, tenantId)).thenReturn(Optional.of(planejado));

            service.linkManually(treinoRealizadoId, treinoPlanejadoId, tenantId, "coach-1");

            org.mockito.ArgumentCaptor<br.com.menthoros.backend.entity.TreinoReconciliacao> evento =
                    org.mockito.ArgumentCaptor.forClass(br.com.menthoros.backend.entity.TreinoReconciliacao.class);
            verify(treinoReconciliacaoRepository).save(evento.capture());
            assertThat(evento.getValue().getReasonText()).contains("sem fração (vale 0,5)").doesNotContain("null");
        }

        @Test
        @DisplayName("prova-no-plano-semanal (Codex, achado do DoR): planejado de outro tenant não é encontrado")
        void planejadoDeOutroTenantNaoEncontrado() {
            UUID treinoPlanejadoId = UUID.randomUUID();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoPlanejadoId, tenantId))
                    .thenReturn(Optional.empty());

            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> service.linkManually(treinoRealizadoId, treinoPlanejadoId, tenantId, "coach-1"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("TreinoPlanejado não encontrado");

            verify(provaResultadoSyncer, never()).aoVincular(any(), any());
        }
    }

    @Nested
    @DisplayName("markAsNotPlanned")
    class MarkAsNotPlanned {

        @Test
        @DisplayName("reprocessa com dataAnterior nula após marcar não planejado")
        void reprocessaAposMarcarNaoPlanejado() {
            service.markAsNotPlanned(treinoRealizadoId, tenantId, "coach-1");

            verify(ingestaoTreinoRealizadoService).reprocessar(treinoRealizadoId, null);
        }
    }

    @Nested
    @DisplayName("unlinkManually")
    class UnlinkManually {

        @Test
        @DisplayName("reprocessa com dataAnterior nula após desfazer o vínculo")
        void reprocessaAposDesfazerVinculo() {
            service.unlinkManually(treinoRealizadoId, tenantId, "coach-1");

            verify(ingestaoTreinoRealizadoService).reprocessar(treinoRealizadoId, null);
        }
    }

    @Nested
    @DisplayName("registrarVinculoPorConclusao")
    class RegistrarVinculoPorConclusao {

        @Test
        @DisplayName("1.29: grava VINCULADO_MANUAL pelo atleta, audita ATLETA_CONCLUIU e reprocessa, sem mudar o realizado")
        void registraVinculoDoAtleta() {
            UUID planejadoId = UUID.randomUUID();
            realizado.setReconciliationStatus(br.com.menthoros.backend.enums.ReconciliationStatus.AMBIGUO);
            realizado.setDuracaoMin(java.time.Duration.ofMinutes(52));
            String atletaActor = atleta.getId().toString();

            TreinoRealizado salvo = service.registrarVinculoPorConclusao(treinoRealizadoId, planejadoId, tenantId, atletaActor);

            assertThat(salvo.getReconciliationStatus()).isEqualTo(br.com.menthoros.backend.enums.ReconciliationStatus.VINCULADO_MANUAL);
            assertThat(salvo.getReconciledBy()).isEqualTo(atletaActor);
            assertThat(salvo.getReconciledAt()).isNotNull();
            assertThat(salvo.getDuracaoMin()).isEqualTo(java.time.Duration.ofMinutes(52));
            org.mockito.ArgumentCaptor<br.com.menthoros.backend.entity.TreinoReconciliacao> evento =
                    org.mockito.ArgumentCaptor.forClass(br.com.menthoros.backend.entity.TreinoReconciliacao.class);
            verify(treinoReconciliacaoRepository).save(evento.capture());
            assertThat(evento.getValue().getActionType())
                    .isEqualTo(br.com.menthoros.backend.enums.ReconciliationActionType.VINCULAR_MANUALMENTE);
            assertThat(evento.getValue().getReasonCode()).isEqualTo("ATLETA_CONCLUIU");
            assertThat(evento.getValue().getBeforeStatus()).isEqualTo(br.com.menthoros.backend.enums.ReconciliationStatus.AMBIGUO);
            assertThat(evento.getValue().getAfterPlannedIdUuid()).isEqualTo(planejadoId);
            assertThat(evento.getValue().getActorId()).isEqualTo(atletaActor);
            verify(ingestaoTreinoRealizadoService).reprocessar(treinoRealizadoId, null);
        }

        @Test
        @DisplayName("realizado de outro tenant → recusado antes de qualquer escrita")
        void outroTenant() {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                            service.registrarVinculoPorConclusao(treinoRealizadoId, UUID.randomUUID(), UUID.randomUUID(), "x"))
                    .isInstanceOf(IllegalArgumentException.class);
            verify(treinoReconciliacaoRepository, never()).save(any());
            verify(ingestaoTreinoRealizadoService, never()).reprocessar(any(), any());
        }
    }
}
