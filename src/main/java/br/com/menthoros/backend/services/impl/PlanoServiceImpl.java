package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.dto.llm.PlanoSemanalLlmDto;
import br.com.menthoros.backend.dto.output.PlanoSemanalOutputDto;
import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.AnaliseWorkout;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.ModoGeracaoPlano;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.events.PlanoDeletadoEvent;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import io.micrometer.core.instrument.MeterRegistry;
import br.com.menthoros.backend.ai.ledger.GenerationOutcome;
import br.com.menthoros.backend.ai.ledger.LlmCallScope;
import br.com.menthoros.backend.exception.LLMException;
import br.com.menthoros.backend.services.helper.LlmCallLedger;
import br.com.menthoros.backend.exception.PlanoJaExistenteException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.mapper.PlanoSemanalMapper;
import br.com.menthoros.backend.repository.AiWorkoutAnalysisRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.IaService;
import br.com.menthoros.backend.services.PlanoService;
import br.com.menthoros.backend.services.helper.ApprovedWorkoutEditContext;
import br.com.menthoros.backend.services.helper.LlmConcurrencyLimiter;
import br.com.menthoros.backend.services.helper.PlanGenerationContext;
import br.com.menthoros.backend.services.helper.PlanGenerationContextLoader;
import br.com.menthoros.backend.services.helper.PlannerShadowService;
import br.com.menthoros.backend.services.helper.SkeletonPrePrompt;
import br.com.menthoros.backend.domain.planner.WeekPlanSkeleton;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import br.com.menthoros.backend.services.helper.PlanGenerationPersister;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.config.core.WorkoutAnalysisProperties;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
@Service
public class PlanoServiceImpl implements PlanoService {

    private final IaService iaService;
    private final LlmConcurrencyLimiter llmConcurrencyLimiter;
    private final PlanGenerationContextLoader contextLoader;
    private final PlanGenerationPersister persister;
    private final PlanoSemanalRepository planoSemanalRepository;
    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final PlanoSemanalMapper planoSemanalMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AiWorkoutAnalysisRepository aiWorkoutAnalysisRepository;
    private final WorkoutAnalysisProperties workoutAnalysisProperties;
    private final PlannerShadowService plannerShadowService;
    private final MeterRegistry meterRegistry;
    private final LlmCallLedger llmCallLedger;
    private final ApprovedWorkoutEditContext approvedWorkoutEditContext;
    private final AtletaHojeResolver hojeResolver;

    // planner-engine-enforcement §3: com enabled=true, o WeekPlanSkeleton é computado ANTES do prompt
    // e injetado como bloco mandatório. Default false — rollout gated (tasks 8.4).
    @Value("${planner-engine.enabled:false}")
    private boolean plannerEnabled;

    // planner-engine-enforcement §4 (Decisao 3): fail-open=true (default) => falha do planner ANTES do
    // LLM cai no pipeline legado; false => erro de dominio antes de gerar. Rollout gated (tasks 8.4).
    @Value("${planner-engine.fail-open:true}")
    private boolean plannerFailOpen;

    /**
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE.
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId().
     */
    @Override
    @Transactional
    public boolean existePlanoParaSemana(UUID atletaId, ModoGeracaoPlano modoGeracao) {
        LocalDate semanaAlvo = contextLoader.calcularSemanaInicio(atletaId, LocalDate.now(), modoGeracao);
        return planoSemanalRepository.existePlanoAtivoNaSemana(
                atletaId, semanaAlvo, TenantContext.getRequiredTenantId());
    }

