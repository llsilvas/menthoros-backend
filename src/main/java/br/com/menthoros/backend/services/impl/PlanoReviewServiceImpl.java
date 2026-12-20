package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.PlanoSemanalOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.AthleteBaselineState;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.SeasonWeek;
import br.com.menthoros.backend.enums.MotivoReaberturaRevisao;
import br.com.menthoros.backend.enums.OrigemAprovacao;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.ConsumedReviewOutcome;
import br.com.menthoros.backend.enums.FocusSource;
import br.com.menthoros.backend.events.PlanoAprovadoEvent;
import br.com.menthoros.backend.events.PlanoReabertoEvent;
import br.com.menthoros.backend.services.helper.ConsumedReviewOutcomeResolver;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.PlanoSemanalMapper;
import br.com.menthoros.backend.repository.AthleteBaselineStateRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.SeasonWeekRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.GarminConnectionService;
import br.com.menthoros.backend.services.PlanoReviewService;
import br.com.menthoros.backend.services.onboarding.ConfidenceTier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@RequiredArgsConstructor
@Service
public class PlanoReviewServiceImpl implements PlanoReviewService {

    private final PlanoSemanalRepository planoSemanalRepository;
    private final PlanoSemanalMapper planoSemanalMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AthleteBaselineStateRepository athleteBaselineStateRepository;
    private final ConsumedReviewOutcomeResolver outcomeResolver;
    private final MeterRegistry meterRegistry;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final GarminConnectionService garminConnectionService;
    private final SeasonWeekRepository seasonWeekRepository;

    /**
     * Lista todos os planos do tenant com reviewStatus = AGUARDANDO_REVISAO.
     * Delegado para listarPlanosPorStatus para evitar duplicação de lógica.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Override
    @Transactional(readOnly = true) // a chamada interna a listarPlanosPorStatus não passa pelo proxy
    public List<PlanoSemanalOutputDto> listarPlanosPendentes(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId não pode ser nulo");
        }
        return listarPlanosPorStatus(tenantId, PlanoReviewStatus.AGUARDANDO_REVISAO);
    }

    /**
     * Transiciona o plano de AGUARDANDO_REVISAO para APROVADO.
     *
     * Idempotent: NO — altera o estado do plano.
     * Side Effects: Database update (reviewStatus, reviewComment) + publica {@link PlanoAprovadoEvent}
     * (dispara o push assíncrono dos treinos para o intervals.icu)
     * Tenant-aware: YES — valida pertencimento via findByIdAndTenantId
     *
     * @throws DomainNotFoundException     se o plano não existir no tenant
     * @throws DomainRuleViolationException se reviewStatus != AGUARDANDO_REVISAO
     */
    @Override
    @Transactional
    public PlanoSemanalOutputDto aprovarPlano(UUID planoId, UUID tenantId) {
        if (planoId == null) throw new IllegalArgumentException("planoId não pode ser nulo");
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");

        log.info("Aprovando plano {} para tenant {}", planoId, tenantId);

        // Lock (add-reopened-plan-workout-freeze, D7): a edição que espera atrás da aprovação lê o plano
        // já APROVADO e não liga o marcador; a que veio antes é limpa aqui, na mesma instância.
        PlanoSemanal plano = planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Plano não encontrado"));
        validarTransicao(plano, PlanoReviewStatus.APROVADO);

        PlanoSemanal salvo = aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

        log.info("Plano {} aprovado com sucesso para tenant {}", planoId, tenantId);
        return planoSemanalMapper.toOutputDtoSafe(salvo);
    }

    @Override
    @Transactional
    public PlanoSemanal aprovarTransicao(PlanoSemanal plano, UUID tenantId, OrigemAprovacao origem) {
        if (plano == null) throw new IllegalArgumentException("plano não pode ser nulo");
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");
        if (origem == null) throw new IllegalArgumentException("origem não pode ser nula");

        // origemAprovacao nunca é limpa: preenchida aqui significa reaprovação (plano reaberto).
        boolean primeiraAprovacao = plano.getOrigemAprovacao() == null;
        plano.setReviewStatus(PlanoReviewStatus.APROVADO);
        plano.setReviewComment(null);
        plano.setOrigemAprovacao(origem);
        limparReabertura(plano);
        publicarTreinosEmRevisao(plano);

        PlanoSemanal salvo = planoSemanalRepository.save(plano);
        inicializarAssociacoes(salvo);
        // Desfecho da revisão consumida (D9) — depois de inicializarAssociacoes, que carrega os
        // treinos de onde vêm os sinais editadoPeloCoach/adicionadoPeloCoach.
        registrarDesfecho(salvo, outcomeResolver.naAprovacao(salvo, origem));
        if (primeiraAprovacao) {
            registrarDeltaDaTemporada(salvo, tenantId, origem);
        }
        eventPublisher.publishEvent(new PlanoAprovadoEvent(salvo.getId(), salvo.getAtleta().getId(), tenantId));

        return salvo;
    }

