package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.events.CanalConectadoEvent;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("IntervalsIcuCanalConectadoListener")
class IntervalsIcuCanalConectadoListenerTest {

    // Domingo 22h em São Paulo = segunda 01h em UTC.
    private static final Instant DOMINGO_22H_SP = Instant.parse("2026-12-21T01:00:00Z");
    private static final LocalDate DOMINGO = LocalDate.of(2026, 12, 20);

    private AtletaRepository atletaRepository;
    private PlanoSemanalRepository planoRepository;
    private IntervalsIcuPushListener pushListener;
    private IntervalsIcuCanalConectadoListener listener;

    private final UUID atletaId = UUID.randomUUID();
    private final UUID tenantId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        atletaRepository = mock(AtletaRepository.class);
        planoRepository = mock(PlanoSemanalRepository.class);
        pushListener = mock(IntervalsIcuPushListener.class);
        listener = new IntervalsIcuCanalConectadoListener(atletaRepository, planoRepository,
                new AtletaHojeResolver(Clock.fixed(DOMINGO_22H_SP, ZoneOffset.UTC)), pushListener);
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId))
                .thenReturn(Optional.of(Atleta.builder().id(atletaId).build()));
        when(planoRepository.existsByIdAndAssessoriaIdAndReviewStatus(any(), any(), any())).thenReturn(true);
    }

    @Test
    @DisplayName("plano reaberto entre a seleção e o envio: é pulado, os outros seguem")
    void planoReabertoDepoisDaSelecaoEPulado() {
        UUID reaberto = UUID.randomUUID();
        UUID aprovado = UUID.randomUUID();
        when(planoRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(tenantId, atletaId, DOMINGO))
                .thenReturn(List.of(reaberto, aprovado));
        when(planoRepository.existsByIdAndAssessoriaIdAndReviewStatus(reaberto, tenantId, PlanoReviewStatus.APROVADO))
                .thenReturn(false);

        listener.onCanalConectado(new CanalConectadoEvent(atletaId, tenantId));

        verify(pushListener, never()).reprocessarPlano(reaberto, atletaId, tenantId);
        verify(pushListener).reprocessarPlano(aprovado, atletaId, tenantId);
    }

    @Test
    @DisplayName("hoje é o do fuso do atleta: domingo 22h em SP seleciona com domingo, não segunda (UTC)")
    void usaHojeNoFusoDoAtleta() {
        UUID plano = UUID.randomUUID();
        when(planoRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(tenantId, atletaId, DOMINGO))
                .thenReturn(List.of(plano));

        listener.onCanalConectado(new CanalConectadoEvent(atletaId, tenantId));

        verify(pushListener).reprocessarPlano(plano, atletaId, tenantId);
    }

    @Test
    @DisplayName("reenvia cada plano selecionado; erro em um não aborta os outros")
    void erroEmUmPlanoNaoAbortaOsOutros() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        when(planoRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(tenantId, atletaId, DOMINGO))
                .thenReturn(List.of(p1, p2));
        doThrow(new IllegalStateException("boom")).when(pushListener).reprocessarPlano(p1, atletaId, tenantId);

        listener.onCanalConectado(new CanalConectadoEvent(atletaId, tenantId));

        verify(pushListener).reprocessarPlano(p1, atletaId, tenantId);
        verify(pushListener).reprocessarPlano(p2, atletaId, tenantId);
    }

    @Test
    @DisplayName("sem plano selecionado: nada é reenviado")
    void semPlano() {
        when(planoRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(any(), any(), any()))
                .thenReturn(List.of());

        listener.onCanalConectado(new CanalConectadoEvent(atletaId, tenantId));

        verifyNoInteractions(pushListener);
    }

    @Test
    @DisplayName("atleta fora do tenant: aborta sem consultar planos")
    void atletaNaoEncontrado() {
        UUID outroTenant = UUID.randomUUID();
        when(atletaRepository.findByIdAndTenantId(atletaId, outroTenant)).thenReturn(Optional.empty());

        listener.onCanalConectado(new CanalConectadoEvent(atletaId, outroTenant));

        verify(planoRepository, never()).findIdsAprovadosVigentesComTreinoNaoSincronizado(any(), any(), any());
        verifyNoInteractions(pushListener);
    }

    @Test
    @DisplayName("@Async no executor dedicado e AFTER_COMMIT")
    void anotacoes() throws NoSuchMethodException {
        var m = IntervalsIcuCanalConectadoListener.class.getMethod("onCanalConectado", CanalConectadoEvent.class);

        assertThat(m.getAnnotation(Async.class).value()).isEqualTo("intervalsIcuPushExecutor");
        assertThat(m.getAnnotation(TransactionalEventListener.class).phase())
                .isEqualTo(TransactionPhase.AFTER_COMMIT);
    }
}