    /**
     * Gera um plano de treino semanal personalizado para um atleta usando IA, em três fases
     * (refactor-llm-call-outside-transaction, design.md D1):
     * <ol>
     *   <li>{@link PlanGenerationContextLoader#load} — transação curta de leitura</li>
     *   <li>chamada ao LLM — <b>sem transação</b>: nenhuma conexão do pool em posse</li>
     *   <li>{@link PlanGenerationPersister#persist} — transação curta de escrita</li>
     * </ol>
     *
     * <p>Deliberadamente SEM {@code @Transactional} (nem aqui nem na interface): a fronteira é o
     * ganho da change. Isso também é o que permite capturar a
     * {@link DataIntegrityViolationException} do commit da fase 3 e traduzi-la (design.md D3).
     *
     * <p>Contrato de erro preservado: exceções de domínio da fase 1 ({@code DomainNotFound},
     * {@code DomainRuleViolation}, {@code PlanoJaExistente}) e {@code IllegalStateException}
     * propagam como antes; {@link DataIntegrityViolationException} também propaga (antes ela
     * nascia no commit do proxy, fora deste método, e chegava crua ao handler 409 — continua
     * chegando), exceto a do índice de plano ativo, que vira {@code PlanoJaExistenteException};
     * o resto das fases 2 e 3 vira {@link LLMException}.
     *
     * Idempotent: NÃO — cria o plano; duplicata bloqueada pela checagem cedo, pela re-checagem e
     *   pelo índice parcial da V52.
     * Side Effects: fase 1 pode inserir metadados; fase 3 persiste plano e atualiza metadados.
     * Tenant-aware: YES.
     *
     * @throws DomainNotFoundException       atleta inexistente ou de outro tenant
     * @throws DomainRuleViolationException  atleta inválido, plano duplicado ou sem treinos
     * @throws LLMException                  falha do modelo, resposta inválida ou erro inesperado
     */
    @Override
    public PlanoSemanal gerarPlanoTreino(UUID atletaId, ModoGeracaoPlano modoGeracao) {
        validarParametrosEntrada(atletaId, modoGeracao);

        // Fora do try de propósito (add-plan-generation-ledger, D6): os catch precisam saber em que
        // fase a exceção nasceu — antes de uma chamada aceita (sem desfecho) ou depois (CONFLICT,
        // REJECTED_POST_LLM, PERSIST_ERROR) — sem subtipo de exceção novo.
        PlanGenerationContext ctx = null;
        boolean llmAceito = false;
        try {
            ctx = contextLoader.load(atletaId, modoGeracao);

            // planner-engine-enforcement 8.5.h: computado aqui (fora de qualquer transação) e
            // threadado ATÉ o persister — nunca recomputado lá, ver SkeletonPrePrompt.
            SkeletonPrePrompt skeletonPrePrompt = computarSkeletonSeHabilitado(ctx);
            PlanoSemanalLlmDto planoDto = gerarPlanoSemanal(ctx, modoGeracao, skeletonPrePrompt.skeleton());

            if (planoDto == null) {
                throw new LLMException("Falha ao gerar plano: IA retornou resposta nula. Tente novamente.");
            }
            llmAceito = true;

            PlanoSemanal salvo = persister.persist(planoDto, ctx, modoGeracao, skeletonPrePrompt);
            registrarDesfecho(ctx, llmAceito, GenerationOutcome.PERSISTED);
            return salvo;
        } catch (PlanoJaExistenteException e) {
            falhar(ctx, llmAceito, GenerationOutcome.CONFLICT,
                    "Erro de domínio ao gerar plano para atleta {}: {}", atletaId, e.getMessage());
            throw e;
        } catch (DomainRuleViolationException e) {
            falhar(ctx, llmAceito, GenerationOutcome.REJECTED_POST_LLM,
                    "Erro de domínio ao gerar plano para atleta {}: {}", atletaId, e.getMessage());
            throw e;
        } catch (LLMException | DomainNotFoundException | IllegalStateException e) {
            falhar(ctx, llmAceito, GenerationOutcome.PERSIST_ERROR,
                    "Erro de domínio ao gerar plano para atleta {}: {}", atletaId, e.getMessage());
            throw e;
        } catch (DataIntegrityViolationException e) {
            // Duas geracoes passaram pelas checagens e commitaram juntas: o indice da V52 decidiu.
            // Qualquer outra constraint segue como conflito generico (design.md D3).
            // Nível de log e presença de mensagem divergem do padrão comum (warn vs. error; a
            // segunda branch não loga nada, de propósito), por isso ficam fora de `falhar`.
            if (PlanoJaExistenteException.causadaPeloIndiceDePlanoAtivo(e)) {
                registrarDesfecho(ctx, llmAceito, GenerationOutcome.CONFLICT);
                log.warn("Geração concorrente para atleta {} perdeu a corrida no índice {}",
                        atletaId, PlanoJaExistenteException.INDICE_PLANO_ATIVO);
                throw PlanoJaExistenteException.paraCorridaNoIndice(atletaId);
            }
            registrarDesfecho(ctx, llmAceito, GenerationOutcome.PERSIST_ERROR);
            throw e;
        } catch (IllegalArgumentException e) {
            falhar(ctx, llmAceito, GenerationOutcome.PERSIST_ERROR,
                    "Erro de validação ao gerar plano para atleta {}: {}", atletaId, e.getMessage());
            throw new LLMException("Erro ao gerar plano semanal: " + e.getMessage(), e);
        } catch (Exception e) {
            // Loga o objeto da exceção (não só a mensagem) de propósito: é a única branch para
            // erro genuinamente inesperado, e é aqui que o stack trace completo importa.
            registrarDesfecho(ctx, llmAceito, GenerationOutcome.PERSIST_ERROR);
            log.error("Erro inesperado ao gerar plano para atleta {}", atletaId, e);
            throw new LLMException("Erro inesperado ao gerar plano. Por favor, tente novamente.", e);
        }
    }

