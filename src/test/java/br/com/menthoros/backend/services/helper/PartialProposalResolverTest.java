package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.output.PartialProposalDto;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrixImpl;
import br.com.menthoros.backend.services.impl.MatchingDecisionEngineImpl;
import br.com.menthoros.backend.services.impl.MatchingScoreCalculatorImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Motor, calculadora e seletor reais: a regra é "o motor não vincularia", não um limiar copiado. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("PartialProposalResolver")
class PartialProposalResolverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 26);

    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;

    private PartialProposalResolver resolver;
    private final UUID tenantId = UUID.randomUUID();
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        ActivityTypeCompatibilityMatrix matrix = new ActivityTypeCompatibilityMatrixImpl();
        CandidateSelector selector = new CandidateSelector(treinoPlanejadoRepository, matrix, treinoRealizadoRepository);
        ReconciliationDecisionExecutor executor = new ReconciliationDecisionExecutor(new MatchingScoreCalculatorImpl(),
                new MatchingDecisionEngineImpl(), treinoRealizadoRepository, treinoPlanejadoRepository, null, null);
        resolver = new PartialProposalResolver(treinoRealizadoRepository, matrix, selector, executor);
        Assessoria assessoria = new Assessoria();
        assessoria.setId(tenantId);
        atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        atleta.setAssessoria(assessoria);
    }

    @Test
    @DisplayName("A1: caso de 2026-12-26 (33,6 de 55 min) → 0,611, sem alterar o planejado")
    void proposes() {
        TreinoPlanejado planned = planned(TODAY, 55, "7.85");
        TreinoRealizado activity = activity(Duration.ofSeconds(2016), "5.06");
        stub(List.of(planned), activity);

        PartialProposalDto proposal = resolve(planned).orElseThrow();

        assertThat(proposal.fraction()).isEqualByComparingTo("0.611");
        assertThat(proposal.activityId()).isEqualTo(activity.getId());
        assertThat(proposal.doneDurationMin()).isEqualTo(34);
        assertThat(planned.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PENDENTE);
        assertThat(activity.getReconciliationStatus()).isNull();
    }

    @ParameterizedTest(name = "{0} s de 100 min → propõe={1}")
    @CsvSource({"896, false", "900, true", "5100, true", "5106, false"})
    @DisplayName("A5: faixa de 15% a 85%, inclusive")
    void coverageRange(long seconds, boolean expected) {
        // Planejado sem distância: o veto de campo ausente impede o vínculo e isola a faixa.
        TreinoPlanejado planned = planned(TODAY, 100, null);
        stub(List.of(planned), activity(Duration.ofSeconds(seconds), "5.0"));

        assertThat(resolve(planned).isPresent()).isEqualTo(expected);
    }

    @Test
    @DisplayName("A5: duas atividades compatíveis no dia (aquecimento + corrida) → nada")
    void twoActivities() {
        TreinoPlanejado planned = planned(TODAY, 55, "8.0");
        stub(List.of(planned), activity(Duration.ofMinutes(11), "1.6"), activity(Duration.ofMinutes(55), "8.0"));

        assertThat(resolve(planned)).isEmpty();
    }

    @Test
    @DisplayName("A5: vizinho que o motor vincularia → nada")
    void engineWouldLinkNeighbour() {
        TreinoPlanejado planned = planned(TODAY, 55, "8.0");
        TreinoPlanejado neighbour = planned(TODAY.plusDays(1), 33, "5.0");
        stub(List.of(planned, neighbour), activity(Duration.ofMinutes(33), "5.0"));

        assertThat(resolve(planned)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = FonteDados.class, names = {"MANUAL", "IA_GERADO"})
    @DisplayName("A5: atividade não importada → nada")
    void notImported(FonteDados source) {
        TreinoPlanejado planned = planned(TODAY, 55, null);
        TreinoRealizado activity = activity(Duration.ofMinutes(33), "5.0");
        activity.setFonteDados(source);
        stub(List.of(planned), activity);

        assertThat(resolve(planned)).isEmpty();
    }

    @Test
    @DisplayName("A5: atividade vinculada ou triada por humano → nada")
    void linkedOrHumanTriaged() {
        TreinoPlanejado planned = planned(TODAY, 55, null);
        TreinoRealizado linked = activity(Duration.ofMinutes(33), "5.0");
        linked.setTreinoPlanejado(planned(TODAY.minusDays(1), 33, "5.0"));
        stub(List.of(planned), linked);
        assertThat(resolve(planned)).isEmpty();

        TreinoRealizado triaged = activity(Duration.ofMinutes(33), "5.0");
        triaged.setReconciliationStatus(ReconciliationStatus.NAO_PLANEJADO);
        triaged.setReconciledBy("coach");
        stub(List.of(planned), triaged);
        assertThat(resolve(planned)).isEmpty();
    }

    @Test
    @DisplayName("A3/A5: recusada, fora de PENDENTE ou sem duração prescrita → nada")
    void plannedDoesNotAccept() {
        TreinoPlanejado dismissed = planned(TODAY, 55, null);
        dismissed.setPartialProposalDismissedAt(Instant.now());
        TreinoPlanejado skipped = planned(TODAY, 55, null);
        skipped.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
        TreinoPlanejado noDuration = planned(TODAY, 0, null);
        stub(List.of(), activity(Duration.ofMinutes(33), "5.0"));

        assertThat(resolve(dismissed)).isEmpty();
        assertThat(resolve(skipped)).isEmpty();
        assertThat(resolve(noDuration)).isEmpty();
    }

    @Test
    @DisplayName("1.2: avaliar o vínculo não grava nada")
    void evaluationDoesNotPersist() {
        TreinoPlanejado planned = planned(TODAY, 55, "8.0");
        stub(List.of(planned), activity(Duration.ofMinutes(33), "5.0"));

        assertThat(resolve(planned)).isPresent();

        verify(treinoRealizadoRepository, never()).save(any());
        verify(treinoPlanejadoRepository, never()).save(any());
    }

    private Optional<PartialProposalDto> resolve(TreinoPlanejado planned) {
        return resolver.resolve(atleta, planned, TODAY, tenantId);
    }

    private void stub(List<TreinoPlanejado> window, TreinoRealizado... activities) {
        when(treinoRealizadoRepository.findDoDiaNaoCancelados(atleta.getId(), tenantId, TODAY))
                .thenReturn(List.of(activities));
        when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(window);
    }

    private TreinoPlanejado planned(LocalDate date, int minutes, String km) {
        TreinoPlanejado tp = new TreinoPlanejado();
        tp.setId(UUID.randomUUID());
        tp.setAtleta(atleta);
        tp.setDataTreino(date);
        tp.setTipoTreino(TipoTreino.CONTINUO);
        tp.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        tp.setDuracaoMin(Duration.ofMinutes(minutes));
        tp.setDistanciaKm(km == null ? null : new BigDecimal(km));
        return tp;
    }

    private TreinoRealizado activity(Duration duration, String km) {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setId(UUID.randomUUID());
        tr.setAtleta(atleta);
        tr.setDataTreino(TODAY);
        tr.setTipoTreino(TipoTreino.CONTINUO);
        tr.setDuracaoMin(duration);
        tr.setDistanciaKm(new BigDecimal(km));
        tr.setFonteDados(FonteDados.INTERVALS_ICU);
        return tr;
    }
}
