package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.ai.output.DuplicateKeyTolerantOutputConverter;
import br.com.menthoros.backend.config.core.WorkoutAnalysisProperties;
import br.com.menthoros.backend.config.external.MultiModelConfig;
import br.com.menthoros.backend.dto.llm.AnaliseWorkoutRawDto;
import br.com.menthoros.backend.dto.llm.AthleteMessageDto;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.AtletaDesfecho;
import br.com.menthoros.backend.enums.PrimaryAnalysisCause;
import br.com.menthoros.backend.events.TreinoRegistradoEvent;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.routing.ModelRouter;
import br.com.menthoros.backend.routing.TaskComplexity;
import br.com.menthoros.backend.services.AthleteMessageClassifier;
import br.com.menthoros.backend.services.AthleteMessageGenerator;
import br.com.menthoros.backend.services.AthleteMessageValidator;
import br.com.menthoros.backend.services.WorkoutAnalysisEligibility;
import br.com.menthoros.backend.services.WorkoutAnalysisPromptDataBuilder;
import br.com.menthoros.backend.services.WorkoutAnalysisTranslator;
import br.com.menthoros.backend.services.prompt.PromptTemplateLoader;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import br.com.menthoros.backend.multitenancy.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ResourceLoader;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.annotation.PostConstruct;