    /**
     * Desfecho da Requisição de geração na última Chamada LLM (add-plan-generation-ledger, D6).
     * Só existe quando o LLM produziu um plano aceito; antes disso a linha da chamada já diz tudo.
     * Best-effort: o ledger nunca lança.
     */
    private void registrarDesfecho(@Nullable PlanGenerationContext ctx, boolean llmAceito, GenerationOutcome outcome) {
        if (ctx == null || !llmAceito) {
            return;
        }
        llmCallLedger.registrarDesfecho(ctx.generationRequestId(), outcome);
    }

    /**
     * Registra o desfecho e loga em ERROR — o par que os catches "comuns" de {@code gerarPlanoTreino}
     * sempre precisam dos dois juntos. Extraído no `/qa` (clean-code-reviewer): 6 catches repetiam
     * essa dupla chamada, risco real de um catch novo esquecer uma das duas.
     */
    private void falhar(@Nullable PlanGenerationContext ctx, boolean llmAceito, GenerationOutcome outcome,
                        String mensagemLog, Object... args) {
        registrarDesfecho(ctx, llmAceito, outcome);
        log.error(mensagemLog, args);
    }

    /**
     * Computa o {@link WeekPlanSkeleton} pré-prompt quando {@code planner-engine.enabled=true}.
     * Fail-open (design Decisão 3): qualquer falha aqui NÃO derruba a geração — {@link SkeletonPrePrompt#fallback()}
     * fica {@code true} e o prompt cai no caminho legado. Onboarding vazio: o planner usa os dias
     * disponíveis do atleta.
     *
     * <p>planner-engine-enforcement 8.5.h: o resultado (sucesso, desligado ou fallback) é threadado
     * até {@code PlanGenerationPersister} — nunca recomputado lá. Ver {@link SkeletonPrePrompt}.
     */
    private SkeletonPrePrompt computarSkeletonSeHabilitado(PlanGenerationContext ctx) {
        if (!plannerEnabled) {
            return SkeletonPrePrompt.desligado();
        }
        try {
            // fix-cold-start-load-model: reusa o OnboardingContext resolvido pelo loader — antes ia
            // Optional.empty() aqui, então o skeleton que guia o prompt nunca via calibrationStage/CTL
            // de calibração (o regime cold-start só auditava depois de gerado, no estágio 2).
            WeekPlanSkeleton skeleton = plannerShadowService.computarSkeleton(
                    ctx.dados(), ctx.decisaoProgressao(), ctx.historicoProgressao(), ctx.semanaInicio(),
                    ctx.onboardingContext(), ctx.seasonWeek());
            return SkeletonPrePrompt.sucesso(skeleton);
        } catch (Exception e) {
            // Planner falha ANTES do LLM (design Decisao 3, matriz fail-open):
            //   fail-open=true  -> fallback => pipeline legado (1ª e unica geracao) + planner.fallback_legacy.count
            //   fail-open=false -> erro de dominio, nada gerado
            if (!plannerFailOpen) {
                throw new DomainRuleViolationException(
                        "Não foi possível preparar a estrutura do plano (planner indisponível).");
            }
            meterRegistry.counter("planner.fallback_legacy.count").increment();
            log.warn("Falha ao computar skeleton do planner (fail-open, seguindo com pipeline legado): {}", e.getMessage());
            return SkeletonPrePrompt.viaFallback();
        }
    }

