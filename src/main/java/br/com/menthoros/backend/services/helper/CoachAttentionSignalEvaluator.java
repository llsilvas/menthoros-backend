package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.domain.planner.SeasonWeekLock;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.FaixaTsb;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.MotivoRevisaoProva;
import br.com.menthoros.backend.enums.Severidade;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Deriva, por fonte, um {@link SinalAtencao} a partir de valores já carregados pelo serviço.
 *
 * <p>Cada método é uma função pura (entrada simples → {@code Optional<SinalAtencao>}), sem Spring nem
 * IO — todo o acesso a repositório/entidade fica no serviço. Não recalcula sinais: apenas classifica
 * em severidade/motivo os sinais que o backend já produz.
 *
 * <p>Severidade MEDIA é derivada normalmente; o corte de exibição da v1 (apenas ALTA/CRITICA) é
 * aplicado a jusante, no serviço.
 */
@Component
public class CoachAttentionSignalEvaluator {

    // Constantes de sourceRules — centralizadas para facilitar atualização em caso de renomeação
    private static final String SOURCE_FADIGA = "CoachAttentionSignalEvaluator.avaliarFadiga";
    private static final String SOURCE_FAIXA_TSB_PREFIX = "FaixaTsb.";
    private static final String SOURCE_SOBRECARGA = "CoachAttentionSignalEvaluator.avaliarSobrecarga";
    private static final String SOURCE_ADERENCIA = "CoachAttentionSignalEvaluator.avaliarAderencia";
    private static final String SOURCE_PULO_DOR = "CoachAttentionSignalEvaluator.avaliarPuloComDor";
    private static final String SOURCE_INATIVIDADE = "CoachAttentionSignalEvaluator.avaliarInatividade";
    private static final String SOURCE_ZONAS_VENCIDAS = "CoachAttentionSignalEvaluator.avaliarZonasVencidas";
    private static final String SOURCE_SEM_PLANO = "CoachAttentionSignalEvaluator.avaliarSemPlano";
    private static final String SOURCE_PROVA_ATLETA = "CoachAttentionSignalEvaluator.avaliarProvaPendente";
    private static final String SOURCE_DOR_RECORRENTE = "CoachAttentionSignalEvaluator.evaluateRecurringPain";
    private static final String SOURCE_LESAO_REPORTADA = "CoachAttentionSignalEvaluator.evaluateReportedInjury";
    private static final String SOURCE_LIBERACAO_SOLICITADA = "CoachAttentionSignalEvaluator.evaluateClearanceRequest";
    private static final DateTimeFormatter FORMATO_DATA_CURTA =
            DateTimeFormatter.ofPattern("dd MMM", Locale.forLanguageTag("pt-BR"));
    private static final DateTimeFormatter FORMATO_DIA_MES = DateTimeFormatter.ofPattern("dd/MM");

    // shortcut: limiares globais, mover para config quando o piloto pedir ajuste por assessoria
    public static final int JANELA_DIAS_DOR = 7;
    static final int MINIMO_DIAS_COM_DOR = 2;
    private static final int MAXIMO_DIAS_EVIDENCIA = 3;
    private static final int PROVA_PROXIMA_DIAS = 14;
    private static final int MAXIMO_COMENTARIO = 140;
    private static final Set<InjuryEventKind> FECHA_REPORTE = Set.of(
            InjuryEventKind.ACKNOWLEDGED, InjuryEventKind.CLEARED, InjuryEventKind.CLEARANCE_DECLINED);

    /** Fadiga/forma via classificação de TSB ({@link FaixaTsb}); INFO ou TSB nulo → sem sinal. */
    public Optional<SinalAtencao> avaliarFadiga(Double tsb) {
        FaixaTsb faixa = FaixaTsb.classificar(tsb);
        if (faixa == null) {
            return Optional.empty();
        }
        Severidade severidade = switch (faixa.getNivelAlerta()) {
            case CRITICO -> Severidade.CRITICA;
            case ALTO -> Severidade.ALTA;
            case ATENCAO -> Severidade.MEDIA;
            case INFO -> null; // faixa saudável/INFO não gera item de atenção
        };
        if (severidade == null) {
            return Optional.empty();
        }
        String valorEvidencia = String.format(Locale.US, "%.1f (%s)", tsb, faixa.getInterpretacao());
        String descricaoRisco = severidade == Severidade.CRITICA
                ? "fadiga excessiva com risco de overtraining"
                : "fadiga elevada acima da capacidade de recuperação";
        String rationale = String.format(Locale.US,
                "TSB em %.1f situa-se na zona %s (%s), indicando %s.",
                tsb, faixa.name(), faixa.getInterpretacao(), descricaoRisco);
        List<String> sourceRules = List.of(SOURCE_FADIGA, SOURCE_FAIXA_TSB_PREFIX + faixa.name());
        return Optional.of(new SinalAtencao(MotivoAtencao.FADIGA, severidade,
                List.of(new Evidencia("TSB", valorEvidencia)), rationale, sourceRules));
    }

