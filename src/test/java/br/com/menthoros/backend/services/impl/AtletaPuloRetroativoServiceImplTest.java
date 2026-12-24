package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AtletaPuloRetroativoServiceImpl")
class AtletaPuloRetroativoServiceImplTest {

    /** Domingo 2026-12-20, 12:00 em São Paulo (fuso padrão do atleta sem timezone). */
    private static final Instant DOMINGO_MEIO_DIA = Instant.parse("2026-12-20T15:00:00Z");
    private static final LocalDate SEGUNDA = LocalDate.of(2026, 12, 14);
    private static final LocalDate DOMINGO = LocalDate.of(2026, 12, 20);

    @Mock private AtletaRepository atletaRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private TreinoMapper treinoMapper;
    @Mock private PlatformTransactionManager txManager;

    private final UUID atletaId = UUID.randomUUID();
    private final UUID treinoId = UUID.randomUUID();
    private UUID tenantId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        atleta = Atleta.builder().id(atletaId).build();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("pular")
    class Pular {

        @Test
        @DisplayName("1.1: PENDENTE de dia passado vira PERDIDO com carimbo e motivo; plano não muda")
        void pendenteViraPerdido() {
            PlanoSemanal plano = plano(DOMINGO, PlanoStatus.EM_ANDAMENTO);
            TreinoPlanejado tp = treino(plano, SEGUNDA.plusDays(2), TreinoExecucaoStatus.PENDENTE);
            dado(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
            assertThat(tp.getPuladoEm()).isEqualTo(LocalDateTime.of(2026, 12, 20, 12, 0));
            assertThat(plano.getStatus()).isEqualTo(PlanoStatus.EM_ANDAMENTO);
            verify(treinoPlanejadoRepository).save(tp);
        }

        @Test
        @DisplayName("1.1: PERDIDO sem declaração continua PERDIDO e recebe carimbo e motivo")
        void perdidoRecebeDeclaracao() {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PERDIDO);
            dado(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.CANSADO);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.CANSADO);
            assertThat(tp.getPuladoEm()).isNotNull();
        }

        @Test
        @DisplayName("1.10: sem motivo grava carimbo e motivo nulo")
        void semMotivo() {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PENDENTE);
            dado(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, null);