    private PlanoSemanalLlmDto gerarPlanoSemanal(PlanGenerationContext ctx, ModoGeracaoPlano modoGeracao,
                                                 @Nullable WeekPlanSkeleton skeleton) {
        UUID atletaId = ctx.atleta().getId();
        // Escopo da requisição do ledger (D3): aberto na thread que chama o IaService — no lote é a
        // virtual thread do atleta — e fechado sempre; a tentativa é aberta por dentro, por chamada.
        LlmCallScope.openRequest(ctx.generationRequestId(), atletaId, nomeCompleto(ctx.atleta()));
        try {
            log.info("Iniciando geração de plano para atleta: {}", atletaId);

            // Faixa interativa do limiter, só em volta da chamada ao LLM (nunca das transações).
            // Para gerações vindas do lote é no-op: a thread já segura permits (reentrância).
            PlanoSemanalLlmDto planoDto = llmConcurrencyLimiter.executarInterativo(() ->
                    iaService.geraPlanoSemanalAvancado(
                            ctx.atleta(), ctx.metaDados(), ctx.proximaProva(), modoGeracao,
                            ctx.decisaoProgressao(), ctx.revisaoConsumida(), ctx.semanaInicio(), skeleton,
                            ctx.seasonWeek().orElse(null)));

            validaPlanoGerado(planoDto);
            return planoDto;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LLMException("Geração de plano interrompida. Tente novamente.", e);
        } catch (LLMException e) {
            log.error("Falha na IA ao gerar o plano para o atleta: {}", atletaId);
            throw e;
        } catch (DomainRuleViolationException e) {
            // Fix IA-06 (review.md 2026-09-05): sem este catch, o orçamento de retries esgotado em
            // PlanoResilienceService.gerarComResiliencia (DomainRuleViolationException) caía no
            // catch (Exception) genérico abaixo e virava LLMException — o treinador recebia 503
            // (indisponibilidade) para um erro de domínio (estrutura do plano rejeitada), que deveria
            // chegar como 422. Espelha o catch já existente em gerarPlanoTreino.
            log.error("Erro de domínio ao gerar o plano para o atleta: {}", atletaId);
            throw e;
        } catch (Exception e) {
            log.error("Erro inesperado ao gerar o plano para o atleta: {}", atletaId, e);
            throw new LLMException("Erro inesperado ao gerar plano", e);
        } finally {
            LlmCallScope.closeRequest();
        }
    }

    /** Nome usado só para redigir a resposta bruta antes de gravar no ledger (D7); nunca persistido lá. */
    private static @Nullable String nomeCompleto(Atleta atleta) {
        if (atleta == null || atleta.getNome() == null) {
            return null;
        }
        return atleta.getSobrenome() == null || atleta.getSobrenome().isBlank()
                ? atleta.getNome() : atleta.getNome() + " " + atleta.getSobrenome();
    }

    private void validaPlanoGerado(PlanoSemanalLlmDto planoDto) {
        if (planoDto == null) {
            throw new LLMException("IA retornou plano nulo");
        }
        if (planoDto.treinosPlanejados() == null || planoDto.treinosPlanejados().isEmpty()) {
            throw new LLMException("IA retornou plano sem treinos");
        }
    }

