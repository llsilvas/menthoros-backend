package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.AtletaPuloRetroativoService;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Declaração de pulo pelo atleta, de hoje ou de dia passado da semana (fix-weekly-close-jump-reason, D1).
 *
 * <p>Sem {@code @Transactional} na classe, de propósito: o conflito com o fechamento semanal (R7) só
 * aparece no commit, e a retentativa precisa de uma transação nova com contexto limpo
 * ({@link TransactionTemplate}). Um {@code @Transactional} aqui juntaria as duas tentativas na mesma.
 */
@Slf4j
@Service
public class AtletaPuloRetroativoServiceImpl implements AtletaPuloRetroativoService {

    private final AtletaRepository atletaRepository;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final AtletaHojeResolver hojeResolver;
    private final TreinoMapper treinoMapper;
    private final TransactionTemplate tx;

    public AtletaPuloRetroativoServiceImpl(AtletaRepository atletaRepository,
                                           TreinoPlanejadoRepository treinoPlanejadoRepository,
                                           AtletaHojeResolver hojeResolver,
                                           TreinoMapper treinoMapper,
                                           PlatformTransactionManager txManager) {
        this.atletaRepository = atletaRepository;
        this.treinoPlanejadoRepository = treinoPlanejadoRepository;
        this.hojeResolver = hojeResolver;
        this.treinoMapper = treinoMapper;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Idempotent: YES — repetir mantém o primeiro carimbo e só troca o motivo (Q10).
     * Side Effects: UPDATE em tb_treino_planejado (status, motivo_pulo, pulado_em); o plano não muda.
     * Tenant-aware: YES — atleta e treino resolvidos no tenant do contexto.
     */
    @Override
    public TreinoPlanejadoOutputDto pular(UUID atletaId, UUID treinoPlanejadoId, @Nullable MotivoPulo motivo) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        try {
            return tx.execute(s -> aplicar(atletaId, treinoPlanejadoId, motivo, tenantId));
        } catch (OptimisticLockingFailureException e) {
            // R7: o fechamento semanal gravou o mesmo treino antes; relê e reaplica uma única vez.
            log.info("Declaração de pulo perdeu o conflito, reaplicando: treinoId={}, atletaId={}",
                    treinoPlanejadoId, atletaId);
            return tx.execute(s -> aplicar(atletaId, treinoPlanejadoId, motivo, tenantId));
        }
    }

    private TreinoPlanejadoOutputDto aplicar(UUID atletaId, UUID treinoId, @Nullable MotivoPulo motivo, UUID tenantId) {
        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta não encontrado"));
        TreinoPlanejado tp = treinoPlanejadoRepository.findVisivelParaAtleta(treinoId, atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Treino não encontrado"));
        LocalDate hoje = hojeResolver.hojeDe(atleta);

        if (tp.getDataTreino().isAfter(hoje)) {
            throw new DomainRuleViolationException("Treino de dia futuro não pode ser declarado");
        }
        // Q1/Q12: a janela fecha na data, não no status do plano.
        if (hoje.isAfter(tp.getPlanoSemanal().getSemanaFim())) {
            throw new DomainRuleViolationException("A semana deste treino já fechou");
        }
        switch (tp.getStatusTreino()) {
            case PENDENTE -> tp.setStatusTreino(TreinoExecucaoStatus.PERDIDO);
            case PERDIDO -> { }
            // R5: o pulo apagaria a fração declarada.
            case PARCIAL -> throw new DomainRuleViolationException("Execução parcial já declarada");
            case REALIZADO, CONCLUIDO -> throw new DomainRuleViolationException("Treino já realizado");
            default -> throw new DomainRuleViolationException("Estado do treino não aceita declaração de pulo");
        }
        if (tp.getPuladoEm() == null) {
            tp.setPuladoEm(hojeResolver.agoraDe(atleta));
        }
        tp.setMotivoPulo(motivo);
        TreinoPlanejado salvo = treinoPlanejadoRepository.save(tp);
        log.info("Pulo declarado: treinoId={}, atletaId={}, data={}, motivo={}", treinoId, atletaId,
                tp.getDataTreino(), motivo);
        return treinoMapper.toOutputDto(salvo);
    }
}