            assertThat(tp.getPuladoEm()).isNotNull();
            assertThat(tp.getMotivoPulo()).isNull();
        }

        @Test
        @DisplayName("1.4: segunda declaração troca o motivo e mantém o primeiro carimbo")
        void duplicadaMantemCarimbo() {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PERDIDO);
            LocalDateTime primeiro = LocalDateTime.of(2026, 12, 15, 7, 0);
            tp.setPuladoEm(primeiro);
            tp.setMotivoPulo(MotivoPulo.SEM_TEMPO);
            dado(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR);

            assertThat(tp.getPuladoEm()).isEqualTo(primeiro);
            assertThat(tp.getMotivoPulo()).isEqualTo(MotivoPulo.DOR);
            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
        }

        @Test
        @DisplayName("1.2/Q12: no próprio semanaFim aceita, inclusive com plano já CONCLUIDO, sem mudar o plano")
        void noSemanaFimAceitaPlanoConcluido() {
            PlanoSemanal plano = plano(DOMINGO, PlanoStatus.CONCLUIDO);
            TreinoPlanejado tp = treino(plano, SEGUNDA, TreinoExecucaoStatus.PERDIDO);
            dado(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR);

            assertThat(tp.getPuladoEm()).isNotNull();
            assertThat(plano.getStatus()).isEqualTo(PlanoStatus.CONCLUIDO);
        }

        @ParameterizedTest
        @EnumSource(value = PlanoStatus.class, names = {"CONCLUIDO", "EM_ANDAMENTO"})
        @DisplayName("1.2: hoje do atleta em semanaFim + 1 recusa sem gravar, com o plano fechado ou não")
        void depoisDoSemanaFimRecusa(PlanoStatus status) {
            TreinoPlanejado tp = treino(plano(DOMINGO.minusDays(1), status), SEGUNDA, TreinoExecucaoStatus.PENDENTE);
            dado(tp);

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(DomainRuleViolationException.class);
            assertIntacto(tp, TreinoExecucaoStatus.PENDENTE);
        }

        @Test
        @DisplayName("1.2: a janela usa o hoje do atleta, não o do servidor")
        void janelaNoFusoDoAtleta() {
            // 02:00Z de segunda = 23:00 de domingo em São Paulo: ainda dentro da janela.
            atleta.setTimezone("America/Sao_Paulo");
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PENDENTE);
            dado(tp);

            servico(Instant.parse("2026-12-21T02:00:00Z")).pular(atletaId, treinoId, MotivoPulo.DOR);

            assertThat(tp.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PERDIDO);
        }

        @Test
        @DisplayName("treino de data futura recusa sem gravar")
        void futuroRecusa() {
            TreinoPlanejado tp = treino(plano(DOMINGO.plusDays(7), PlanoStatus.PLANEJADO), DOMINGO.plusDays(1),
                    TreinoExecucaoStatus.PENDENTE);
            dado(tp);

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(DomainRuleViolationException.class);
            assertIntacto(tp, TreinoExecucaoStatus.PENDENTE);
        }

        @ParameterizedTest
        @EnumSource(value = TreinoExecucaoStatus.class, names = {"REALIZADO", "CONCLUIDO", "PARCIAL", "LIVRE"})
        @DisplayName("1.3/2.7: estado fora de PENDENTE e PERDIDO recusa sem gravar (PARCIAL é guarda própria)")
        void estadoRecusado(TreinoExecucaoStatus status) {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, status);
            dado(tp);

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(DomainRuleViolationException.class);
            assertIntacto(tp, status);
        }

        @Test
        @DisplayName("1.6/E5: treino não visível, congelado ou de outro atleta → 404, nada gravado")
        void naoVisivel() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findVisivelParaAtleta(treinoId, atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(DomainNotFoundException.class);
            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("atleta fora do tenant → 404 sem buscar o treino")
        void atletaForaDoTenant() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(DomainNotFoundException.class);
            verify(treinoPlanejadoRepository, never()).findVisivelParaAtleta(any(), any(), any());
        }

        @Test
        @DisplayName("2.8: conflito otimista na primeira tentativa → relê e reaplica uma vez")
        void retentaUmaVez() {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PENDENTE);
            dado(tp);
            when(treinoPlanejadoRepository.save(tp))
                    .thenThrow(new ObjectOptimisticLockingFailureException(TreinoPlanejado.class, treinoId))
                    .thenReturn(tp);

            servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR);

            verify(treinoPlanejadoRepository, times(2)).findVisivelParaAtleta(treinoId, atletaId, tenantId);
            verify(treinoPlanejadoRepository, times(2)).save(tp);
        }

        @Test
        @DisplayName("2.8: segunda perda propaga o conflito (409)")
        void segundaPerdaPropaga() {
            TreinoPlanejado tp = treino(plano(DOMINGO, PlanoStatus.EM_ANDAMENTO), SEGUNDA, TreinoExecucaoStatus.PENDENTE);
            dado(tp);
            when(treinoPlanejadoRepository.save(tp))
                    .thenThrow(new ObjectOptimisticLockingFailureException(TreinoPlanejado.class, treinoId));

            assertThatThrownBy(() -> servico(DOMINGO_MEIO_DIA).pular(atletaId, treinoId, MotivoPulo.DOR))
                    .isInstanceOf(ObjectOptimisticLockingFailureException.class);
            verify(treinoPlanejadoRepository, times(2)).save(tp);
        }
    }

    // ---- helpers ----

    private AtletaPuloRetroativoServiceImpl servico(Instant agora) {
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new AtletaPuloRetroativoServiceImpl(atletaRepository, treinoPlanejadoRepository,
                new AtletaHojeResolver(Clock.fixed(agora, ZoneOffset.UTC)), treinoMapper, txManager);
    }

    private void dado(TreinoPlanejado tp) {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
        when(treinoPlanejadoRepository.findVisivelParaAtleta(treinoId, atletaId, tenantId)).thenReturn(Optional.of(tp));
        org.mockito.Mockito.lenient().when(treinoPlanejadoRepository.save(tp)).thenReturn(tp);
    }

    private void assertIntacto(TreinoPlanejado tp, TreinoExecucaoStatus status) {
        assertThat(tp.getStatusTreino()).isEqualTo(status);
        assertThat(tp.getPuladoEm()).isNull();
        assertThat(tp.getMotivoPulo()).isNull();
        verify(treinoPlanejadoRepository, never()).save(any());
    }

    private static PlanoSemanal plano(LocalDate semanaFim, PlanoStatus status) {
        PlanoSemanal plano = new PlanoSemanal();
        plano.setSemanaInicio(semanaFim.minusDays(6));
        plano.setSemanaFim(semanaFim);
        plano.setStatus(status);
        return plano;
    }

    private TreinoPlanejado treino(PlanoSemanal plano, LocalDate data, TreinoExecucaoStatus status) {
        TreinoPlanejado tp = new TreinoPlanejado();
        tp.setId(treinoId);
        tp.setPlanoSemanal(plano);
        tp.setDataTreino(data);
        tp.setStatusTreino(status);
        return tp;
    }
}