    private void validarParametrosEntrada(UUID atletaId, ModoGeracaoPlano modoGeracao) {
        Objects.requireNonNull(atletaId, "ID do atleta é obrigatório");
        Objects.requireNonNull(modoGeracao, "Modo de geração é obrigatório");
    }

    @Override
    @Transactional
    public void deletePlanoSemanal(UUID planoSemanalId) {
        // tenant-aware: garante que o plano pertence ao tenant do contexto
        UUID tenantId = TenantContext.getRequiredTenantId();
        PlanoSemanal plano = planoSemanalRepository.findByIdAndTenantId(planoSemanalId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Plano não encontrado: " + planoSemanalId));

        if (plano.getStatus() != PlanoStatus.PLANEJADO) {
            throw new DomainRuleViolationException("Apenas planos ainda não iniciados podem ser excluídos");
        }

        // Plano com status PLANEJADO não tem TreinoRealizado vinculados,
        // mas os bulk updates garantem integridade caso haja dados inconsistentes.
        // clearAutomatically=true limpa o cache L1 do Hibernate evitando CHECK_ON_FLUSH.
        treinoRealizadoRepository.desvinculardeTreinosPlanejados(planoSemanalId);
        treinoRealizadoRepository.desvinculardePlanoSemanal(planoSemanalId);

        // Janela capturada ANTES do delete: o CascadeType.ALL apaga os TreinoPlanejado vinculados,
        // então esses dados não estariam mais disponíveis depois para o listener de limpeza.
        UUID atletaId = plano.getAtleta().getId();
        LocalDate semanaInicio = plano.getSemanaInicio();
        LocalDate semanaFim = plano.getSemanaFim();

        // CascadeType.ALL propaga a exclusão para os TreinoPlanejado vinculados.
        planoSemanalRepository.delete(plano);
        eventPublisher.publishEvent(
                new PlanoDeletadoEvent(planoSemanalId, atletaId, tenantId, semanaInicio, semanaFim));
        log.info("✅ Plano deletado com sucesso - ID: {}", planoSemanalId);
    }

    /**
     * Um snapshot por leitura (D2): o total, os treinos e as capturas vêm da mesma visão do banco, senão uma
     * edição oculta confirmada no meio combinaria um total antigo com um desvio novo e revelaria a variação.
     * O isolamento só vale se esta for a transação mais externa; nenhum chamador pode envolvê-la noutra.
     * O jakarta.transaction.Transactional importado aqui não tem esses atributos.
     */
    @org.springframework.transaction.annotation.Transactional(
            readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    @Override
    public PlanoSemanalOutputDto buscarPlanoPorAtleta(UUID atletaId, boolean apenasAprovados) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        PlanoSemanal planoSemanal;
        LocalDate hoje = null;

        if (apenasAprovados) {
            // APROVADO ou AGUARDANDO_REVISAO reaberto por prova (prova-no-plano-semanal, D4) —
            // o atleta continua vendo a versão vigente em vez de cair na semana anterior.
            List<PlanoSemanal> visiveis = planoSemanalRepository
                    .findVisiveisParaAtletaOrderBySemanaInicioDesc(atletaId, tenantId);
            if (visiveis.isEmpty()) {
                throw new ResourceNotFoundException("Nenhum plano aprovado encontrado para o atleta: " + atletaId);
            }
            hoje = hojeResolver.hojeDe(visiveis.get(0).getAtleta());
            // Q14 (a): com a semana seguinte já aprovada, o atleta continua na que contém o "hoje" dele.
            LocalDate dia = hoje;
            planoSemanal = visiveis.stream()
                    .filter(p -> !dia.isBefore(p.getSemanaInicio()) && !dia.isAfter(p.getSemanaFim()))
                    .findFirst()
                    .orElse(visiveis.get(0));
        } else {
            planoSemanal = planoSemanalRepository
                    .findAtivosPorAtleta(atletaId, tenantId)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Plano não encontrado para o atleta: " + atletaId));
        }

        PlanoSemanalOutputDto dto = montarOutputDto(planoSemanal, atletaId, tenantId);
        return apenasAprovados
                ? semTreinosEmRevisao(dto, planoSemanal).toBuilder().hoje(hoje).build()
                : dto.toBuilder().diasEmRevisao(List.of()).build();
    }

    /**
     * O atleta recebe só o que foi aprovado (add-reopened-plan-workout-freeze, D5): o treino em revisão
     * sai da lista, e o plano e o dia ganham o selo. O cliente renderiza; não decide visibilidade.
     */
    private PlanoSemanalOutputDto semTreinosEmRevisao(PlanoSemanalOutputDto dto, PlanoSemanal plano) {
        List<TreinoPlanejado> emRevisao = plano.getTreinosPlanejados().stream()
                .filter(TreinoPlanejado::isRevisaoPendente)
                .toList();
        Set<UUID> idsEmRevisao = emRevisao.stream().map(TreinoPlanejado::getId).collect(Collectors.toSet());
        List<TreinoPlanejadoOutputDto> visiveis = dto.treinosPlanejados() == null ? null
                : dto.treinosPlanejados().stream().filter(t -> !idsEmRevisao.contains(t.id())).toList();
        double volume = volumeAprovadoParaOAtleta(plano, emRevisao, dto.volumePlanejadoKm());
        return dto.toBuilder()
                .treinosPlanejados(visiveis)
                .volumePlanejadoKm(volume)
                .volumeAlvoKm(plano.isReaberto() ? volume : dto.volumeAlvoKm())
                .emRevisao(plano.isReaberto())
                .diasEmRevisao(java.util.stream.Stream.concat(
                        emRevisao.stream().map(TreinoPlanejado::getDataTreino).filter(Objects::nonNull),
                        plano.diasOrigemRevisaoComoLista().stream()).distinct().sorted().toList())
                .build();
    }

    /**
     * Volume que o atleta vê com o plano reaberto (D2): o total atual menos o desvio dos treinos em revisão
     * (distância efetiva menos a aprovada capturada; treino criado na revisão não tem captura e sai inteiro).
     * O alvo exibido é o mesmo valor: o sistema trata alvo e planejado como iguais.
     */
    private double volumeAprovadoParaOAtleta(PlanoSemanal plano, List<TreinoPlanejado> emRevisao, double atual) {
        if (!plano.isReaberto()) {
            return atual;
        }
        java.math.BigDecimal desvio = emRevisao.stream()
                .map(t -> t.distanciaEfetivaKm().subtract(
                        t.getDataOrigemRevisao() != null && t.getDistanciaAprovadaKm() != null
                                ? t.getDistanciaAprovadaKm() : java.math.BigDecimal.ZERO))
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
        return java.math.BigDecimal.valueOf(atual).subtract(desvio).max(java.math.BigDecimal.ZERO).doubleValue();
    }

    /** Quantas semanas concluídas o dialog de planos do coach recebe — as demais ficam no banco. */
    static final int LIMITE_SEMANAS_CONCLUIDAS = 4;

    @Transactional
    @Override
    public List<PlanoSemanalOutputDto> listarSemanasDoAtleta(UUID atletaId) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        List<PlanoSemanal> semanas = new ArrayList<>(planoSemanalRepository.findAtivosPorAtleta(atletaId, tenantId));
        semanas.addAll(planoSemanalRepository.findConcluidosPorAtleta(
                atletaId, tenantId, PageRequest.of(0, LIMITE_SEMANAS_CONCLUIDAS)));
        if (semanas.isEmpty()) {
            return List.of();
        }

        // Uma consulta de integração por requisição; o atleta já é carregado pelo mapper (atletaNome).
        ApprovedWorkoutEditContext.Resolved edicao =
                approvedWorkoutEditContext.resolve(atletaId, semanas.get(0).getAtleta(), tenantId);
        return semanas.stream()
                .map(plano -> edicao.enrich(montarOutputDto(plano, atletaId, tenantId), plano))
                .toList();
    }