    /**
     * Delta entre o TSS aprovado e o alvo da semana da temporada (add-season-plan-load-enforcement,
     * épico 5.13): {@code (Σ tssPlanejado − targetTss) / targetTss × 100}, treino sem TSS contando 0 — a
     * mesma regra do {@code target_deviation_pct}. O {@code DistributionSummary} recebe o módulo (o
     * Micrometer descarta negativos); o sinal vai na tag {@code direcao} e no log. Independe da flag
     * de enforcement, para formar o baseline antes de ligá-la.
     *
     * Idempotent: NO — uma amostra por plano, só na primeira aprovação (reaprovação não conta de novo). Side Effects: métrica + log.
     * Tenant-aware: YES — semana buscada por id e tenant.
     */
    private void registrarDeltaDaTemporada(PlanoSemanal plano, UUID tenantId, OrigemAprovacao origem) {
        if (plano.getSeasonWeekId() == null) {
            return;
        }
        seasonWeekRepository.findByIdAndTenantId(plano.getSeasonWeekId(), tenantId)
                .map(SeasonWeek::getTargetTss)
                .filter(alvo -> alvo > 0)
                .ifPresent(alvo -> {
                    int planejado = plano.getTreinosPlanejados() == null ? 0 : plano.getTreinosPlanejados().stream()
                            .mapToInt(t -> t.getTssPlanejado() == null ? 0 : t.getTssPlanejado())
                            .sum();
                    double deltaPct = (planejado - alvo) / alvo * 100;
                    String direcao = direcao(deltaPct);
                    DistributionSummary.builder("season-plan.approved.deviation.abs.pct")
                            .tag("origem", origem.name())
                            .tag("direcao", direcao)
                            .register(meterRegistry)
                            .record(Math.abs(deltaPct));
                    log.info("season-plan.week-approved planoId={} seasonWeekId={} origem={} deltaPct={} targetDeviationPct={}",
                            plano.getId(), plano.getSeasonWeekId(), origem,
                            String.format(Locale.ROOT, "%.1f", deltaPct), plano.getTargetDeviationPct());
                });
    }

    private static String direcao(double deltaPct) {
        if (deltaPct > 0) {
            return "ACIMA";
        }
        return deltaPct < 0 ? "ABAIXO" : "NO_ALVO";
    }

    /**
     * Reenvia ao canal os treinos em {@code ERRO_*} de um plano aprovado. O listener de push
     * reprocessa o plano inteiro (idempotente): os treinos já sincronizados são atualizados, não
     * duplicados.
     *
     * Idempotent: NO — cada chamada com treinos em erro zera as tentativas e dispara um novo push.
     * Side Effects: Database update (sincronização dos treinos em erro) + publica
     * {@link PlanoAprovadoEvent} quando há treino reiniciado (push assíncrono após o commit).
     * Tenant-aware: YES — plano e treinos buscados por tenantId.
     *
     * @throws DomainNotFoundException      se o plano não existir no tenant
     * @throws DomainRuleViolationException se reviewStatus != APROVADO ou o atleta não tem canal conectado
     * @throws DomainConflictException      se algum treino do plano tiver push em andamento
     */
    @Override
    @Transactional
    public int reenviarSincronizacao(UUID planoId, UUID tenantId) {
        if (planoId == null) throw new IllegalArgumentException("planoId não pode ser nulo");
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");

        PlanoSemanal plano = buscarPlanoDoTenant(planoId, tenantId);
        if (plano.getReviewStatus() != PlanoReviewStatus.APROVADO) {
            throw new DomainRuleViolationException("Só é possível reenviar ao relógio um plano aprovado.");
        }

        List<TreinoPlanejado> treinos = treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId);
        LocalDateTime agora = LocalDateTime.now();
        if (treinos.stream().anyMatch(t -> t.envioEmAndamento(agora))) {
            throw new DomainConflictException("Envio em andamento. Aguarde alguns minutos e tente de novo.");
        }

        List<TreinoPlanejado> emErro = treinos.stream()
                .filter(t -> t.getStatusSincronizacao() != null && t.getStatusSincronizacao().temErro())
                .toList();
        if (!emErro.isEmpty()) {
            // Sem canal o listener e o scheduler pulam sem mutar: o treino reiniciado ficaria
            // parado em AGUARDANDO_RETRY. Melhor recusar e manter o erro visível ao treinador.
            UUID atletaId = plano.getAtleta().getId();
            if (garminConnectionService.conexaoDeCanal(atletaId, tenantId).isEmpty()) {
                throw new DomainRuleViolationException("O atleta não tem canal de treinos conectado.");
            }
            // shortcut: check-then-act sem lock — dois cliques simultâneos publicam dois eventos;
            // o push é idempotente (claim com @Version), então só custa chamadas. Lock se virar problema.
            emErro.forEach(t -> t.reiniciarSincronizacao(agora));
            treinoPlanejadoRepository.saveAll(emErro);
            // Publicado dentro da transação: o listener é AFTER_COMMIT e descarta evento sem TX.
            eventPublisher.publishEvent(new PlanoAprovadoEvent(planoId, atletaId, tenantId));
        }

