package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.MatchingDecision;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoReconciliacaoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import br.com.menthoros.backend.services.impl.MatchingDecisionEngineImpl;
import br.com.menthoros.backend.services.impl.MatchingScoreCalculatorImpl;
import br.com.menthoros.backend.services.plano.ProvaResultadoSyncer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Conciliação automática diante do {@code PARCIAL} (D16, N11, A8, A8b) com seletor, score e motor de
 * decisão reais; só os repositórios são mockados. É o trecho comum aos três caminhos de importação
 * (intervals.icu inline, FIT/Garmin e scheduler diário), que chamam {@code buscarCandidatos} e
 * {@code executar} nessa ordem.
 */
@ExtendWith(MockitoExtension.class)
class ReconciliacaoParcialTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 12, 22);

    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private TreinoReconciliacaoRepository treinoReconciliacaoRepository;
    @Mock private ActivityTypeCompatibilityMatrix activityTypeCompatibilityMatrix;
    @Mock private ProvaResultadoSyncer provaResultadoSyncer;

    private CandidateSelector selector;
    private ReconciliationDecisionExecutor executor;
    private Atleta atleta;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        selector = new CandidateSelector(treinoPlanejadoRepository, activityTypeCompatibilityMatrix, treinoRealizadoRepository);
        executor = new ReconciliationDecisionExecutor(new MatchingScoreCalculatorImpl(), new MatchingDecisionEngineImpl(),
                treinoRealizadoRepository, treinoPlanejadoRepository, treinoReconciliacaoRepository, provaResultadoSyncer);
        tenantId = UUID.randomUUID();
        Assessoria assessoria = new Assessoria();
        assessoria.setId(tenantId);
        atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        atleta.setAssessoria(assessoria);
        when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
    }

    @Test
    @DisplayName("1.21/N11: atividade no dia de um PARCIAL 0,5 único → NAO_PLANEJADO sem vínculo; o PARCIAL não muda")
    void parcialUnicoFicaIntacto() {
        TreinoPlanejado parcial = planejado(TreinoExecucaoStatus.PARCIAL);
        parcial.setFracaoExecucao(new BigDecimal("0.500"));
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(List.of(parcial));
        TreinoRealizado importado = importado(40, "8.00");

        MatchingDecision decisao = importar(importado);

        assertThat(decisao.getStatus()).isEqualTo(ReconciliationStatus.NAO_PLANEJADO);
        assertThat(importado.getTreinoPlanejado()).isNull();
        assertThat(parcial.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
        assertThat(parcial.getFracaoExecucao()).isEqualByComparingTo("0.500");
        verify(treinoPlanejadoRepository, never()).save(any());
    }

    @Test
    @DisplayName("1.21: com um PENDENTE compatível ao lado do PARCIAL, a atividade vincula ao PENDENTE")
    void pendenteAoLadoContinuaCandidato() {
        TreinoPlanejado parcial = planejado(TreinoExecucaoStatus.PARCIAL);
        parcial.setFracaoExecucao(new BigDecimal("0.500"));
        TreinoPlanejado pendente = planejado(TreinoExecucaoStatus.PENDENTE);
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                .thenReturn(List.of(parcial, pendente));
        TreinoRealizado importado = importado(40, "8.00");

        MatchingDecision decisao = importar(importado);

        assertThat(decisao.getStatus()).isEqualTo(ReconciliationStatus.VINCULADO_AUTOMATICO);
        assertThat(importado.getTreinoPlanejado()).isSameAs(pendente);
        assertThat(parcial.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
        assertThat(parcial.getFracaoExecucao()).isEqualByComparingTo("0.500");
    }

    @Test
    @DisplayName("1.7/A8: atividade mais curta que o prescrito, vinculada, deixa o planejado REALIZADO, nunca PARCIAL")
    void importadaMaisCurtaFicaRealizado() {
        TreinoPlanejado pendente = planejado(TreinoExecucaoStatus.PENDENTE);
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(List.of(pendente));
        TreinoRealizado importado = importado(37, "7.60");

        MatchingDecision decisao = importar(importado);

        assertThat(decisao.getStatus()).isEqualTo(ReconciliationStatus.VINCULADO_AUTOMATICO);
        assertThat(pendente.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.REALIZADO);
        assertThat(pendente.getFracaoExecucao()).isNull();
        assertThat(importado.getStatus()).isEqualTo(TreinoExecucaoStatus.REALIZADO);
        verify(treinoPlanejadoRepository).save(eq(pendente));
    }

    private MatchingDecision importar(TreinoRealizado importado) {
        return executor.executar(importado, selector.buscarCandidatos(importado, tenantId), atleta);
    }

    private TreinoRealizado importado(int minutos, String km) {
        TreinoRealizado r = new TreinoRealizado();
        r.setId(UUID.randomUUID());
        r.setAtleta(atleta);
        r.setDataTreino(HOJE);
        r.setTipoTreino(TipoTreino.CONTINUO);
        r.setDuracaoMin(Duration.ofMinutes(minutos));
        r.setDistanciaKm(new BigDecimal(km));
        r.setStatus(TreinoExecucaoStatus.REALIZADO);
        return r;
    }

    private TreinoPlanejado planejado(TreinoExecucaoStatus status) {
        TreinoPlanejado p = new TreinoPlanejado();
        p.setId(UUID.randomUUID());
        p.setAtleta(atleta);
        p.setDataTreino(HOJE);
        p.setTipoTreino(TipoTreino.CONTINUO);
        p.setDistanciaKm(new BigDecimal("8.00"));
        p.setDuracaoMin(Duration.ofMinutes(40));
        p.setStatusTreino(status);
        return p;
    }
}