    /** Plano → DTO de saída com volume realizado e flag de análise; compartilhado pelas leituras por atleta. */
    private PlanoSemanalOutputDto montarOutputDto(PlanoSemanal planoSemanal, UUID atletaId, UUID tenantId) {
        Hibernate.initialize(planoSemanal.getTreinosPlanejados());
        double volumeRealizadoKm = calcularVolumeRealizadoKm(
                atletaId, tenantId, planoSemanal.getSemanaInicio(), planoSemanal.getSemanaFim());
        PlanoSemanalOutputDto dto = planoSemanalMapper.toOutputDto(planoSemanal).toBuilder()
                .volumeRealizadoKm(volumeRealizadoKm)
                .build();
        return dto.toBuilder()
                .treinosPlanejados(comFlagDeAnalise(dto.treinosPlanejados(), tenantId))
                .build();
    }

    /**
     * Marca quais treinos têm análise pronta PARA O ATLETA (analise-ia-treino-atleta): bloco do
     * atleta presente ({@code atletaComoFoi != null}), status COMPLETED e kill switch ligado.
     * Uma consulta por plano ({@code findByTreinoRealizadoIdIn}), nunca N.
     */
    private List<TreinoPlanejadoOutputDto> comFlagDeAnalise(List<TreinoPlanejadoOutputDto> treinos, UUID tenantId) {
        if (treinos == null || treinos.isEmpty()) {
            return treinos;
        }
        if (!workoutAnalysisProperties.getAthleteMessage().isEnabled()) {
            return treinos; // flag já nasce false no mapper
        }
        List<UUID> realizadoIds = treinos.stream()
                .map(TreinoPlanejadoOutputDto::treinoRealizadoId)
                .filter(Objects::nonNull)
                .toList();
        if (realizadoIds.isEmpty()) {
            return treinos;
        }
        Set<UUID> comAnalise = aiWorkoutAnalysisRepository
                .findByTreinoRealizadoIdInAndTenantId(realizadoIds, tenantId)
                .stream()
                .filter(a -> a.getStatus() == AnaliseStatus.COMPLETED && a.getAtletaComoFoi() != null)
                .map(AnaliseWorkout::getTreinoRealizadoId)
                .collect(Collectors.toSet());
        if (comAnalise.isEmpty()) {
            return treinos;
        }
        return treinos.stream()
                .map(t -> comAnalise.contains(t.treinoRealizadoId())
                        ? t.toBuilder().analiseAtletaDisponivel(true).build()
                        : t)
                .toList();
    }

