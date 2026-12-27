package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.dto.input.PartialProposalConfirmInputDto;
import br.com.menthoros.backend.dto.output.PartialProposalDto;
import br.com.menthoros.backend.services.helper.PartialProposalResolver;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.security.AuthenticatedPrincipalResolver;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import br.com.menthoros.backend.services.ManualReconciliationService;
import br.com.menthoros.backend.services.MatchingScoreCalculator;
import br.com.menthoros.backend.services.TreinoService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.services.helper.EtapaAlvoResolver;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import org.jspecify.annotations.Nullable;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * <p><b>Isolamento de tenant:</b> o atleta é validado no tenant como primeira instrução; as
 * leituras seguintes usam só {@code atletaId} e assumem esse gate.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AtletaTreinoHojeServiceImpl implements AtletaTreinoHojeService {

    private final AtletaRepository atletaRepository;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final AtletaHojeResolver hojeResolver;
    private final EtapaAlvoResolver etapaAlvoResolver;
    private final MeterRegistry meterRegistry;
    private final TreinoService treinoService;
    private final EntityManager entityManager;
    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final ManualReconciliationService manualReconciliationService;
    private final MatchingScoreCalculator matchingScoreCalculator;
    private final ActivityTypeCompatibilityMatrix activityTypeCompatibilityMatrix;
    private final AuthenticatedPrincipalResolver principalResolver;
    private final PartialProposalResolver partialProposalResolver;

    /**
     * Idempotent: YES — leitura. Side Effects: NONE. Tenant-aware: YES.
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<TreinoHojeDto> getTreinoHoje(UUID atletaId) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);

        return planejadoDeHoje(atletaId, hoje).map(tp -> toDto(tp, atleta, hoje));
    }

    /**
     * Idempotent: NO — muda o status do planejado. Side Effects: UPDATE em tb_treino_planejado.
     * Tenant-aware: YES.
     */
    @Override
    @Transactional
    public TreinoHojeDto pularHoje(UUID atletaId, MotivoPulo motivo) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);

        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);
        if (tp.getStatusTreino() == TreinoExecucaoStatus.REALIZADO
                || tp.getStatusTreino() == TreinoExecucaoStatus.CONCLUIDO) {
            throw new DomainRuleViolationException("O treino de hoje já foi realizado");
        }
        // N8: o pulo apagaria a fração declarada; só o treinador leva um PARCIAL a PERDIDO (D16).
        if (tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL) {
            throw new DomainRuleViolationException("Execução parcial já declarada");
        }

        tp.declararPulo(motivo, hojeResolver.agoraDe(atleta));
        TreinoPlanejado salvo = treinoPlanejadoRepository.save(tp);
        log.info("Treino de hoje pulado: planejadoId={}, atletaId={}, motivo={}", salvo.getId(), atletaId, motivo);
        // Métrica de sucesso da change (SPRINTS.md): quantos atletas avisam em vez de sumir.
        Counter.builder("atleta_treino_pulo_total")
                .description("Pulos do treino de hoje ('Não vou conseguir hoje'), com ou sem motivo")
                .register(meterRegistry)
                .increment();
        return toDto(salvo, atleta, hoje);
    }

    /**
     * Idempotent: YES — por planejado: já fechado com vínculo devolve o realizado existente sem criar
     * outro (N2). Side Effects: insert em tb_treino_realizado e update do planejado, do plano semanal
     * e da prova, tudo numa transação (N5). Tenant-aware: YES.
     */
    @Override
    @Transactional
    public TreinoHojeDto concluirHoje(UUID atletaId) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);
        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);

        if (tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL) {
            throw new DomainRuleViolationException("Execução parcial já declarada");
        }
        if (tp.getTreinoRealizado() != null && (tp.getStatusTreino() == TreinoExecucaoStatus.REALIZADO
                || tp.getStatusTreino() == TreinoExecucaoStatus.CONCLUIDO)) {
            log.info("Conclusão repetida, devolvendo o vínculo existente: planejadoId={}, realizadoId={}",
                    tp.getId(), tp.getTreinoRealizado().getId());
            return toDto(tp, atleta, hoje);
        }
        rejeitarSeEncerrado(tp);

        Optional<TreinoRealizado> avulso = avulsoElegivel(atleta, tp, hoje).filter(this::travarAvulsoAindaLivre);
        if (avulso.isPresent()) {
            // R5/D22: a atividade do relógio vale mais que o prescrito; vincular evita dobrar o volume do dia.
            treinoService.vincularPlanejado(tp, avulso.get());
            manualReconciliationService.registrarVinculoPorConclusao(avulso.get().getId(), tp.getId(),
                    TenantContext.getRequiredTenantId(), principalResolver.getCurrentSubject());
            log.info("Treino de hoje concluído com o avulso do dia: planejadoId={}, realizadoId={}, atletaId={}",
                    tp.getId(), avulso.get().getId(), atletaId);
        } else {
            treinoService.registrarConclusaoDoPlanejado(atleta, tp, hoje);
            log.info("Treino de hoje concluído: planejadoId={}, atletaId={}", tp.getId(), atletaId);
        }
        return toDto(tp, atleta, hoje);
    }

    /**
     * Avulso do dia que o "Concluí" vincula (D22): mesmo dia, sem vínculo, não cancelado (consulta),
     * tipo compatível e não triado por humano como não planejado. Mais de um: maior score, depois
     * {@code criadoEm} e {@code id}, para a escolha ser determinística.
     */
    private Optional<TreinoRealizado> avulsoElegivel(Atleta atleta, TreinoPlanejado tp, LocalDate hoje) {
        List<TreinoRealizado> elegiveis = treinoRealizadoRepository
                .findAvulsosDoDia(atleta.getId(), TenantContext.getRequiredTenantId(), hoje).stream()
                .filter(r -> activityTypeCompatibilityMatrix.isCompatible(r.getTipoTreino(), tp.getTipoTreino()))
                .filter(r -> !r.isHumanMarkedUnplanned())
                .toList();
        if (elegiveis.size() <= 1) {
            return elegiveis.stream().findFirst();
        }
        return elegiveis.stream().min(Comparator
                .comparing((TreinoRealizado r) -> matchingScoreCalculator.calculate(r, tp, atleta).getOverallScore(),
                        Comparator.reverseOrder())
                .thenComparing(TreinoRealizado::getCriadoEm, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TreinoRealizado::getId));
    }

    /**
     * Trava o avulso escolhido e relê (D22 sob o D18): entre a consulta e o vínculo outro escritor
     * pode tê-lo vinculado ou apagado; nesse caso o "Concluí" segue como se não houvesse avulso.
     */
    private boolean travarAvulsoAindaLivre(TreinoRealizado avulso) {
        if (treinoRealizadoRepository.lockRow(avulso.getId(), TenantContext.getRequiredTenantId()).isEmpty()) {
            return false;
        }
        entityManager.refresh(avulso);
        return avulso.getTreinoPlanejado() == null;
    }

    /**
     * Idempotent: YES — a mesma fração no mesmo planejado não regrava. Side Effects: UPDATE em
     * tb_treino_planejado (status e fração); não cria realizado (D11). Tenant-aware: YES.
     */
    @Override
    @Transactional
    public TreinoHojeDto declararParcialHoje(UUID atletaId, @Nullable ExecucaoParcialInputDto input) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);
        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);

        rejeitarSeEncerrado(tp);

        BigDecimal fracao = calcularFracao(tp, input);
        if (tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL) {
            boolean mesma = fracao == null ? tp.getFracaoExecucao() == null
                    : tp.getFracaoExecucao() != null && fracao.compareTo(tp.getFracaoExecucao()) == 0;
            if (!mesma) {
                throw new DomainRuleViolationException("Execução parcial já declarada");
            }
            return toDto(tp, atleta, hoje);
        }

        tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
        tp.setFracaoExecucao(fracao);
        TreinoPlanejado salvo = treinoPlanejadoRepository.save(tp);
        log.info("Parcial declarado: planejadoId={}, atletaId={}, fracao={}", salvo.getId(), atletaId, fracao);
        return toDto(salvo, atleta, hoje);
    }

    /**
     * Idempotent: YES — repetir a confirmação do mesmo planejado e fração não regrava. Side Effects:
     * UPDATE em tb_treino_planejado; não cria nem vincula realizado. Tenant-aware: YES.
     */
    @Override
    @Transactional
    public TreinoHojeDto confirmPartialProposal(UUID atletaId, PartialProposalConfirmInputDto input) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);
        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);

        if (tp.getStatusTreino() == TreinoExecucaoStatus.PARCIAL && tp.getPartialConfirmedAt() != null
                && tp.getId().equals(input.plannedWorkoutId()) && tp.getFracaoExecucao() != null
                && tp.getFracaoExecucao().compareTo(input.fraction()) == 0) {
            return toDto(tp, atleta, hoje);
        }
        PartialProposalDto proposal = partialProposalResolver
                .resolve(atleta, tp, hoje, TenantContext.getRequiredTenantId())
                .orElseThrow(() -> new DomainRuleViolationException("A proposta não vale mais"));
        exigirMesmoPlanejado(tp, input.plannedWorkoutId());
        if (!proposal.activityId().equals(input.activityId())
                || proposal.fraction().compareTo(input.fraction()) != 0) {
            throw new DomainConflictException("A proposta mudou; recarregue e tente de novo");
        }

        tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
        tp.setFracaoExecucao(proposal.fraction());
        tp.setPartialConfirmedAt(Instant.now());
        tp.setPartialProposalShownAt(Objects.requireNonNullElse(tp.getPartialProposalShownAt(), Instant.now()));
        TreinoPlanejado salvo = treinoPlanejadoRepository.save(tp);
        log.info("Parcial confirmado pela importação: planejadoId={}, atletaId={}, fracao={}",
                salvo.getId(), atletaId, proposal.fraction());
        return toDto(salvo, atleta, hoje);
    }

    /** Idempotent: YES. Side Effects: UPDATE em tb_treino_planejado. Tenant-aware: YES. */
    @Override
    @Transactional
    public TreinoHojeDto dismissPartialProposal(UUID atletaId, UUID plannedWorkoutId) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);
        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);
        exigirMesmoPlanejado(tp, plannedWorkoutId);
        if (tp.getStatusTreino() != TreinoExecucaoStatus.PENDENTE) {
            throw new DomainRuleViolationException("O treino de hoje já foi registrado");
        }
        if (tp.getPartialProposalDismissedAt() == null) {
            tp.setPartialProposalDismissedAt(Instant.now());
            // Recusar pode chegar antes do "shown": quem recusou viu a proposta.
            tp.setPartialProposalShownAt(Objects.requireNonNullElse(tp.getPartialProposalShownAt(), Instant.now()));
            tp = treinoPlanejadoRepository.save(tp);
        }
        return toDto(tp, atleta, hoje);
    }

    /** Idempotent: YES — só a primeira exibição é gravada (métrica). Tenant-aware: YES. */
    @Override
    @Transactional
    public TreinoHojeDto markPartialProposalShown(UUID atletaId, UUID plannedWorkoutId) {
        Atleta atleta = validarAtletaNoTenant(atletaId);
        LocalDate hoje = hojeResolver.hojeDe(atleta);
        TreinoPlanejado tp = travarPlanejadoDeHoje(atletaId, hoje);
        exigirMesmoPlanejado(tp, plannedWorkoutId);
        // Só conta exibição de proposta que existe: a métrica é confirmadas ÷ exibidas.
        if (tp.getPartialProposalShownAt() == null && partialProposalResolver
                .resolve(atleta, tp, hoje, TenantContext.getRequiredTenantId()).isPresent()) {
            tp.setPartialProposalShownAt(Instant.now());
            tp = treinoPlanejadoRepository.save(tp);
        }
        return toDto(tp, atleta, hoje);
    }

    private static void exigirMesmoPlanejado(TreinoPlanejado tp, UUID plannedWorkoutId) {
        if (!tp.getId().equals(plannedWorkoutId)) {
            throw new DomainConflictException("O treino de hoje mudou; recarregue e tente de novo");
        }
    }

    private static void rejeitarSeEncerrado(TreinoPlanejado tp) {
        switch (tp.getStatusTreino()) {
            case PERDIDO -> throw new DomainRuleViolationException("Treino marcado como não feito");
            case REALIZADO, CONCLUIDO -> throw new DomainRuleViolationException("Treino já realizado");
            default -> { }
        }
    }

    /** Fração da Q1: etapas concluídas ÷ etapas; sem etapas, duração feita ÷ prescrita; prescrito zero → nula. */
    private @Nullable BigDecimal calcularFracao(TreinoPlanejado tp, @Nullable ExecucaoParcialInputDto input) {
        Integer etapasConcluidas = input != null ? input.etapasConcluidas() : null;
        Integer duracaoFeitaMin = input != null ? input.duracaoFeitaMin() : null;
        BigDecimal fracao;
        if (tp.getEtapas() != null && !tp.getEtapas().isEmpty()) {
            if (etapasConcluidas == null) {
                throw new DomainRuleViolationException("Informe etapas concluídas");
            }
            fracao = BigDecimal.valueOf(etapasConcluidas)
                    .divide(BigDecimal.valueOf(tp.getEtapas().size()), 3, RoundingMode.HALF_UP);
        } else if (tp.getDuracaoMin() != null && !tp.getDuracaoMin().isZero()) {
            if (duracaoFeitaMin == null) {
                throw new DomainRuleViolationException("Informe a duração feita");
            }
            fracao = BigDecimal.valueOf(Duration.ofMinutes(duracaoFeitaMin).toSeconds())
                    .divide(BigDecimal.valueOf(tp.getDuracaoMin().toSeconds()), 3, RoundingMode.HALF_UP);
        } else {
            return null;
        }
        // Aberto nos dois lados, depois do arredondamento: 0 é treino não feito (o caminho é o pulo) e
        // 1 é completo (o caminho é "Concluí"), D17.
        if (fracao.signum() <= 0 || fracao.compareTo(BigDecimal.ONE) >= 0) {
            throw new DomainRuleViolationException("Fração fora de (0, 1)");
        }
        return fracao;
    }

    /**
     * Trava a linha e só então relê (D18): o planejado já está no contexto, e uma consulta com lock
     * devolveria a instância velha; o refresh depois do lockRow lê o que a outra transação commitou.
     */
    private TreinoPlanejado travarPlanejadoDeHoje(UUID atletaId, LocalDate hoje) {
        TreinoPlanejado tp = planejadoDeHoje(atletaId, hoje)
                .orElseThrow(() -> new DomainRuleViolationException("Não há treino planejado para hoje"));
        if (treinoPlanejadoRepository.lockRow(tp.getId(), TenantContext.getRequiredTenantId()).isEmpty()) {
            // Apagado entre a leitura e a trava: é concorrência (D17), não 500 do refresh.
            throw new DomainConflictException("O treino de hoje mudou; recarregue e tente de novo");
        }
        entityManager.refresh(tp);
        return tp;
    }

    private Optional<TreinoPlanejado> planejadoDeHoje(UUID atletaId, LocalDate hoje) {
        // Treino de plano não visível ao atleta responde como "sem treino hoje" (D3).
        return treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(
                        atletaId, TenantContext.getRequiredTenantId(), hoje, hoje)
                .stream().findFirst();
    }

    private TreinoHojeDto toDto(TreinoPlanejado tp, Atleta atleta, LocalDate hoje) {
        List<TreinoHojeDto.EtapaAlvoDto> etapas = tp.getEtapas() == null || tp.getEtapas().isEmpty()
                ? null
                : tp.getEtapas().stream().map(e -> etapaAlvoResolver.resolver(e, atleta)).toList();
        // Duration.ZERO é a sentinela de "não prescrita" (mesma regra do me/home).
        Integer duracaoMin = tp.getDuracaoMin() != null && !tp.getDuracaoMin().isZero()
                ? (int) tp.getDuracaoMin().toMinutes() : null;
        return new TreinoHojeDto(
                hoje,
                tp.getId(),
                tp.getTipoTreino() != null ? tp.getTipoTreino().name() : null,
                tp.getDescricao(),
                duracaoMin,
                tp.getZonaAlvo(),
                tp.getTssPlanejado(),
                tp.getStatusTreino() != null ? tp.getStatusTreino().name() : null,
                tp.getMotivoPulo() != null ? tp.getMotivoPulo().name() : null,
                tp.getPuladoEm(),
                etapas,
                tp.getFracaoExecucao(),
                tp.getTreinoRealizado() != null ? tp.getTreinoRealizado().getId() : null,
                partialProposalResolver.resolve(atleta, tp, hoje, TenantContext.getRequiredTenantId()).orElse(null));
    }

    private Atleta validarAtletaNoTenant(UUID atletaId) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        return atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta não encontrado"));
    }
}