    /** Sobrecarga/progressão via flags do plano. sobrecarga/necessita-descanso → ALTA; ramp/dias → MEDIA. */
    public Optional<SinalAtencao> avaliarSobrecarga(boolean sobrecarga, boolean necessitaDescanso,
                                                    boolean rampAlto, boolean diasConsecutivos,
                                                    Integer diasConsecutivosTreino) {
        Severidade severidade;
        if (sobrecarga || necessitaDescanso) {
            severidade = Severidade.ALTA;
        } else if (rampAlto || diasConsecutivos) {
            severidade = Severidade.MEDIA;
        } else {
            return Optional.empty();
        }
        // rationale = primeiro flag ativo por prioridade (sobrecarga > descanso > ramp > dias)
        String rationale;
        if (sobrecarga) rationale = "Plano sinaliza sobrecarga ativa.";
        else if (necessitaDescanso) rationale = "Plano sinaliza necessidade de descanso.";
        else if (rampAlto) rationale = "Plano sinaliza rampa de carga elevada.";
        else rationale = "Plano sinaliza dias consecutivos de treino excessivos.";

        // evidencias e sourceRules = TODOS os flags ativos
        List<Evidencia> evidencias = new ArrayList<>();
        List<String> sourceRules = new ArrayList<>();
        sourceRules.add(SOURCE_SOBRECARGA);
        if (sobrecarga) {
            evidencias.add(new Evidencia("Sobrecarga", "sim"));
            sourceRules.add("PlanoMetaDados.alertaSobrecarga");
        }
        if (necessitaDescanso) {
            evidencias.add(new Evidencia("Necessita descanso", "sim"));
            sourceRules.add("PlanoMetaDados.alertaNecessitaDescanso");
        }
        if (rampAlto) {
            evidencias.add(new Evidencia("Rampa de carga alta", "sim"));
            sourceRules.add("PlanoMetaDados.alertaRampAlto");
        }
        if (diasConsecutivos) {
            evidencias.add(new Evidencia("Dias consecutivos de treino",
                    diasConsecutivosTreino != null ? diasConsecutivosTreino.toString() : "sim"));
            sourceRules.add("PlanoMetaDados.alertaDiasConsecutivos");
        }
        return Optional.of(new SinalAtencao(MotivoAtencao.SOBRECARGA, severidade,
                List.copyOf(evidencias), rationale, List.copyOf(sourceRules)));
    }

    /**
     * Aderência via treinos perdidos na janela. ≥3 → ALTA; 1-2 → MEDIA; 0 → sem sinal. PARCIAL só
     * aparece na razão e na evidência: não dispara nem gradua o sinal (fix-athlete-partial-execution, D8/D19).
     */
    public Optional<SinalAtencao> avaliarAderencia(long perdidosNaJanela, long parciaisNaJanela) {
        return avaliarAderencia(perdidosNaJanela, List.of(), parciaisNaJanela);
    }