import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Escuta TreinoRegistradoEvent e dispara análise pós-treino assíncrona via workout-analyzer skill.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkoutAnalysisListener {

    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final AiWorkoutAnalysisRepository analiseRepository;
    private final ModelRouter modelRouter;
    private final WorkoutAnalysisTranslator translator;
    private final ResourceLoader resourceLoader;
    private final PromptTemplateLoader templateLoader;
    private final WorkoutAnalysisProperties workoutAnalysisProperties;
    private final WorkoutAnalysisEligibility eligibility;
    private final WorkoutAnalysisPromptDataBuilder promptDataBuilder;
    private final AthleteMessageGenerator athleteMessageGenerator;
    private final AthleteMessageValidator athleteMessageValidator;
    private final AthleteMessageClassifier athleteMessageClassifier;
    private final MeterRegistry meterRegistry;

    private static final String SKILL_PATH = "classpath:skills/analise/workout-analyzer/SKILL.md";

    // Fuso de servidor do backend (SeasonWeekLock.FUSO): o mês do teto é o civil de Brasília (D5, N11).
    private static final ZoneId FUSO_TETO = ZoneId.of("America/Sao_Paulo");

    // Saída estruturada com temperatura alta repetia chaves no JSON (fix-workout-analysis-duplicate-keys).
    // Vale só para esta chamada: a rota COMPLEX segue com a temperatura configurada.
    private static final double TEMPERATURA_ANALISE = 0.2;

    // Compartilhado entre threads e tenants de propósito: o conversor não guarda estado de requisição.
    private static final DuplicateKeyTolerantOutputConverter<AnaliseWorkoutRawDto> CONVERSOR_ANALISE =
            new DuplicateKeyTolerantOutputConverter<>(AnaliseWorkoutRawDto.class);
    private String cachedSkillContent;

    @PostConstruct
    void initSkillContent() {
        this.cachedSkillContent = loadSkill();
    }

    /**
     * Processa análise pós-treino de forma assíncrona após commit da transação de save.
     *
     * Idempotent: YES — ignora se análise COMPLETED já existe para o treino.
     * Side Effects: Database insert (AnaliseWorkout), External API call (Claude Sonnet + Haiku)
     * Tenant-aware: YES
     */
    @Async("workoutAnalysisExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTreinoRegistrado(TreinoRegistradoEvent event) {
        // Publica o tenant que o evento já traz (add-plan-generation-ledger, CA12): sem isso o custo
        // desta chamada LLM ficaria sem assessoria no ledger. Limpa sempre — thread do executor.
        TenantContext.setTenantId(event.tenantId());
        try {
            UUID treinoId = event.treinoRealizadoId();
            UUID tenantId = event.tenantId();
            log.info("Iniciando análise de treino: treinoRealizadoId={}, tenantId={}", treinoId, tenantId);

            if (analiseRepository.existsByTreinoRealizadoIdAndStatus(treinoId, AnaliseStatus.COMPLETED)) {
                log.debug("Análise COMPLETED já existe para treinoRealizadoId={}, ignorando", treinoId);
                return;
            }

            // Tenant amarrado ao carregamento (QA/security): o evento traz treinoId e tenantId
            // separados — divergência entre eles não pode virar análise gravada no tenant errado.
            TreinoRealizado treino = treinoRealizadoRepository.findByIdAndTenantId(treinoId, tenantId).orElse(null);
            if (treino == null) {
                log.warn("TreinoRealizado não encontrado: {}", treinoId);
                return;
            }

            // Elegibilidade compartilhada com o endpoint do atleta (Codex #2): sem RPE não há o que
            // analisar, e o guard de custo (ingestao-treino-realizado, D5) corta atividade histórica —
            // registrar publica evento em toda inserção, e a carga inicial de um atleta recém
            // conectado dispararia uma chamada de LLM por atividade.
            if (!eligibility.elegivel(treino)) {
                log.debug("TreinoRealizado {} não elegível para análise (sem RPE ou mais antigo que {} dias)",
                        treinoId, workoutAnalysisProperties.getMaxIdadeDias());
                return;
            }

            AnaliseWorkout analise = createPending(treinoId, tenantId);
            registrarAlertaDeTeto(tenantId, treino, analise);

            try {
                String skillContent = cachedSkillContent;
                String promptData = promptDataBuilder.build(treino);
                String userPrompt = templateLoader.loadAndFormat("workout-analysis-user-prompt.txt", promptData);

                ChatClient sonnet = modelRouter.route(TaskComplexity.COMPLEX);
                AnaliseWorkoutRawDto raw = sonnet.prompt()
                        .system(skillContent)
                        .user(userPrompt)
                        .options(MultiModelConfig.opcoesAnthropicPorChamada(TEMPERATURA_ANALISE))
                        .call()
                        .entity(CONVERSOR_ANALISE);

                AnaliseWorkoutRawDto translated;
                boolean translationFailed = false;
                try {
                    translated = translator.translate(raw);
                } catch (Exception e) {
                    log.warn("Falha na tradução para treinoId={}, persistindo em inglês: {}", treinoId, e.getMessage());
                    translated = raw;
                    translationFailed = true;
                }

                // Chamada 2 (D2): bloco do atleta em PT-BR, com o primary_cause resultante da
                // chamada 1. A falha é capturada aqui, e não no catch de fora, para o COMPLETED do
                // coach não depender dela; vira o desfecho FALHA (fix-analysis-block-reason, 2.6).
                Optional<AthleteMessageDto> bloco;
                boolean geradorFalhou = false;
                try {
                    bloco = athleteMessageGenerator.gerar(promptData, raw.primaryCause());
                } catch (Exception e) {
                    log.warn("Falha ao gerar bloco do atleta (análise do coach segue intacta): treinoRealizadoId={}: {}",
                            treinoId, e.getMessage());
                    bloco = Optional.empty();
                    geradorFalhou = true;
                }

                // Métrica de sustentação da cláusula de reversão do gate (product review): quantas
                // vezes o retorno do atleta nasce remetendo ao coach.
                if (bloco.isPresent() && raw.primaryCause() != null
                        && raw.primaryCause() != PrimaryAnalysisCause.NORMAL) {
                    Counter.builder("atleta_analise_remete_coach_total")
                            .description("Blocos do atleta gerados com primary_cause != NORMAL")
                            .register(meterRegistry)
                            .increment();
                }

                applyResult(analise, translated, translationFailed, bloco, geradorFalhou);
                log.info("Análise concluída: treinoRealizadoId={}, score={}", treinoId, analise.getExecutionScore());

            } catch (Exception e) {
                log.error("Falha na análise de treino: treinoRealizadoId={}, tenantId={}: {}", treinoId, tenantId, e.getMessage(), e);
                // Reset all completed fields to avoid partially-set state persisting alongside FAILED status
                analise.setStatus(AnaliseStatus.FAILED);
                analise.setSummaryPt(null);
                analise.setTechnicalInterpretationPt(null);
                analise.setPrimaryCause(null);
                analise.setRecommendationPt(null);
                analise.setTags(null);
                analise.setExecutionScore(null);
                analise.setRationalePt(null);
                limparBlocoAtleta(analise);
                analise.setAtletaDesfecho(AtletaDesfecho.FALHA);
                analise.setTranslationFailed(false);
                analise.setErrorMessage(e.getMessage());
                analise.setAnalyzedAt(Instant.now());
                analiseRepository.save(analise);
            }
        } finally {
            TenantContext.clear();
        }
    }

    private AnaliseWorkout createPending(UUID treinoId, UUID tenantId) {
        AnaliseWorkout analise = analiseRepository
                .findByTreinoRealizadoIdAndTenantId(treinoId, tenantId)
                .orElseGet(() -> {
                    AnaliseWorkout novo = new AnaliseWorkout();
                    novo.setTreinoRealizadoId(treinoId);
                    novo.setTenantId(tenantId);
                    return novo;
                });
        analise.setStatus(AnaliseStatus.PENDING);
        // Reanálise reaproveita a linha: PENDING nunca carrega o desfecho da tentativa anterior.
        limparBlocoAtleta(analise);
        return analiseRepository.save(analise);
    }

    /**
     * Teto de custo por atleta (D5): a contagem roda depois do commit, fora da transação da análise —
     * uma consulta que falhasse aqui dentro marcaria a transação rollback-only e a análise se perderia,
     * e duas análises concorrentes do mesmo atleta só se veem depois do commit. Rollback não dispara.
     */
    private void registrarAlertaDeTeto(UUID tenantId, TreinoRealizado treino, AnaliseWorkout analise) {
        if (!TransactionSynchronizationManager.isSynchronizationActive() || treino.getAtleta() == null) {
            return;
        }
        UUID atletaId = treino.getAtleta().getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // Lê o analyzedAt já gravado: o mês é o da conclusão, não o do disparo (N11).
                verificarTetoDeCusto(tenantId, atletaId, analise.getAnalyzedAt());
            }
        });
    }

    /** Só lê. Nunca corta a análise: qualquer erro é logado e engolido (N9). */
    private void verificarTetoDeCusto(UUID tenantId, UUID atletaId, Instant analyzedAt) {
        if (analyzedAt == null) {
            return;
        }
        try {
            LimitesDoMes mes = limitesDoMes(analyzedAt);
            long analises = analiseRepository.contarAnalisesDoAtletaNoPeriodo(tenantId, atletaId, mes.inicio(), mes.fim());
            WorkoutAnalysisProperties.Custo custo = workoutAnalysisProperties.getCusto();
            BigDecimal estimado = custo.getReferenciaUsd().multiply(BigDecimal.valueOf(analises));
            if (estimado.compareTo(custo.getTetoAtletaMesUsd()) <= 0) {
                return;
            }
            // Sem tag de atleta: abriria cardinalidade por atleta no Prometheus.
            Counter.builder("atleta_analise_teto_custo_excedido_total")
                    .description("Análises que levaram o atleta acima do teto mensal de custo estimado")
                    .tag("tenant", tenantId.toString())
                    .register(meterRegistry)
                    .increment();
            log.warn("Teto de custo de análise excedido: tenantId={}, atletaId={}, analisesNoMes={}, estimadoUsd={}",
                    tenantId, atletaId, analises, estimado);
        } catch (Exception e) {
            log.error("Falha ao verificar o teto de custo: tenantId={}, atletaId={}: {}", tenantId, atletaId, e.getMessage(), e);
        }
    }

    /** {@code [inicio, fim)} do mês civil de Brasília que contém {@code instante}. */
    static LimitesDoMes limitesDoMes(Instant instante) {
        ZonedDateTime inicio = instante.atZone(FUSO_TETO).withDayOfMonth(1).toLocalDate().atStartOfDay(FUSO_TETO);
        return new LimitesDoMes(inicio.toInstant(), inicio.plusMonths(1).toInstant());
    }

    record LimitesDoMes(Instant inicio, Instant fim) {}

    private String loadSkill() {
        try {
            var resource = resourceLoader.getResource(SKILL_PATH);
            return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("Falha ao carregar SKILL.md: " + e.getMessage(), e);
        }
    }

    private void applyResult(AnaliseWorkout analise, AnaliseWorkoutRawDto dto, boolean translationFailed,
                             Optional<AthleteMessageDto> bloco, boolean geradorFalhou) {
        analise.setStatus(AnaliseStatus.COMPLETED);
        analise.setSummaryPt(dto.summary());
        analise.setTechnicalInterpretationPt(dto.technicalInterpretation());
        analise.setPrimaryCause(dto.primaryCause());
        analise.setRecommendationPt(dto.recommendation());
        analise.setTags(dto.tags());
        analise.setExecutionScore(dto.executionScore());
        analise.setRationalePt(dto.rationale());
        analise.setTranslationFailed(translationFailed);
        analise.setErrorMessage(null);
        aplicarBlocoAtleta(analise, bloco);
        if (geradorFalhou) {
            analise.setAtletaDesfecho(AtletaDesfecho.FALHA);
        }
        analise.setAnalyzedAt(Instant.now());
        analiseRepository.save(analise);
    }

    /** Um só lugar zera o bloco (QA): FAILED e bloqueio não podem divergir num campo futuro. */
    private void limparBlocoAtleta(AnaliseWorkout analise) {
        analise.setAtletaReconhecimento(null);
        analise.setAtletaComoFoi(null);
        analise.setAtletaEsforco(null);
        analise.setAtletaProximoTreino(null);
        analise.setAtletaBloqueadoMotivo(null);
        analise.setAtletaDesfecho(null);
    }

    /**
     * Bloco ausente/incompleto → VAZIO; bloqueado → nulos com motivo e BLOQUEADO; válido → PUBLICADO.
     * Ignora o kill switch de propósito (D1): ele corta só a leitura do atleta.
     */
    private void aplicarBlocoAtleta(AnaliseWorkout analise, Optional<AthleteMessageDto> bloco) {
        limparBlocoAtleta(analise);

        if (bloco.isEmpty() || !athleteMessageValidator.completo(bloco.get())) {
            analise.setAtletaDesfecho(AtletaDesfecho.VAZIO);
            return;
        }
        AthleteMessageDto dto = bloco.get();
        Optional<String> motivo = athleteMessageValidator.validar(dto);
        if (motivo.isPresent()) {
            log.warn("Bloco do atleta bloqueado pelo validador ({}): treinoRealizadoId={}",
                    motivo.get(), analise.getTreinoRealizadoId());
            analise.setAtletaBloqueadoMotivo(motivo.get());
            analise.setAtletaDesfecho(AtletaDesfecho.BLOQUEADO);
            return;
        }
        // Barreira semântica (decisão 0.3): o regex pega jargão, não intenção. Fail-open no
        // classificador — indisponibilidade do Haiku não derruba a feature.
        if (athleteMessageClassifier.mandaMudarPlano(dto)) {
            log.warn("Bloco do atleta bloqueado pelo classificador: treinoRealizadoId={}",
                    analise.getTreinoRealizadoId());
            analise.setAtletaBloqueadoMotivo(AthleteMessageClassifier.MOTIVO_CLASSIFICADOR);
            analise.setAtletaDesfecho(AtletaDesfecho.BLOQUEADO);
            return;
        }
        analise.setAtletaReconhecimento(dto.recognition());
        analise.setAtletaComoFoi(dto.howItWent());
        analise.setAtletaEsforco(dto.effortReading());
        analise.setAtletaProximoTreino(dto.nextWorkoutTip());
        analise.setAtletaDesfecho(AtletaDesfecho.PUBLICADO);
    }
}
