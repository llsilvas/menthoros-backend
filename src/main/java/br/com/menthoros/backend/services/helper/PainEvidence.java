package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Evidência de dor de um pedido de liberação (add-injury-clearance-flow, D2): dias seguidos sem dor,
 * treinos sem dor desde a última dor e última dor relatada, a partir de check-ins e realizados dos
 * últimos {@value #JANELA_DIAS} dias. Função pura, sem Spring nem IO.
 *
 * <p>Só conta o dia com evidência explícita: check-in com {@code doresMusculares = 0} ou realizado com
 * sensações informadas e sem {@code DOR}. Dia sem nenhum dos dois quebra a sequência.</p>
 */
public record PainEvidence(int diasSeguidosSemDor, int treinosSemDor, Optional<UltimaDor> ultimaDor) {

    public static final int JANELA_DIAS = 28;
    private static final DateTimeFormatter DIA_MES = DateTimeFormatter.ofPattern("dd/MM");

    /** Check-in reduzido ao que a evidência lê; {@code dores} nulo = dia sem evidência. */
    public record CheckinDor(LocalDate data, Integer dores) {}

    public record UltimaDor(LocalDate data, String nivel) {}

    /**
     * @param checkins   check-ins da janela
     * @param realizados só os realizados com sensações informadas ({@link RecentWorkout#pain()} = tem DOR)
     * @param hoje       último dia da janela, incluído na contagem de dias seguidos
     */
    public static PainEvidence calcular(List<CheckinDor> checkins, List<RecentWorkout> realizados, LocalDate hoje) {
        LocalDate inicio = hoje.minusDays(JANELA_DIAS - 1L);
        Map<LocalDate, Integer> doresPorDia = checkins.stream()
                .filter(c -> c.dores() != null && !c.data().isBefore(inicio) && !c.data().isAfter(hoje))
                .collect(Collectors.toMap(CheckinDor::data, CheckinDor::dores, Math::max));
        List<RecentWorkout> noPeriodo = realizados.stream()
                .filter(w -> !w.date().isBefore(inicio) && !w.date().isAfter(hoje)).toList();
        Map<LocalDate, Boolean> dorNoTreino = noPeriodo.stream()
                .collect(Collectors.toMap(RecentWorkout::date, RecentWorkout::pain, Boolean::logicalOr));

        Function<LocalDate, Boolean> diaComDor = d ->
                doresPorDia.getOrDefault(d, 0) >= 1 || dorNoTreino.getOrDefault(d, false);
        Function<LocalDate, Boolean> diaSemDor = d ->
                !diaComDor.apply(d) && (doresPorDia.containsKey(d) || dorNoTreino.containsKey(d));

        int seguidos = 0;
        for (LocalDate d = hoje; !d.isBefore(inicio) && diaSemDor.apply(d); d = d.minusDays(1)) {
            seguidos++;
        }

        Optional<LocalDate> dataUltimaDor = java.util.stream.Stream.iterate(hoje, d -> d.minusDays(1))
                .limit(JANELA_DIAS).filter(diaComDor::apply).findFirst();
        Optional<UltimaDor> ultimaDor = dataUltimaDor.map(d -> new UltimaDor(d,
                doresPorDia.getOrDefault(d, 0) >= 1 ? nivel(doresPorDia.get(d)) : "treino"));

        int treinosSemDor = (int) noPeriodo.stream()
                .filter(w -> !w.pain() && dataUltimaDor.map(u -> w.date().isAfter(u)).orElse(true))
                .count();
        return new PainEvidence(seguidos, treinosSemDor, ultimaDor);
    }

    /** 1–3 leve, 4–6 moderada, 7–10 forte. */
    static String nivel(int dores) {
        return dores <= 3 ? "leve" : dores <= 6 ? "moderada" : "forte";
    }

    public List<Evidencia> paraEvidencias() {
        List<Evidencia> evidencias = new ArrayList<>();
        evidencias.add(new Evidencia("Dias seguidos sem dor", Integer.toString(diasSeguidosSemDor)));
        evidencias.add(new Evidencia("Treinos sem dor", Integer.toString(treinosSemDor)));
        evidencias.add(new Evidencia("Última dor", ultimaDor
                .map(u -> u.data().format(DIA_MES) + " · " + u.nivel())
                .orElse("nenhuma nos últimos " + JANELA_DIAS + " dias")));
        return List.copyOf(evidencias);
    }
}