    /**
     * Como {@link #avaliarAderencia(long, long)}, com os pulos declarados à parte: saem da razão de
     * "não cumprido" e ganham razão própria com o motivo, mas contam no limiar (1 declarado + 1 falta =
     * 2 não cumpridos; fix-weekly-close-jump-reason, Q9). A data do pulo com dor não entra aqui: é
     * evidência só de {@link #avaliarPuloComDor}.
     */
    public Optional<SinalAtencao> avaliarAderencia(long naoDeclaradosNaJanela, List<DeclaredSkipSignal> declarados,
                                                   long parciaisNaJanela) {
        long total = naoDeclaradosNaJanela + declarados.size();
        if (total <= 0) {
            return Optional.empty();
        }
        Severidade severidade = total >= 3 ? Severidade.ALTA : Severidade.MEDIA;
        List<String> partes = new ArrayList<>();
        if (naoDeclaradosNaJanela > 0) {
            partes.add(naoDeclaradosNaJanela + " treino(s) perdido(s)");
        }
        if (!declarados.isEmpty()) {
            partes.add(declarados.size() + " pulo(s) declarado(s) pelo atleta (" + motivos(declarados) + ")");
        }
        String rationale = String.join(" e ", partes) + " nos últimos 14 dias"
                + (parciaisNaJanela > 0 ? "; " + parciaisNaJanela + " parcial(is), fora da contagem" : "") + ".";
        List<Evidencia> evidencias = new ArrayList<>(List.of(
                new Evidencia("Treinos perdidos (14d)", Long.toString(naoDeclaradosNaJanela)),
                new Evidencia("Treinos parciais (14d)", Long.toString(parciaisNaJanela))));
        List<String> sourceRules = new ArrayList<>(List.of(SOURCE_ADERENCIA, "TreinoExecucaoStatus.PERDIDO"));
        if (!declarados.isEmpty()) {
            evidencias.add(new Evidencia("Pulos declarados (14d)", declarados.size() + " (" + motivos(declarados) + ")"));
            sourceRules.add("TreinoPlanejado.puladoEm");
        }
        return Optional.of(new SinalAtencao(MotivoAtencao.ADERENCIA, severidade,
                List.copyOf(evidencias), rationale, List.copyOf(sourceRules)));
    }

    /**
     * Pulo declarado com motivo {@code DOR} na janela → ALTA, com a data de cada um como evidência
     * (fix-weekly-close-jump-reason, Q11). Sem pulo por dor → sem sinal.
     */
    public Optional<SinalAtencao> avaliarPuloComDor(List<DeclaredSkipSignal> declarados) {
        List<LocalDate> datas = declarados.stream()
                .filter(d -> d.reason() == MotivoPulo.DOR)
                .map(DeclaredSkipSignal::date)
                .sorted()
                .toList();
        if (datas.isEmpty()) {
            return Optional.empty();
        }
        List<Evidencia> evidencias = datas.stream()
                .map(d -> new Evidencia("Pulo declarado por dor", d.toString()))
                .toList();
        String rationale = "Atleta declarou " + datas.size() + " pulo(s) por dor nos últimos 14 dias.";
        return Optional.of(new SinalAtencao(MotivoAtencao.PULO_DOR, Severidade.ALTA, evidencias, rationale,
                List.of(SOURCE_PULO_DOR, "TreinoPlanejado.motivoPulo")));
    }

    private static String motivos(List<DeclaredSkipSignal> declarados) {
        return declarados.stream()
                .map(d -> d.reason() != null ? d.reason().name().toLowerCase().replace('_', ' ') : "sem motivo")
                .collect(Collectors.joining(", "));
    }

    /** Inatividade via dias desde a última atividade. ≥14 → ALTA; 7-13 → MEDIA; <7 ou nulo → sem sinal. */
    public Optional<SinalAtencao> avaliarInatividade(Long diasInativos) {
        if (diasInativos == null) {
            return Optional.empty();
        }
        Severidade severidade;
        if (diasInativos >= 14) {
            severidade = Severidade.ALTA;
        } else if (diasInativos >= 7) {
            severidade = Severidade.MEDIA;
        } else {
            return Optional.empty();
        }
        String rationale = "Sem atividade registrada há " + diasInativos + " dias.";
        return Optional.of(new SinalAtencao(MotivoAtencao.INATIVIDADE, severidade,
                List.of(new Evidencia("Dias sem atividade", Long.toString(diasInativos))),
                rationale,
                List.of(SOURCE_INATIVIDADE)));
    }

