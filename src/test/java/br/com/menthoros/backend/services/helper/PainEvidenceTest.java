package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.services.helper.PainEvidence.CheckinDor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PainEvidence")
class PainEvidenceTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 11, 28);

    @Nested
    @DisplayName("calcular")
    class Calcular {

        @Test
        @DisplayName("CA6: dor 3 em 19/11, zeros de 20 a 28/11 e 4 treinos sem dor → 9 dias, 4 treinos, 19/11 leve")
        void ca6() {
            List<CheckinDor> checkins = new ArrayList<>(List.of(checkin(19, 3)));
            for (int d = 20; d <= 28; d++) checkins.add(checkin(d, 0));
            var ev = PainEvidence.calcular(checkins,
                    List.of(treino(21, false), treino(23, false), treino(25, false), treino(27, false)), HOJE);

            assertThat(ev.diasSeguidosSemDor()).isEqualTo(9);
            assertThat(ev.treinosSemDor()).isEqualTo(4);
            assertThat(ev.ultimaDor()).hasValueSatisfying(u -> {
                assertThat(u.data()).isEqualTo(LocalDate.of(2026, 11, 19));
                assertThat(u.nivel()).isEqualTo("leve");
            });
            assertThat(ev.paraEvidencias()).contains(new Evidencia("Última dor", "19/11 · leve"));
        }

        @Test
        @DisplayName("dia sem check-in nem realizado quebra a sequência: 20-24, vazio em 25, 26-28 → 3 dias")
        void diaVazioQuebra() {
            List<CheckinDor> checkins = new ArrayList<>();
            for (int d = 20; d <= 24; d++) checkins.add(checkin(d, 0));
            for (int d = 26; d <= 28; d++) checkins.add(checkin(d, 0));

            assertThat(PainEvidence.calcular(checkins, List.of(), HOJE).diasSeguidosSemDor()).isEqualTo(3);
        }

        @Test
        @DisplayName("hoje sem evidência → 0 dias seguidos")
        void hojeSemEvidencia() {
            assertThat(PainEvidence.calcular(List.of(checkin(27, 0)), List.of(), HOJE).diasSeguidosSemDor()).isZero();
        }

        @Test
        @DisplayName("realizado sem sensações não entra (o serviço o descarta) e treino com sensações sem DOR conta como dia sem dor")
        void treinoSemDorContaComoDia() {
            assertThat(PainEvidence.calcular(List.of(), List.of(treino(28, false), treino(27, false)), HOJE).diasSeguidosSemDor())
                    .isEqualTo(2);
        }

        @Test
        @DisplayName("realizado com DOR depois do check-in: última dor é 23/11 · treino e os dias contam a partir dela")
        void dorDeTreinoVenceCheckinAntigo() {
            var ev = PainEvidence.calcular(List.of(checkin(19, 3), checkin(24, 0), checkin(25, 0), checkin(26, 0), checkin(27, 0), checkin(28, 0)),
                    List.of(treino(23, true)), HOJE);

            assertThat(ev.ultimaDor()).hasValueSatisfying(u -> {
                assertThat(u.data()).isEqualTo(LocalDate.of(2026, 11, 23));
                assertThat(u.nivel()).isEqualTo("treino");
            });
            assertThat(ev.diasSeguidosSemDor()).isEqualTo(5);
        }

        @Test
        @DisplayName("check-in e realizado com dor no mesmo dia: vale o nível do check-in (moderada)")
        void mesmoDiaValeCheckin() {
            var ev = PainEvidence.calcular(List.of(checkin(19, 4)), List.of(treino(19, true)), HOJE);
            assertThat(ev.ultimaDor().orElseThrow().nivel()).isEqualTo("moderada");
        }

        @Test
        @DisplayName("1 realizado sem sensações + 4 sem DOR depois da última dor → 4 treinos (só os informados entram)")
        void treinosDepoisDaUltimaDor() {
            var ev = PainEvidence.calcular(List.of(checkin(19, 3)),
                    List.of(treino(20, false), treino(21, false), treino(22, false), treino(23, false), treino(18, false)), HOJE);
            assertThat(ev.treinosSemDor()).isEqualTo(4);
        }

        @Test
        @DisplayName("dor fora da janela de 28 dias não aparece")
        void dorForaDaJanela() {
            var ev = PainEvidence.calcular(List.of(checkin(28, 0), new CheckinDor(HOJE.minusDays(28), 5)), List.of(), HOJE);
            assertThat(ev.ultimaDor()).isEmpty();
            assertThat(ev.paraEvidencias()).contains(new Evidencia("Última dor", "nenhuma nos últimos 28 dias"));
        }

        @Test
        @DisplayName("check-in sem doresMusculares não conta como dia sem dor")
        void checkinSemValor() {
            assertThat(PainEvidence.calcular(List.of(new CheckinDor(HOJE, null)), List.of(), HOJE).diasSeguidosSemDor()).isZero();
        }
    }

    @Nested
    @DisplayName("nivel")
    class Nivel {

        @ParameterizedTest
        @CsvSource({"1,leve", "3,leve", "4,moderada", "6,moderada", "7,forte", "10,forte"})
        @DisplayName("1–3 leve, 4–6 moderada, 7–10 forte")
        void faixas(int dores, String esperado) {
            assertThat(PainEvidence.nivel(dores)).isEqualTo(esperado);
        }
    }

    private static CheckinDor checkin(int dia, int dores) {
        return new CheckinDor(LocalDate.of(2026, 11, dia), dores);
    }

    private static RecentWorkout treino(int dia, boolean dor) {
        return new RecentWorkout(LocalDate.of(2026, 11, dia), TipoTreino.CONTINUO, 5, dor, null);
    }
}
