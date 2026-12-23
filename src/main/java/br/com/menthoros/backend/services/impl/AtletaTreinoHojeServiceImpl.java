package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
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
import java.time.LocalDate;
import java.util.List;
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

        TreinoPlanejado tp = planejadoDeHoje(atletaId, hoje)
                .orElseThrow(() -> new DomainRuleViolationException("Não há treino planejado para hoje"));
        if (tp.getStatusTreino() == TreinoExecucaoStatus.REALIZADO
                || tp.getStatusTreino() == TreinoExecucaoStatus.CONCLUIDO) {
            throw new DomainRuleViolationException("O treino de hoje já foi realizado");
        }

        tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
        tp.setMotivoPulo(motivo);
        tp.setPuladoEm(hojeResolver.agoraDe(atleta));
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

        switch (tp.getStatusTreino()) {
            case PARCIAL -> throw new DomainRuleViolationException("Execução parcial já declarada");
            case PERDIDO -> throw new DomainRuleViolationException("Treino marcado como não feito");
            case REALIZADO, CONCLUIDO -> {
                if (tp.getTreinoRealizado() == null) {
                    throw new DomainRuleViolationException("Treino já realizado");
                }
                log.info("Conclusão repetida, devolvendo o vínculo existente: planejadoId={}, realizadoId={}",
                        tp.getId(), tp.getTreinoRealizado().getId());
                return toDto(tp, atleta, hoje);
            }
            default -> { }
        }

        treinoService.registrarConclusaoDoPlanejado(atleta, tp, hoje);
        log.info("Treino de hoje concluído: planejadoId={}, atletaId={}", tp.getId(), atletaId);
        return toDto(tp, atleta, hoje);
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

        switch (tp.getStatusTreino()) {
            case PERDIDO -> throw new DomainRuleViolationException("Treino marcado como não feito");
            case REALIZADO, CONCLUIDO -> throw new DomainRuleViolationException("Treino já realizado");
            default -> { }
        }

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
        treinoPlanejadoRepository.lockRow(tp.getId(), TenantContext.getRequiredTenantId());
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
                tp.getTreinoRealizado() != null ? tp.getTreinoRealizado().getId() : null);
    }

    private Atleta validarAtletaNoTenant(UUID atletaId) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        return atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta não encontrado"));
    }
}