    /** Zonas de FC/pace vencidas (3+ meses sem teste) → MEDIA. */
    public Optional<SinalAtencao> avaliarZonasVencidas(boolean precisaAtualizarTestes) {
        if (!precisaAtualizarTestes) {
            return Optional.empty();
        }
        String rationale = "Último teste de FC/pace há mais de 3 meses; zonas de treinamento potencialmente desatualizadas.";
        return Optional.of(new SinalAtencao(MotivoAtencao.ZONAS_VENCIDAS, Severidade.MEDIA,
                List.of(new Evidencia("Zonas", "teste de FC/pace há 3+ meses")),
                rationale,
                List.of(SOURCE_ZONAS_VENCIDAS, "Atleta.precisaAtualizarTestes")));
    }

    /**
     * Provas que o atleta criou/alterou/cancelou e o coach ainda não viu. CRITICA se alguma tem
     * preparação curta ou trocou a prova-alvo; ALTA nos demais casos; lista vazia → sem sinal.
     */
    public Optional<SinalAtencao> avaliarProvaPendente(List<ProvaPendenteSinal> pendentes) {
        if (pendentes == null || pendentes.isEmpty()) {
            return Optional.empty();
        }
        boolean critica = pendentes.stream()
                .anyMatch(p -> p.preparacaoCurta() || p.motivo() == MotivoRevisaoProva.ALVO_TROCADA);
        Severidade severidade = critica ? Severidade.CRITICA : Severidade.ALTA;

        List<Evidencia> evidencias = new ArrayList<>();
        for (ProvaPendenteSinal p : pendentes) {
            evidencias.add(new Evidencia("Prova", p.nome()));
            evidencias.add(new Evidencia("Data", p.data().format(FORMATO_DATA_CURTA)));
            evidencias.add(new Evidencia("Distância", p.distancia()));
            evidencias.add(new Evidencia("Preparação", p.semanasFaltando() + " de " + p.semanasMinimas() + " semanas"));
            evidencias.add(new Evidencia("Motivo", descreverMotivo(p)));
        }

        ProvaPendenteSinal principal = pendentes.get(0);
        String rationale = String.format(Locale.US,
                "Atleta alterou provas sem ciência do treinador (%s: %s, %s); %s.",
                principal.nome(), descreverMotivo(principal),
                principal.semanasFaltando() + " de " + principal.semanasMinimas() + " semanas",
                critica ? "preparação curta ou troca de alvo exige revisão do plano" : "revisar antes da próxima semana");
        return Optional.of(new SinalAtencao(MotivoAtencao.PROVA_ATLETA, severidade,
                List.copyOf(evidencias), rationale,
                List.of(SOURCE_PROVA_ATLETA, "Prova.revisadaPeloCoach")));
    }

    private static String descreverMotivo(ProvaPendenteSinal p) {
        String label = p.motivo() != null ? p.motivo().getLabel() : "alteração";
        if (p.motivo() == MotivoRevisaoProva.ALVO_TROCADA && p.alvoAnteriorNome() != null) {
            return label + ": antes " + p.alvoAnteriorNome();
        }
        return label;
    }