        log.info("Reenvio de sincronização: planoId={}, tenantId={}, reenviados={}", planoId, tenantId, emErro.size());
        return emErro.size();
    }

    /**
     * Grava o desfecho no plano e publica a métrica segmentada por origem do foco.
     *
     * <p>Só escreve quando há revisão consumida: plano com {@code NOT_CONSUMED} já nasceu assim na
     * geração, e reescrever ali só geraria ruído. A {@code RevisaoSemanal} NÃO é tocada — ela é
     * estritamente a proposta (ADR-0006).
     *
     * Idempotent: YES — reexecutar grava o mesmo valor.
     * Side Effects: Database update (consumed_review_outcome) + contador Micrometer.
     * Tenant-aware: YES — o plano já vem resolvido no tenant.
     */
    private void registrarDesfecho(PlanoSemanal plano, ConsumedReviewOutcome desfecho) {
        if (plano.getConsumedReview() == null) {
            return;
        }
        plano.setConsumedReviewOutcome(desfecho);
        planoSemanalRepository.save(plano);

        FocusSource origemFoco = plano.getConsumedReview().getFocusSource();
        meterRegistry.counter("weekly_review.outcome",
                "outcome", desfecho.name(),
                "focus_source", origemFoco != null ? origemFoco.name() : "UNKNOWN").increment();
        log.info("[weekly-review] desfecho {} registrado no plano {} (foco {})",
                desfecho, plano.getId(), origemFoco);
    }

    /**
     * Transiciona o plano de AGUARDANDO_REVISAO para REJEITADO, registrando o motivo.
     *
     * Idempotent: NO — altera o estado e o comentário do plano.
     * Side Effects: Database update (reviewStatus, reviewComment)
     * Tenant-aware: YES — valida pertencimento via findByIdAndTenantId
     *
     * @throws DomainNotFoundException     se o plano não existir no tenant
     * @throws DomainRuleViolationException se reviewStatus != AGUARDANDO_REVISAO
     */
    @Override
    @Transactional
    public PlanoSemanalOutputDto rejeitarPlano(UUID planoId, UUID tenantId, String motivo) {
        if (planoId == null) throw new IllegalArgumentException("planoId não pode ser nulo");
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");
        if (motivo == null || motivo.isBlank()) throw new IllegalArgumentException("Motivo é obrigatório");

        log.info("Rejeitando plano {} para tenant {}", planoId, tenantId);

        PlanoSemanal plano = buscarPlanoDoTenant(planoId, tenantId);
        validarTransicao(plano, PlanoReviewStatus.REJEITADO);

        plano.setReviewStatus(PlanoReviewStatus.REJEITADO);
        plano.setReviewComment(motivo);
        limparReabertura(plano);

        PlanoSemanal salvo = planoSemanalRepository.save(plano);
        inicializarAssociacoes(salvo);
        registrarDesfecho(salvo, outcomeResolver.naRejeicao(salvo));

        log.info("Plano {} rejeitado para tenant {}", planoId, tenantId);
        return planoSemanalMapper.toOutputDtoSafe(salvo);
    }

    /**
     * Lista planos do tenant filtrados por reviewStatus.
     *
     * Idempotent: YES — leitura pura.
     * Side Effects: NONE
     * Tenant-aware: YES
     */
    @Override
    @Transactional(readOnly = true)
    public List<PlanoSemanalOutputDto> listarPlanosPorStatus(UUID tenantId, PlanoReviewStatus reviewStatus) {
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");
        if (reviewStatus == null) throw new IllegalArgumentException("reviewStatus não pode ser nulo");

        log.info("Listando planos com reviewStatus={} para tenant {}", reviewStatus, tenantId);

        List<PlanoSemanal> planos = planoSemanalRepository
                .findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(tenantId, reviewStatus, LocalDate.now());

        planos.forEach(this::inicializarAssociacoes);

        log.info("Encontrados {} planos com status {} para tenant {}", planos.size(), reviewStatus, tenantId);
        List<PlanoSemanalOutputDto> dtos = planos.stream().map(planoSemanalMapper::toOutputDtoSafe).toList();
        return enriquecerComConfidenceTier(planos, dtos, tenantId);
    }

    /**
     * Enriquece cada DTO com o {@code ConfidenceTier} do baseline de onboarding do atleta dono
     * do plano (athlete-onboarding-baseline, design.md Decisao 7 — badge de baixa confianca no
     * Cenario B/C da fila de revisao do coach). {@code null} quando o atleta ainda nao passou
     * pelo onboarding (sem {@code AthleteBaselineState}) ou nao esta carregado no plano.
     */
    private List<PlanoSemanalOutputDto> enriquecerComConfidenceTier(
            List<PlanoSemanal> planos, List<PlanoSemanalOutputDto> dtos, UUID tenantId) {
        List<PlanoSemanalOutputDto> enriquecidos = new ArrayList<>(dtos.size());
        for (int i = 0; i < planos.size(); i++) {
            enriquecidos.add(dtos.get(i).toBuilder()
                    .confidenceTier(resolverConfidenceTier(planos.get(i).getAtleta(), tenantId))
                    .build());
        }
        return enriquecidos;
    }

    private ConfidenceTier resolverConfidenceTier(Atleta atleta, UUID tenantId) {
        if (atleta == null || atleta.getId() == null) {
            return null;
        }
        return athleteBaselineStateRepository.findByAtletaIdAndTenantId(atleta.getId(), tenantId)
                .map(AthleteBaselineState::getConfidenceTier)
                .map(ConfidenceTier::valueOf)
                .orElse(null);
    }

    /**
     * Idempotent: NÃO — altera o estado do plano e publica evento a cada chamada.
     * Side Effects: Database update (reviewStatus, motivoReabertura, reabertoEm) + save +
     * publica {@link PlanoReabertoEvent}.
     * Tenant-aware: SIM — {@code tenantId} explícito, usado no evento.
     */
    @Override
    @Transactional
    public PlanoSemanal reabrirRevisao(PlanoSemanal plano, MotivoReaberturaRevisao motivo, UUID tenantId) {
        if (plano == null) throw new IllegalArgumentException("plano não pode ser nulo");
        if (motivo == null) throw new IllegalArgumentException("motivo não pode ser nulo");
        if (tenantId == null) throw new IllegalArgumentException("tenantId não pode ser nulo");

        if (plano.getReviewStatus() != PlanoReviewStatus.APROVADO) {
            throw new DomainRuleViolationException(
                    "Só um plano aprovado pode ser reaberto por prova; status atual: "
                            + plano.getReviewStatus().getLabel());
        }
        if (plano.getStatus() == PlanoStatus.CONCLUIDO) {
            throw new DomainRuleViolationException("A semana já está encerrada; reabertura recusada.");
        }

        plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
        plano.setMotivoReabertura(motivo);
        plano.setReabertoEm(LocalDateTime.now());

        PlanoSemanal salvo = planoSemanalRepository.save(plano);
        eventPublisher.publishEvent(new PlanoReabertoEvent(salvo.getId(), salvo.getAtleta().getId(), tenantId, motivo));

        log.info("Plano {} reaberto para revisão (motivo={}) no tenant {}", salvo.getId(), motivo, tenantId);
        return salvo;
    }

    /**
     * A aprovação publica a revisão inteira (add-reopened-plan-workout-freeze, D3). Por entidade, não
     * em lote: o update em lote não incrementa o {@code @Version} do treino e deixaria o contexto de
     * persistência com o valor velho.
     */
    private void publicarTreinosEmRevisao(PlanoSemanal plano) {
        plano.setDiasOrigemRevisao(null);
        if (plano.getTreinosPlanejados() == null) {
            return;
        }
        // Todos os treinos, não só os marcados: um treino capturado e depois não marcado também carrega valores.
        for (TreinoPlanejado treino : plano.getTreinosPlanejados()) {
            treino.setRevisaoPendente(false);
            treino.limparCaptura();
        }
    }

    private void limparReabertura(PlanoSemanal plano) {
        plano.setMotivoReabertura(null);
        plano.setReabertoEm(null);
    }

    private PlanoSemanal buscarPlanoDoTenant(UUID planoId, UUID tenantId) {
        return planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Plano não encontrado"));
    }

    private void inicializarAssociacoes(PlanoSemanal plano) {
        Hibernate.initialize(plano.getTreinosPlanejados());
        if (plano.getTreinosPlanejados() != null) {
            plano.getTreinosPlanejados().forEach(t -> Hibernate.initialize(t.getEtapas()));
        }
    }

    private void validarTransicao(PlanoSemanal plano, PlanoReviewStatus destino) {
        PlanoReviewStatus atual = plano.getReviewStatus();
        if (atual != PlanoReviewStatus.AGUARDANDO_REVISAO) {
            throw new DomainRuleViolationException(
                    "Transição inválida: plano está em '" + atual.getLabel() +
                    "' e não pode ser alterado para '" + destino.getLabel() +
                    "'. Apenas planos em 'Aguardando revisão' podem ser revisados.");
        }
    }
}
