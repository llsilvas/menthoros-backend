package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.services.helper.DeclaredSkipSignal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto.Evidencia;
import br.com.menthoros.backend.dto.output.RecommendationExplanation;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.entity.MetricasDiarias;
import br.com.menthoros.backend.enums.ExplanationConfidence;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.domain.planner.RacePreparationRule;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.CheckinProntidaoRepository;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.repository.MetricasDiariasRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.CoachAttentionQueueService;
import br.com.menthoros.backend.services.helper.CoachAttentionSignalEvaluator;
import br.com.menthoros.backend.services.helper.InjuryEventSignal;
import br.com.menthoros.backend.services.helper.PainEvidence;
import br.com.menthoros.backend.services.helper.ProvaPendenteSinal;
import br.com.menthoros.backend.services.helper.RecentWorkout;
import br.com.menthoros.backend.services.helper.SinalAtencao;
import br.com.menthoros.backend.enums.Sensacao;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Implementação read-only/on-demand da fila de atenção do treinador. Agrega no escopo do tenant
 * (via {@link TenantContext}); não recebe resource-id (por isso não usa {@code @RequireTenant}).
 * Não persiste nada nem recalcula sinais: lê sinais existentes e os consolida/prioriza.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoachAttentionQueueServiceImpl implements CoachAttentionQueueService {

    /** Janela (dias) dos sinais de aderência. */
    static final int JANELA_ADERENCIA_DIAS = 14;

    /** Cap de segurança de itens por tenant na resposta. */
    static final int MAX_ITENS = 20;

    /** Corte de exibição da v1: apenas itens com severidade ≥ ALTA. */
    private static final int CORTE_SEVERIDADE = Severidade.ALTA.getPeso();

    private static final Comparator<CoachAttentionItemOutputDto> ORDENACAO =
            Comparator.comparingInt((CoachAttentionItemOutputDto i) -> i.severity().getPeso()).reversed()
                    .thenComparing(Comparator.comparingInt(CoachAttentionItemOutputDto::priorityScore).reversed())
                    .thenComparing(CoachAttentionItemOutputDto::athleteName,
                            Comparator.nullsLast(Comparator.naturalOrder()));

    private final AtletaRepository atletaRepository;
    private final MetricasDiariasRepository metricasDiariasRepository;
    private final PlanoMetadadosRepository planoMetadadosRepository;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final ProvaRepository provaRepository;
    private final InjuryEventRepository injuryEventRepository;
    private final CheckinProntidaoRepository checkinProntidaoRepository;
    private final CoachAttentionSignalEvaluator evaluator;
    private final Clock clock;

    /**
     * Sinal de dor recorrente (add-pain-attention-signal). Nasce desligado: o front publicado antes
     * deste motivo escreveria "undefined" no rascunho ao atleta. Lido no startup — desligar exige
     * reiniciar o serviço.
     */
    @Value("${app.coach.atencao.dor.enabled:false}")
    private boolean painSignalEnabled;

    /**
     * Idempotent: YES — leitura pura, sem mutação de estado.
     * Side Effects: NONE.
     * Tenant-aware: YES — roster restrito ao tenant do contexto.
     */
    @Override
    @Transactional(readOnly = true)
    public List<CoachAttentionItemOutputDto> getAttentionQueue() {
        UUID tenantId = TenantContext.getRequiredTenantId();
        LocalDate hoje = LocalDate.now(clock);
        LocalDate inicioJanela = hoje.minusDays(JANELA_ADERENCIA_DIAS);
        Instant geradoEm = clock.instant();

        // Uma consulta para o tenant inteiro, agrupada por atleta — evita N+1 no roster.
        Map<UUID, List<Prova>> provasPendentes = provaRepository.findPendentesRevisaoByAssessoria(tenantId, hoje)
                .stream()
                .collect(Collectors.groupingBy(p -> p.getAtleta().getId()));

        // Eventos do episódio aberto, também em lote por tenant.
        Map<UUID, List<InjuryEvent>> eventosDeLesao = injuryEventRepository.findEventosDoEpisodioAbertoByTenant(tenantId)
                .stream()
                .collect(Collectors.groupingBy(InjuryEvent::getAthleteId));

        List<CoachAttentionItemOutputDto> itens = atletaRepository.findAtivosByTenantIdOrderByNome(tenantId).stream()
                .filter(atleta -> atleta.getAtivo() != AtletaStatus.INATIVO)
                .map(atleta -> montarItem(atleta, hoje, inicioJanela, geradoEm,
                        provasPendentes.getOrDefault(atleta.getId(), List.of()),
                        eventosDeLesao.getOrDefault(atleta.getId(), List.of())))
                .flatMap(Optional::stream)
                .filter(item -> item.severity().getPeso() >= CORTE_SEVERIDADE)
                .sorted(ORDENACAO)
                .toList();

        // reporte e pedido de liberação nunca saem da fila pelo teto: ele conta só os demais itens (CA38)
        List<CoachAttentionItemOutputDto> fila = Stream.concat(
                        itens.stream().filter(CoachAttentionQueueServiceImpl::ehItemDeLesao),
                        itens.stream().filter(i -> !ehItemDeLesao(i)).limit(MAX_ITENS))
                .sorted(ORDENACAO)
                .toList();

        log.info("Fila de atenção gerada: tenant={}, itens={}", tenantId, fila.size());
        return fila;
    }

    /**
     * Idempotent: YES. Side Effects: NONE. Tenant-aware: YES.
     */
    @Override
    @Transactional(readOnly = true)
    public List<CoachAttentionItemOutputDto> getSinaisParaAtleta(UUID atletaId, int limite) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        LocalDate hoje = LocalDate.now(clock);
        LocalDate inicioJanela = hoje.minusDays(JANELA_ADERENCIA_DIAS);
        Instant geradoEm = clock.instant();

        return atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .flatMap(atleta -> montarItem(atleta, hoje, inicioJanela, geradoEm,
                        provaRepository.findPendentesRevisaoByAtleta(atletaId, tenantId, hoje),
                        injuryEventRepository.findEventosDoEpisodioAberto(tenantId, atletaId)))
                .stream()
                .filter(item -> item.severity().getPeso() >= CORTE_SEVERIDADE)
                .sorted(ORDENACAO)
                .limit(limite)
                .toList();
    }

    private static boolean ehItemDeLesao(CoachAttentionItemOutputDto item) {
        return item.motivos().contains(MotivoAtencao.LESAO_REPORTADA)
                || item.motivos().contains(MotivoAtencao.LIBERACAO_SOLICITADA);
    }

    /** Deriva todos os sinais do atleta e consolida em um único item (motivo principal = maior severidade). */
    private Optional<CoachAttentionItemOutputDto> montarItem(Atleta atleta, LocalDate hoje,
                                                            LocalDate inicioJanela, Instant geradoEm,
                                                            List<Prova> provasPendentes,
                                                            List<InjuryEvent> eventosDeLesao) {
        UUID atletaId = atleta.getId();

        Double tsb = metricasDiariasRepository.findLatestByAtletaId(atletaId)
                .map(MetricasDiarias::getTsb).orElse(null);
        PlanoMetaDados plano = planoMetadadosRepository.findByAtletaId(atletaId).orElse(null);
        List<TreinoPlanejado> naoCumpridos = naoCumpridosNaJanela(atletaId, inicioJanela, hoje);
        List<DeclaredSkipSignal> declarados = naoCumpridos.stream()
                .filter(CoachAttentionQueueServiceImpl::declarado).map(DeclaredSkipSignal::from).toList();
        Long diasInativos = diasDesdeUltimaAtividade(atletaId, hoje);

        List<SinalAtencao> sinais = new ArrayList<>();
        evaluator.avaliarFadiga(tsb).ifPresent(sinais::add);
        evaluator.avaliarSemPlano(plano != null).ifPresent(sinais::add);
        if (plano != null) {
            evaluator.avaliarSobrecarga(
                    Boolean.TRUE.equals(plano.getAlertaSobrecarga()),
                    Boolean.TRUE.equals(plano.getAlertaNecessitaDescanso()),
                    Boolean.TRUE.equals(plano.getAlertaRampAlto()),
                    Boolean.TRUE.equals(plano.getAlertaDiasConsecutivos()),
                    plano.getDiasConsecutivosTreino()
            ).ifPresent(sinais::add);
        }
        long naoDeclarados = naoCumpridos.stream()
                .filter(tp -> tp.getStatusTreino() == TreinoExecucaoStatus.PERDIDO && !declarado(tp)).count();
        long parciais = naoCumpridos.stream().filter(tp -> tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL).count();
        evaluator.avaliarAderencia(naoDeclarados, declarados, parciais).ifPresent(sinais::add);
        evaluator.avaliarPuloComDor(declarados).ifPresent(sinais::add);
        evaluator.avaliarInatividade(diasInativos).ifPresent(sinais::add);
        evaluator.avaliarZonasVencidas(atleta.precisaAtualizarTestes()).ifPresent(sinais::add);
        evaluator.avaliarProvaPendente(provasPendentes.stream().map(p -> paraSinal(p, hoje)).toList())
                .ifPresent(sinais::add);
        // Os dois sinais de lesão não dependem do flag da dor recorrente (design D2).
        List<InjuryEventSignal> episodio = eventosDeLesao.stream().map(InjuryEventSignal::from).toList();
        evaluator.evaluateReportedInjury(episodio, Boolean.TRUE.equals(atleta.getTemLesao()), atleta.getDescricaoLesao())
                .ifPresent(sinais::add);
        evaluator.evaluateClearanceRequest(episodio, atleta.getDescricaoLesao(), () -> evidenciaDeDor(atletaId, hoje))
                .ifPresent(sinais::add);
        if (painSignalEnabled) {
            evaluator.evaluateRecurringPain(realizadosComSensacoes(atletaId, hoje), hoje, () -> diasAteProvaAlvo(atletaId, hoje))
                    .ifPresent(sinais::add);
        }

        if (sinais.isEmpty()) {
            return Optional.empty();
        }

        Comparator<SinalAtencao> porPrioridade = Comparator.comparingInt((SinalAtencao s) -> s.severidade().getPeso())
                .thenComparingInt(s -> s.motivo().getPeso());
        SinalAtencao principal = sinais.stream().max(porPrioridade).orElseThrow();
        List<MotivoAtencao> motivos = sinais.stream().sorted(porPrioridade.reversed())
                .map(SinalAtencao::motivo).toList();

        List<Evidencia> evidencias = consolidarEvidencias(sinais, principal);
        int priorityScore = principal.severidade().getPeso() * 100 + principal.motivo().getPeso();
        RecommendationExplanation explanation = new RecommendationExplanation(
                principal.rationale(), principal.sourceRules(), ExplanationConfidence.HIGH);

        return Optional.of(new CoachAttentionItemOutputDto(
                atletaId,
                nomeCompleto(atleta),
                principal.severidade(),
                priorityScore,
                principal.motivo(),
                principal.motivo().getSuggestedAction(),
                geradoEm,
                evidencias,
                explanation,
                motivos
        ));
    }

    /** Evidências do motivo principal primeiro, depois as dos demais sinais (consolidação). */
    private List<Evidencia> consolidarEvidencias(List<SinalAtencao> sinais, SinalAtencao principal) {
        List<Evidencia> evidencias = new ArrayList<>(principal.evidencias());
        sinais.stream()
                .filter(s -> s != principal)
                .forEach(s -> evidencias.addAll(s.evidencias()));
        return List.copyOf(evidencias);
    }

    /**
     * Só os realizados com sensações informadas: vazio quer dizer que o atleta não disse nada, não
     * "sem dor" — contar como dia sem dor rebaixaria um {@code CRITICA} sem base.
     */
    private List<RecentWorkout> realizadosComSensacoes(UUID atletaId, LocalDate hoje) {
        // shortcut: 1 query por atleta a cada abertura da fila (+1 da prova-alvo quando há dor); buscar em lote por tenant se passar de ~100 atletas
        return treinoRealizadoRepository.findWithSensacoesForPainWindow(TenantContext.getRequiredTenantId(), atletaId,
                        hoje.minusDays(CoachAttentionSignalEvaluator.JANELA_DIAS_DOR - 1L), hoje).stream()
                .filter(tr -> tr.getSensacoes() != null && !tr.getSensacoes().isEmpty())
                .map(tr -> new RecentWorkout(tr.getDataTreino(), tr.getTipoTreino(), tr.getPercepcaoEsforco(),
                        tr.getSensacoes().contains(Sensacao.DOR), tr.getFeedbackAtleta()))
                .toList();
    }

    /** Check-ins e realizados dos últimos 28 dias; só roda com pedido pendente (ver o avaliador). */
    private List<Evidencia> evidenciaDeDor(UUID atletaId, LocalDate hoje) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        LocalDate inicio = hoje.minusDays(PainEvidence.JANELA_DIAS - 1L);
        List<PainEvidence.CheckinDor> checkins = checkinProntidaoRepository
                .findByAtletaIdAndDataBetween(atletaId, inicio, hoje, tenantId).stream()
                .map(c -> new PainEvidence.CheckinDor(c.getData(), c.getDoresMusculares())).toList();
        List<RecentWorkout> realizados = treinoRealizadoRepository
                .findWithSensacoesForPainWindow(tenantId, atletaId, inicio, hoje).stream()
                .filter(tr -> tr.getSensacoes() != null && !tr.getSensacoes().isEmpty())
                .map(tr -> new RecentWorkout(tr.getDataTreino(), tr.getTipoTreino(), tr.getPercepcaoEsforco(),
                        tr.getSensacoes().contains(Sensacao.DOR), null))
                .toList();
        return PainEvidence.calcular(checkins, realizados, hoje).paraEvidencias();
    }

    private Optional<Integer> diasAteProvaAlvo(UUID atletaId, LocalDate hoje) {
        return provaRepository.findUpcomingByAtletaIdAndTenantId(atletaId, TenantContext.getRequiredTenantId(), hoje).stream()
                .filter(Prova::isProvaAlvo)
                .findFirst()
                .map(p -> Math.toIntExact(ChronoUnit.DAYS.between(hoje, p.getDataProva())));
    }

    /**
     * PERDIDO e PARCIAL da janela, lidos uma vez: só o PERDIDO é "não cumprido" (D19), e entre os
     * PERDIDO o declarado se distingue por {@code puladoEm} (fix-weekly-close-jump-reason, R6).
     */
    private List<TreinoPlanejado> naoCumpridosNaJanela(UUID atletaId, LocalDate inicio, LocalDate fim) {
        return treinoPlanejadoRepository.findByAtletaIdAndDataBetween(atletaId, inicio, fim).stream()
                .filter(tp -> tp.getStatusTreino() == TreinoExecucaoStatus.PERDIDO
                        || tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL)
                .toList();
    }

    private static boolean declarado(TreinoPlanejado tp) {
        return tp.getStatusTreino() == TreinoExecucaoStatus.PERDIDO && tp.getPuladoEm() != null;
    }

    private Long diasDesdeUltimaAtividade(UUID atletaId, LocalDate hoje) {
        return treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)
                .map(TreinoRealizado::getDataTreino)
                .map(data -> ChronoUnit.DAYS.between(data, hoje))
                .orElse(null);
    }

    /** Reduz a entidade ao que o evaluator precisa; semanas mínimas vêm do enricher (fallback 0 em prova legada). */
    private ProvaPendenteSinal paraSinal(Prova prova, LocalDate hoje) {
        int semanasMinimas = prova.getSemanasPreparacao() != null ? prova.getSemanasPreparacao() : 0;
        String distancia = prova.getDistancia() == DistanciaProva.CUSTOMIZADA && prova.getDistanciaKm() != null
                ? prova.getDistanciaKm().stripTrailingZeros().toPlainString() + " km"
                : (prova.getDistancia() != null ? prova.getDistancia().getShortName() : "-");
        return new ProvaPendenteSinal(
                prova.getNomeProva(),
                prova.getDataProva(),
                distancia,
                RacePreparationRule.semanasFaltando(prova.getDataProva(), hoje),
                semanasMinimas,
                RacePreparationRule.preparacaoCurta(prova.getInicioPreparacao(), hoje),
                prova.getMotivoRevisao(),
                prova.getAlvoAnteriorNome());
    }

    private String nomeCompleto(Atleta atleta) {
        String nome = atleta.getNome() != null ? atleta.getNome() : "";
        return atleta.getSobrenome() != null ? (nome + " " + atleta.getSobrenome()).trim() : nome;
    }
}