    /**
     * Dor relatada ({@code Sensacao.DOR}) em pelo menos {@value #MINIMO_DIAS_COM_DOR} dias distintos
     * da janela de {@value #JANELA_DIAS_DOR} dias (hoje incluído). Um dia tem dor quando qualquer sessão
     * dele tem dor. {@code CRITICA} quando os dois últimos dias com sensações informadas têm dor;
     * {@code ALTA} nos demais casos. RPE e prova-alvo só entram como evidência.
     *
     * @param workouts         realizados com sensações informadas (o serviço descarta os sem sensações)
     * @param today            último dia da janela
     * @param daysToTargetRace dias até a próxima prova-alvo, quando houver — só consultado quando há
     *                         sinal, para não custar uma query por atleta sem dor
     */
    public Optional<SinalAtencao> evaluateRecurringPain(List<RecentWorkout> workouts, LocalDate today,
                                                        Supplier<Optional<Integer>> daysToTargetRace) {
        LocalDate inicio = today.minusDays(JANELA_DIAS_DOR - 1L);
        TreeMap<LocalDate, List<RecentWorkout>> porDia = workouts.stream()
                .filter(w -> !w.date().isBefore(inicio) && !w.date().isAfter(today))
                .collect(Collectors.groupingBy(RecentWorkout::date, TreeMap::new, Collectors.toList()));

        // mais recente primeiro; por dia, a sessão com dor de maior RPE
        List<RecentWorkout> diasComDor = porDia.descendingMap().values().stream()
                .map(sessoes -> sessoes.stream().filter(RecentWorkout::pain)
                        .max(Comparator.comparing(RecentWorkout::rpe, Comparator.nullsFirst(Comparator.naturalOrder()))))
                .flatMap(Optional::stream)
                .toList();
        if (diasComDor.size() < MINIMO_DIAS_COM_DOR) {
            return Optional.empty();
        }

        List<LocalDate> ultimosDois = porDia.descendingKeySet().stream().limit(2).toList();
        boolean critica = ultimosDois.stream().allMatch(d -> porDia.get(d).stream().anyMatch(RecentWorkout::pain));
        Severidade severidade = critica ? Severidade.CRITICA : Severidade.ALTA;

        List<Evidencia> evidencias = new ArrayList<>();
        diasComDor.stream().limit(MAXIMO_DIAS_EVIDENCIA)
                .forEach(w -> evidencias.add(new Evidencia("Dor " + w.date().format(FORMATO_DIA_MES), descreverSessao(w))));
        Integer rpeAntigo = diasComDor.get(diasComDor.size() - 1).rpe();
        Integer rpeRecente = diasComDor.get(0).rpe();
        if (rpeAntigo != null && rpeRecente != null && rpeRecente > rpeAntigo) {
            evidencias.add(new Evidencia("RPE", rpeAntigo + " → " + rpeRecente));
        }
        daysToTargetRace.get().filter(dias -> dias >= 0 && dias <= PROVA_PROXIMA_DIAS)
                .ifPresent(dias -> evidencias.add(new Evidencia("Prova-alvo", "em " + dias + " dias")));

        String rationale = "Dor relatada em " + diasComDor.size() + " dias distintos nos últimos "
                + JANELA_DIAS_DOR + " dias" + (critica ? ", incluindo os dois últimos treinos com sensações informadas." : ".");
        return Optional.of(new SinalAtencao(MotivoAtencao.DOR_RECORRENTE, severidade,
                List.copyOf(evidencias), rationale, List.of(SOURCE_DOR_RECORRENTE, "Sensacao.DOR")));
    }

    /**
     * Lesão reportada pelo atleta e ainda sem ciência: existe {@code REPORTED} de autor {@code ATHLETE}
     * sem {@code ACKNOWLEDGED}, {@code CLEARED} ou {@code CLEARANCE_DECLINED} do treinador depois dele,
     * e {@code temLesao = true}. {@code CRITICA}. Lesão sem evento (onboarding/cadastro) não gera sinal.
     *
     * @param eventosDoEpisodio eventos do episódio aberto, do mais antigo ao mais novo
     * @param descricaoLesao   texto da lesão ativa; aparece como "Descrição anterior" só quando o reporte veio sem texto
     */
    public Optional<SinalAtencao> evaluateReportedInjury(List<InjuryEventSignal> eventosDoEpisodio, boolean temLesao,
                                                         String descricaoLesao) {
        if (!temLesao || eventosDoEpisodio == null) {
            return Optional.empty();
        }
        InjuryEventSignal reporte = null;
        for (InjuryEventSignal e : eventosDoEpisodio) {
            if (e.kind() == InjuryEventKind.REPORTED && e.authorRole() == InjuryAuthorRole.ATHLETE) {
                reporte = e;
            } else if (reporte != null && e.authorRole() == InjuryAuthorRole.COACH && FECHA_REPORTE.contains(e.kind())) {
                reporte = null;
            }
        }
        if (reporte == null) {
            return Optional.empty();
        }
        List<Evidencia> evidencias = new ArrayList<>();
        evidencias.add(new Evidencia("Reportada em", diaMes(reporte.createdAt())));
        if (reporte.text() != null && !reporte.text().isBlank()) {
            evidencias.add(new Evidencia("Descrição", reporte.text().strip()));
        } else if (descricaoLesao != null && !descricaoLesao.isBlank()) {
            evidencias.add(new Evidencia("Descrição anterior", descricaoLesao.strip()));
        }
        return Optional.of(new SinalAtencao(MotivoAtencao.LESAO_REPORTADA, Severidade.CRITICA,
                List.copyOf(evidencias), "Atleta reportou lesão e o treinador ainda não deu ciência.",
                List.of(SOURCE_LESAO_REPORTADA, "InjuryEventKind.REPORTED")));
    }