    /**
     * Soma a distância dos treinos realizados pelo atleta dentro da janela da semana do plano.
     *
     * <p>Calculado dinamicamente por atletaId + janela de datas (não pela FK
     * {@code TreinoRealizado.planoSemanal}) porque nem todo fluxo de registro de treino
     * (sync Strava, upload .fit, lançamento do coach, reconciliação) vincula essa FK — somar
     * por data evita que esses treinos fiquem invisíveis ao volume realizado.
     *
     * Idempotent: YES — pure read, no side effects.
     * Side Effects: NONE
     * Tenant-aware: YES — query filtra por tenantId explicitamente.
     */
    private double calcularVolumeRealizadoKm(
            UUID atletaId, UUID tenantId, LocalDate semanaInicio, LocalDate semanaFim) {
        // D8 (ingestao-treino-realizado): cancelado não conta na carga — achado do /qa do Bloco 2
        // (Codex adversarial-review, 2026-08-24).
        return treinoRealizadoRepository
                .findByAtletaIdAndTenantIdAndDataTreinoBetween(atletaId, tenantId, semanaInicio, semanaFim)
                .stream()
                .filter(TreinoRealizado::contaNaCarga)
                .map(t -> Optional.ofNullable(t.getDistanciaKm()).orElse(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .doubleValue();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Optional<PlanoSemanal> findPlanoVigenteRelevante(UUID atletaId, UUID tenantId) {
        return planoSemanalRepository.findMostRecentRelevantPlano(atletaId, tenantId);
    }
}
