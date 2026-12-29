package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.domain.billing.AthleteBilling;
import br.com.menthoros.backend.domain.injury.InjuryClearanceRule;
import br.com.menthoros.backend.dto.input.AtletaInputDto;
import br.com.menthoros.backend.dto.input.LiberacaoTreinoInputDto;
import br.com.menthoros.backend.dto.output.AtletaOutputDto;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.exception.DomainConflictCodeException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.mapper.AtletaMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AssessoriaRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.specification.AtletaSpecification;
import br.com.menthoros.backend.services.helper.CadastroAtletaService;
import br.com.menthoros.backend.services.AthleteContractService;
import br.com.menthoros.backend.services.InjuryClearanceService;
import br.com.menthoros.backend.services.AtletaService;
import br.com.menthoros.backend.services.AthleteInviteService;
import br.com.menthoros.backend.services.TsbService;
import br.com.menthoros.backend.services.helper.LlmCallLedger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AtletaServiceImpl implements AtletaService {

    private final CadastroAtletaService cadastroAtletaService;
    private final AtletaRepository atletaRepository;
    private final AssessoriaRepository assessoriaRepository;
    private final AtletaMapper atletaMapper;
    private final PlanoMetadadosRepository planoMetaDadosRepository;
    private final TsbService tsbService;
    private final AthleteInviteService athleteInviteService;
    private final LlmCallLedger llmCallLedger;
    private final AthleteContractService athleteContractService;
    private final Clock clock;
    private final InjuryClearanceService injuryClearanceService;

    private static final String HAS_TENANT =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).hasTenant()";
    private static final String TENANT_KEY =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).getTenantId()";

    /**
     * Resolve o atleta vinculado a um usuário dentro do tenant da requisição atual.
     *
     * Idempotent: YES — Read-only, sem mutação de estado.
     * Side Effects: NONE
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId() e query tenant-scoped.
     *
     * @param usuarioId UUID do usuário (Usuario.id)
     * @return o Atleta vinculado, ou vazio se não houver vínculo no tenant
     * @throws IllegalArgumentException se usuarioId for null
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<Atleta> findVinculadoAoUsuario(UUID usuarioId) {
        if (usuarioId == null) {
            throw new IllegalArgumentException("usuarioId cannot be null");
        }
        UUID tenantId = TenantContext.getRequiredTenantId();
        return atletaRepository.findByUsuario_IdAndAssessoria_Id(usuarioId, tenantId);
    }

    /**
     * Cria um novo atleta vinculado ao tenant da requisição atual.
     *
     * Idempotent: NO — Cria nova entidade a cada chamada.
     * Side Effects: Database insert (novo Atleta criado)
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId()
     *
     * @param atletaInputDto dados do atleta a ser criado
     * @return Atleta entidade persistida
     * @throws IllegalStateException se o tenant não estiver configurado (ausência de JWT)
     * @throws ResourceNotFoundException se a assessoria do tenant não for encontrada
     */
    @Override
    @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT)
    public Atleta createAtleta(AtletaInputDto atletaInputDto) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        Assessoria assessoria = assessoriaRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Assessoria não encontrada para tenant: " + tenantId));

        Atleta entity = atletaMapper.toEntity(atletaInputDto);
        entity.setAtivo(AtletaStatus.ATIVO);
        entity.setAssessoria(assessoria);
        entity.setRequiresOnboarding(true);
        if (entity.getNivelExperiencia() == null) {
            entity.setNivelExperiencia(NivelExperiencia.INICIANTE);
        }
        return atletaRepository.save(entity);
    }

    /**
     * Atualiza um atleta existente do tenant da requisição atual.
     *
     * <p>Exceção à convenção de PUT como substituição: campo ausente preserva o valor atual, para que um
     * formulário desatualizado não apague dado nem libere lesão. O dia longo que ficar fora dos dias
     * enviados é limpo.</p>
     *
     * Idempotent: YES — Atualizar com os mesmos dados produz o mesmo resultado (com
     *   {@code temLesao = false} a descrição do payload é ignorada, então repetir a liberação não
     *   acrescenta linha nova).
     * Side Effects: Database update (Atleta atualizado). Na transição {@code temLesao true → false}
     *   grava {@code dataUltimaLesao = hoje} e acrescenta a descrição a {@code historicoLesoes};
     *   sem lesão, a descrição gravada vai ao histórico e é limpa.
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId()
     *
     * @param id UUID do atleta a ser atualizado
     * @param atletaInputDto novos dados do atleta
     * @return AtletaOutputDto com os dados atualizados
     * @throws IllegalStateException se o tenant não estiver configurado (ausência de JWT)
     * @throws ResourceNotFoundException se o atleta não for encontrado no tenant
     */
    @Transactional
    @Override
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public AtletaOutputDto updateAtleta(UUID id, AtletaInputDto atletaInputDto) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        // toda edição lê com trava, senão o save sobrescreve um reporte commitado no meio (D7)
        Atleta atleta = atletaRepository.findByIdAndTenantIdForUpdate(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + id));

        boolean tinhaLesao = Boolean.TRUE.equals(atleta.getTemLesao());
        String descricaoAnterior = atleta.getDescricaoLesao();
        if (tinhaLesao && Boolean.FALSE.equals(atletaInputDto.temLesao())) {
            injuryClearanceService.registrarLiberacaoPeloCadastro(atleta);
        }

        atletaMapper.updateEntity(atletaInputDto, atleta);
        if (atletaInputDto.diasDisponiveis() != null && atleta.getDiaPreferidoLongo() != null
                && !atleta.getDiasDisponiveis().contains(atleta.getDiaPreferidoLongo())) {
            atleta.setDiaPreferidoLongo(null);
        }
        // sem campos de lesão no payload a regra não roda: ela limparia a descrição de quem não tem lesão ativa
        if (atletaInputDto.temLesao() != null || atletaInputDto.descricaoLesao() != null) {
            InjuryClearanceRule.apply(atleta, tinhaLesao, descricaoAnterior, LocalDate.now(clock));
        }
        if (tinhaLesao && !Boolean.TRUE.equals(atleta.getTemLesao())) {
            log.info("Lesão liberada: atletaId={}, data={}", atleta.getId(), atleta.getDataUltimaLesao());
        }
        cadastroAtletaService.encerrarSePronto(atleta, false);
        Atleta saved = atletaRepository.save(atleta);
        return comCobranca(atletaMapper.toOutputDto(saved));
    }

    @Transactional
    @Override
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void liberarParaTreino(UUID id, LiberacaoTreinoInputDto input) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        Atleta atleta = atletaRepository.findByIdAndTenantIdForUpdate(id, tenantId)
                .filter(a -> a.getAtivo() != AtletaStatus.INATIVO)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + id));
        CadastroAtletaService.exigirCamposParaLiberar(atleta);

        if (input.temLesao()) {
            if (Boolean.TRUE.equals(atleta.getTemLesao())) {
                injuryClearanceService.cancelarPedidoDeLiberacao(atleta);
                log.info("Descrição de lesão ativa substituída na liberação: atletaId={}", id);
            }
            atleta.setTemLesao(true);
            atleta.setDescricaoLesao(input.descricaoLesao().strip());
        }
        cadastroAtletaService.encerrarSePronto(atleta, true);
        atletaRepository.save(atleta);
    }

    /**
     * Remove (soft delete) um atleta do tenant da requisição atual.
     *
     * Idempotent: YES — Deletar duas vezes é seguro (já está inativo).
     * Side Effects: Database update (Atleta INATIVO; textos de lesão anulados em tb_atleta, tb_injury_event e
     *   no rascunho de onboarding, na mesma transação); encerra o contrato ativo; anula response_json das
     *   Chamadas LLM do atleta no ledger (add-plan-generation-ledger, D7) — best-effort, nunca lança, fora da garantia.
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId()
     *
     * <p>Este é hoje o único "exclusão" que existe em {@code Atleta} — soft delete, a linha
     * permanece. É por isso que o ledger é anonimizado aqui em vez de depender só da FK
     * {@code ON DELETE SET NULL} (que cobriria uma eventual erradicação física futura).
     *
     * @param id UUID do atleta a ser removido
     * @throws IllegalStateException se o tenant não estiver configurado (ausência de JWT)
     * @throws ResourceNotFoundException se o atleta não for encontrado no tenant
     */
    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public void deleteAtleta(UUID id) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        // trava: um reporte concorrente regravaria o texto depois da anonimização (D7)
        Atleta atleta = atletaRepository.findByIdAndTenantIdForUpdate(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + id));

        atleta.setAtivo(AtletaStatus.INATIVO);
        atleta.setDescricaoLesao(null);
        atleta.setHistoricoLesoes(null);
        atletaRepository.save(atleta);
        injuryClearanceService.anonimizarTextos(id);
        // sem atleta não há a quem cobrar: o contrato ativo encerra junto, senão o scheduler gera mensalidade para ninguém
        athleteContractService.findActiveContract(id).ifPresent(c -> athleteContractService.end(id));
        // por último e fora da garantia: o writer do ledger roda em REQUIRES_NEW e nunca lança (log-only)
        llmCallLedger.anonimizarRespostasDoAtleta(id);
    }

    /**
     * Busca um atleta por ID dentro do tenant da requisição atual.
     *
     * Idempotent: YES — Operação de leitura, sem alteração de estado.
     * Side Effects: NONE
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId()
     *
     * @param id UUID do atleta a ser buscado
     * @return AtletaOutputDto com os dados do atleta
     * @throws IllegalStateException se o tenant não estiver configurado (ausência de JWT)
     * @throws ResourceNotFoundException se o atleta não for encontrado no tenant
     */
    @Override
    @Cacheable(value = "atletas", key = "#id + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    @Transactional(readOnly = true)
    public AtletaOutputDto getAtletaById(UUID id) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        Atleta atleta = atletaRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + id));

        Hibernate.initialize(atleta.getProvas());
        Hibernate.initialize(atleta.getDiasDisponiveis());
        return comCobranca(atletaMapper.toOutputDto(atleta));
    }

    /**
     * Lista todos os atletas ativos do tenant da requisição atual, com filtros opcionais.
     *
     * Idempotent: YES — Operação de leitura, sem alteração de estado.
     * Side Effects: NONE
     * Tenant-aware: YES — usa TenantContext.getRequiredTenantId()
     *
     * @param nome filtro opcional por nome (busca parcial)
     * @param nivelExperiencia filtro opcional por nível de experiência
     * @param temLesao filtro opcional por presença de lesão
     * @return lista de AtletaOutputDto com atletas ativos do tenant
     * @throws IllegalStateException se o tenant não estiver configurado (ausência de JWT)
     */
    @Override
    @Cacheable(
        value = "atletas-list",
        key = TENANT_KEY,
        condition = HAS_TENANT + " and #nome == null and #nivelExperiencia == null and #temLesao == null"
    )
    @Transactional(readOnly = true)
    public List<AtletaOutputDto> getAllAtletas(String nome, NivelExperiencia nivelExperiencia, Boolean temLesao) {
        UUID tenantId = TenantContext.getRequiredTenantId();

        Specification<Atleta> spec = Specification
                .where(AtletaSpecification.byTenant(tenantId))
                .and(AtletaSpecification.active());

        if (nome != null && !nome.isBlank()) {
            spec = spec.and(AtletaSpecification.withNameContaining(nome));
        }
        if (nivelExperiencia != null) {
            spec = spec.and(AtletaSpecification.withNivelExperiencia(nivelExperiencia));
        }
        if (temLesao != null) {
            spec = spec.and(AtletaSpecification.withTemLesao(temLesao));
        }

        List<AtletaOutputDto> atletas = atletaRepository.findAll(spec).stream().map(atleta -> {
            Hibernate.initialize(atleta.getDiasDisponiveis());
            Hibernate.initialize(atleta.getProvas());
            return atletaMapper.toOutputDto(atleta);
        }).toList();
        // uma resolução em lote para a lista inteira — sem N+1 (design D4)
        Map<UUID, AthleteBilling> cobranca = athleteContractService.resolveBilling(
                atletas.stream().map(AtletaOutputDto::id).toList(), LocalDate.now(clock));
        return atletas.stream().map(dto -> dto.withBilling(cobranca.get(dto.id()))).toList();
    }

    private AtletaOutputDto comCobranca(AtletaOutputDto dto) {
        return dto.withBilling(athleteContractService.resolveBilling(dto.id(), LocalDate.now(clock)).orElse(null));
    }

    /**
     * Dispara o recálculo completo do histórico de métricas TSB do atleta.
     *
     * Idempotent: NO — Atualiza métricas a cada chamada; dados mudam com o tempo.
     * Side Effects: Database delete + insert/update (métricas diárias e PlanoMetaDados)
     * Tenant-aware: YES — SEC-01: resolve o atleta com findByIdAndTenantId antes de delegar.
     *
     * <p><b>Por que a validação fica aqui e não só no {@code @RequireTenant} do controller:</b>
     * {@code TsbServiceImpl.recalcularHistoricoCompleto} resolve o atleta por {@code findById}
     * global e apaga/reconstrói o histórico — é "Tenant-aware: NO" por contrato e não deve ser
     * alterado para uso interno. Manter a barreira no serviço garante que a operação continue
     * isolada para qualquer chamador (outro controller, job, chamada interna futura) e não apenas
     * para o caminho HTTP que hoje passa pelo aspecto.
     *
     * @param id UUID do atleta cujas métricas serão recalculadas
     * @throws IllegalStateException se não houver tenant no contexto da requisição
     * @throws ResourceNotFoundException se o atleta não pertencer ao tenant atual
     */
    @Override
    public void recalcularMetricasAtleta(UUID id) {
        UUID tenantId = TenantContext.getRequiredTenantId();
        // 404 e não 403: não confirma a existência do recurso em outro tenant.
        atletaRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Atleta não encontrado: " + id));
        tsbService.recalcularHistoricoCompleto(id);
    }

    /**
     * Gera ou reenvia o convite de acesso para o atleta — por token do backend, não mais pelo
     * invite-user do Keycloak Organizations (change add-athlete-invite-token-link).
     *
     * Idempotent: NO — cada chamada (re)envia o convite (efeito externo observável); não duplica Atleta/Usuario.
     * Side Effects: Database insert/update + External API (SMTP) — via AthleteInviteService.
     * Tenant-aware: YES
     *
     * Deliberadamente SEM @Transactional: o serviço delegado envia e-mail fora de transação e
     * depende de a UNIQUE parcial decidir corrida de emissão no próprio insert.
     *
     * @param atletaId UUID do atleta a ser convidado
     * @throws DomainNotFoundException se o atleta não pertencer ao tenant atual
     * @throws DomainRuleViolationException se o atleta não possuir email
     * @throws DomainConflictCodeException (code {@code ATLETA_JA_VINCULADO}) se o atleta já tiver usuário vinculado
     */
    @Override
    public void gerarConvite(UUID atletaId) {
        athleteInviteService.invite(atletaId);
    }

}