    /**
     * Pedido de liberação pendente: o último {@code CLEARANCE_REQUESTED} do episódio está
     * {@code PENDING}, sem limite de idade. {@code ALTA} porque o corte da fila é {@code >= ALTA}.
     *
     * @param descricaoLesao descrição vigente no atleta; em branco, a evidência não a traz
     * @param evidenciaDor evidência de dor dos últimos 28 dias ({@link PainEvidence}); só consultada
     *                     quando há pedido pendente, para não custar duas queries por atleta sem pedido
     */
    public Optional<SinalAtencao> evaluateClearanceRequest(List<InjuryEventSignal> eventosDoEpisodio,
                                                           String descricaoLesao,
                                                           Supplier<List<Evidencia>> evidenciaDor) {
        if (eventosDoEpisodio == null) {
            return Optional.empty();
        }
        Optional<InjuryEventSignal> pedido = eventosDoEpisodio.stream()
                .filter(e -> e.kind() == InjuryEventKind.CLEARANCE_REQUESTED)
                .reduce((a, b) -> b)
                .filter(e -> e.requestStatus() == ClearanceRequestStatus.PENDING);
        if (pedido.isEmpty()) {
            return Optional.empty();
        }
        InjuryEventSignal p = pedido.get();
        List<Evidencia> evidencias = new ArrayList<>();
        evidencias.add(new Evidencia("Pedido em", diaMes(p.createdAt())));
        if (p.signal() != null) {
            evidencias.add(new Evidencia("Sinal", p.signal() == ClearanceSignal.SEM_DOR ? "sem dor" : "liberado pelo médico"));
        }
        evidencias.addAll(evidenciaDor.get());
        if (descricaoLesao != null && !descricaoLesao.isBlank()) {
            evidencias.add(new Evidencia("Lesão registrada", descricaoLesao.strip()));
        }
        // lesão marcada pelo treinador no cadastro não tem reporte: fica sem a data
        eventosDoEpisodio.stream().filter(e -> e.kind() == InjuryEventKind.REPORTED).findFirst()
                .ifPresent(e -> evidencias.add(
                        new Evidencia("Lesão desde", diaMes(e.createdAt()))));
        return Optional.of(new SinalAtencao(MotivoAtencao.LIBERACAO_SOLICITADA, Severidade.ALTA,
                List.copyOf(evidencias), "Atleta pediu liberação da lesão e o pedido segue pendente.",
                List.of(SOURCE_LIBERACAO_SOLICITADA, "InjuryEventKind.CLEARANCE_REQUESTED")));
    }

    /** O banco devolve o instante em UTC; o treinador lê o dia de Brasília. */
    private static String diaMes(OffsetDateTime instante) {
        return instante.atZoneSameInstant(SeasonWeekLock.FUSO).format(FORMATO_DIA_MES);
    }

    private static String descreverSessao(RecentWorkout w) {
        StringBuilder sb = new StringBuilder(w.type() != null ? w.type().getLabel() : "Treino");
        if (w.rpe() != null) {
            sb.append(" · RPE ").append(w.rpe());
        }
        if (w.comment() != null && !w.comment().isBlank()) {
            String comentario = w.comment().strip();
            // por code point: cortar por char partiria um emoji (par substituto) ao meio
            if (comentario.codePointCount(0, comentario.length()) > MAXIMO_COMENTARIO) {
                comentario = comentario.substring(0, comentario.offsetByCodePoints(0, MAXIMO_COMENTARIO)) + "…";
            }
            sb.append(" — \"").append(comentario).append('"');
        }
        return sb.toString();
    }

    /** Atleta sem plano ativo → SEM_PLANO (ALTA), para não desaparecer da fila. */
    public Optional<SinalAtencao> avaliarSemPlano(boolean temPlanoAtivo) {
        if (temPlanoAtivo) {
            return Optional.empty();
        }
        String rationale = "Atleta sem plano ativo; impossível avaliar carga ou progressão.";
        return Optional.of(new SinalAtencao(MotivoAtencao.SEM_PLANO, Severidade.ALTA,
                List.of(new Evidencia("Plano", "sem plano ativo")),
                rationale,
                List.of(SOURCE_SEM_PLANO)));
    }
}
