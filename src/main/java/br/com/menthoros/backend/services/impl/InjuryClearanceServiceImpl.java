package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.domain.injury.InjuryClearanceRule;
import br.com.menthoros.backend.dto.output.ReporteLesaoOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.ClearanceRequestStatus;
import br.com.menthoros.backend.enums.ClearanceSignal;
import br.com.menthoros.backend.enums.InjuryAuthorRole;
import br.com.menthoros.backend.enums.InjuryEventKind;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.exception.SubjectInvalidoException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.security.AuthenticatedPrincipalResolver;
import br.com.menthoros.backend.services.InjuryClearanceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class InjuryClearanceServiceImpl implements InjuryClearanceService {

    static final String SEM_LESAO_ATIVA = "SEM_LESAO_ATIVA";
    static final String PEDIDO_JA_PENDENTE = "PEDIDO_JA_PENDENTE";
    static final String SEM_PEDIDO_PENDENTE = "SEM_PEDIDO_PENDENTE";
    static final String LESAO_REPORTADA_NAO_VISTA = "LESAO_REPORTADA_NAO_VISTA";

    private static final int LIMITE_TEXTO = 500;
    private static final String HAS_TENANT =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).hasTenant()";
    private static final String TENANT_KEY =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).getTenantId()";

    private final AtletaRepository atletaRepository;
    private final InjuryEventRepository eventRepository;
    private final PerfilOnboardingAtletaRepository perfilOnboardingRepository;
    private final AuthenticatedPrincipalResolver principalResolver;
    private final Clock clock;

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public ReporteLesaoOutputDto report(UUID atletaId, String descricao) {
        UUID autor = subjectComoUuid();
        String texto = textoOuNulo(descricao);
        Atleta atleta = atletaAtivoTravado(atletaId);
        boolean lesaoAtiva = Boolean.TRUE.equals(atleta.getTemLesao());

        if (!lesaoAtiva) {
            if (texto == null) {
                throw new IllegalArgumentException("descricao é obrigatória quando não há lesão ativa");
            }
            atleta.setTemLesao(true);
            atleta.setDescricaoLesao(texto);
            atletaRepository.save(atleta);
        } else {
            // dor de novo com pedido aberto: o pedido deixa de valer e o reporte volta à fila
            pedidoPendente(atleta).ifPresent(p -> resolver(p, ClearanceRequestStatus.CANCELLED));
        }
        gravar(atleta, InjuryEventKind.REPORTED, InjuryAuthorRole.ATHLETE, autor, null, texto, null);
        return new ReporteLesaoOutputDto(Boolean.TRUE.equals(atleta.getTemLesao()), atleta.getDescricaoLesao());
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void requestClearance(UUID atletaId, ClearanceSignal tipo) {
        UUID autor = subjectComoUuid();
        Atleta atleta = atletaAtivoTravado(atletaId);
        exigirLesaoAtiva(atleta);
        if (pedidoPendente(atleta).isPresent()) {
            throw new DomainConflictCodeException(PEDIDO_JA_PENDENTE, "Já existe um pedido de liberação em aberto.");
        }
        gravar(atleta, InjuryEventKind.CLEARANCE_REQUESTED, InjuryAuthorRole.ATHLETE, autor, tipo, null,
                ClearanceRequestStatus.PENDING);
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void confirm(UUID atletaId, String observacao) {
        UUID autor = subjectComoUuid();
        String texto = textoOuNulo(observacao);
        Atleta atleta = atletaTravado(atletaId);
        exigirLesaoAtiva(atleta);
        UUID tenantId = atleta.getAssessoria().getId();

        if (eventRepository.existeReporteEmAberto(tenantId, atletaId)) {
            throw new DomainConflictCodeException(LESAO_REPORTADA_NAO_VISTA,
                    "O atleta reportou dor ou lesão e o treinador ainda não deu ciência.");
        }
        Optional<InjuryEvent> pendente = pedidoPendente(atleta);
        if (pendente.isEmpty() && ultimoPedidoRecusado(atleta)) {
            throw new DomainConflictCodeException(SEM_PEDIDO_PENDENTE,
                    "O pedido do atleta já foi recusado. Para liberar, use o cadastro do atleta.");
        }
        InjuryClearanceRule.apply(atleta, LocalDate.now(clock));
        atletaRepository.save(atleta);
        pendente.ifPresent(p -> resolver(p, ClearanceRequestStatus.CONFIRMED));
        gravar(atleta, InjuryEventKind.CLEARED, InjuryAuthorRole.COACH, autor, null, texto, null);
        log.info("Lesão liberada: atletaId={}", atletaId);
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void decline(UUID atletaId, String observacao) {
        UUID autor = subjectComoUuid();
        String texto = textoOuNulo(observacao);
        Atleta atleta = atletaTravado(atletaId);
        InjuryEvent pendente = pedidoPendente(atleta).orElseThrow(() ->
                new DomainConflictCodeException(SEM_PEDIDO_PENDENTE, "Não há pedido de liberação em aberto."));
        resolver(pendente, ClearanceRequestStatus.DECLINED);
        gravar(atleta, InjuryEventKind.CLEARANCE_DECLINED, InjuryAuthorRole.COACH, autor, null, texto, null);
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void acknowledge(UUID atletaId) {
        UUID autor = subjectComoUuid();
        Atleta atleta = atletaTravado(atletaId);
        if (!eventRepository.existeReporteEmAberto(atleta.getAssessoria().getId(), atletaId)) {
            return;
        }
        gravar(atleta, InjuryEventKind.ACKNOWLEDGED, InjuryAuthorRole.COACH, autor, null, null, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void registrarLiberacaoPeloCadastro(Atleta atleta) {
        UUID autor = subjectComoUuid();
        if (eventRepository.existeReporteEmAberto(atleta.getAssessoria().getId(), atleta.getId())) {
            throw new DomainConflictCodeException(LESAO_REPORTADA_NAO_VISTA,
                    "O atleta reportou dor ou lesão e o treinador ainda não deu ciência.");
        }
        pedidoPendente(atleta).ifPresent(p -> resolver(p, ClearanceRequestStatus.CONFIRMED));
        gravar(atleta, InjuryEventKind.CLEARED, InjuryAuthorRole.COACH, autor, null, null, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelarPedidoDeLiberacao(Atleta atleta) {
        pedidoPendente(atleta).ifPresent(p -> resolver(p, ClearanceRequestStatus.CANCELLED));
    }

    @Override
    public void anonimizarTextos(UUID atletaId) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        int eventos = eventRepository.anonimizarTextos(tenantId, atletaId);
        // o rascunho continua existindo: o OnboardingMapper o devolve e o texto não pode estar nele
        perfilOnboardingRepository.findByAtletaIdAndTenantId(atletaId, tenantId).ifPresent(p -> {
            p.setDescricaoLesao(null);
            p.setHistoricoLesoes(null);
            perfilOnboardingRepository.save(p);
        });
        log.info("Textos de lesão anonimizados: atletaId={}, eventos={}", atletaId, eventos);
    }

    // ---- helpers ----

    /** Primeira leitura do atleta na transação: a trava vale (D7). O 404 vem do tenant no filtro. */
    private Atleta atletaTravado(UUID atletaId) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        return atletaRepository.findByIdAndTenantIdForUpdate(atletaId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + atletaId));
    }

    /** Ações do atleta: INATIVO é 404, checado no atleta lido com a trava (CA37). */
    private Atleta atletaAtivoTravado(UUID atletaId) {
        Atleta atleta = atletaTravado(atletaId);
        if (atleta.getAtivo() == AtletaStatus.INATIVO) {
            throw new ResourceNotFoundException("Atleta não encontrado: " + atletaId);
        }
        return atleta;
    }

    private static void exigirLesaoAtiva(Atleta atleta) {
        if (!Boolean.TRUE.equals(atleta.getTemLesao())) {
            throw new DomainConflictCodeException(SEM_LESAO_ATIVA, "O atleta não tem lesão ativa.");
        }
    }

    private Optional<InjuryEvent> pedidoPendente(Atleta atleta) {
        return eventRepository.ultimoPedidoDoEpisodio(atleta.getAssessoria().getId(), atleta.getId())
                .filter(p -> p.getRequestStatus() == ClearanceRequestStatus.PENDING);
    }

    private boolean ultimoPedidoRecusado(Atleta atleta) {
        return eventRepository.ultimoPedidoDoEpisodio(atleta.getAssessoria().getId(), atleta.getId())
                .map(p -> p.getRequestStatus() == ClearanceRequestStatus.DECLINED)
                .orElse(false);
    }

    private void resolver(InjuryEvent pedido, ClearanceRequestStatus novoStatus) {
        pedido.setRequestStatus(novoStatus);
        pedido.setResolvedAt(OffsetDateTime.now(clock));
        eventRepository.saveAndFlush(pedido);
    }

    private void gravar(Atleta atleta, InjuryEventKind kind, InjuryAuthorRole papel, UUID autor,
                        ClearanceSignal sinal, String texto, ClearanceRequestStatus status) {
        eventRepository.saveAndFlush(InjuryEvent.builder()
                .tenantId(atleta.getAssessoria().getId()).athleteId(atleta.getId())
                .kind(kind).authorRole(papel).authorUserId(autor)
                .signal(sinal).text(texto).requestStatus(status).build());
    }

    /** {@code sub} do JWT como UUID; um valor que não é UUID é token quebrado e não grava nada. */
    private UUID subjectComoUuid() {
        try {
            return UUID.fromString(principalResolver.getCurrentSubject());
        } catch (IllegalArgumentException e) {
            throw new SubjectInvalidoException();
        }
    }

    private static String textoOuNulo(String texto) {
        if (texto == null || texto.isBlank()) {
            return null;
        }
        String limpo = texto.strip();
        if (limpo.length() > LIMITE_TEXTO) {
            throw new IllegalArgumentException("texto acima de " + LIMITE_TEXTO + " caracteres");
        }
        return limpo;
    }
}
