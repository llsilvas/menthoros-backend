package br.com.menthoros.backend.services.onboarding.impl;

import br.com.menthoros.backend.domain.planner.AthleteBaseline;
import br.com.menthoros.backend.domain.planner.AthleteConstraints;
import br.com.menthoros.backend.domain.planner.InjuryRiskLevel;
import br.com.menthoros.backend.domain.planner.OnboardingContext;
import br.com.menthoros.backend.domain.planner.PlanningPolicy;
import br.com.menthoros.backend.domain.planner.TrainingPhase;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.AthleteBaselineHistory;
import br.com.menthoros.backend.entity.AthleteBaselineState;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.entity.Prova;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.config.external.GarminProperties;
import br.com.menthoros.backend.enums.CanalIntegracao;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.enums.DistanciaProva;
import br.com.menthoros.backend.enums.ProvaStatus;
import br.com.menthoros.backend.enums.TipoProva;
import br.com.menthoros.backend.exception.AccessDeniedException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.repository.AthleteBaselineHistoryRepository;
import br.com.menthoros.backend.repository.AthleteBaselineStateRepository;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import br.com.menthoros.backend.repository.PlanoTreinoRepository;
import br.com.menthoros.backend.repository.ProvaRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.helper.CadastroAtletaService;
import br.com.menthoros.backend.services.AtletaProgressService;
import br.com.menthoros.backend.services.helper.ProvaEnricher;
import br.com.menthoros.backend.services.onboarding.ActivityDedupService;
import br.com.menthoros.backend.services.onboarding.ActivityNormalizer;
import br.com.menthoros.backend.services.onboarding.BaselineCalculator;
import br.com.menthoros.backend.services.onboarding.BaselineResult;
import br.com.menthoros.backend.services.onboarding.CalibrationEvaluation;
import br.com.menthoros.backend.services.onboarding.CalibrationService;
import br.com.menthoros.backend.domain.planner.CalibrationStage;
import br.com.menthoros.backend.services.onboarding.CalibrationStatusResult;
import br.com.menthoros.backend.services.onboarding.ConfidenceScoreResult;
import br.com.menthoros.backend.services.onboarding.ConfidenceScorer;
import br.com.menthoros.backend.services.onboarding.ConfidenceScorerInput;
import br.com.menthoros.backend.services.onboarding.ConfidenceTier;
import br.com.menthoros.backend.services.onboarding.NormalizedActivity;
import br.com.menthoros.backend.services.onboarding.OnboardingConclusionResult;
import br.com.menthoros.backend.services.onboarding.OnboardingDraftInput;
import br.com.menthoros.backend.services.onboarding.OnboardingService;
import br.com.menthoros.backend.services.onboarding.PlanningPolicyResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Component;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Implementacao do OnboardingService (design.md, athlete-onboarding-baseline) —
 * orquestrador fino: cada colaborador ja e testado isoladamente, este servico
 * so compoe a chamada e monta o {@code OnboardingContext}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OnboardingServiceImpl implements OnboardingService {

    private static final int JANELA_PROVA_RECENTE_DIAS = 90;
    private static final String EVENTO_RECALCULO_ONBOARDING_CONTEXT = "RECALCULO_ONBOARDING_CONTEXT";

    private static final String HAS_TENANT =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).hasTenant()";
    private static final String TENANT_KEY =
            "T(br.com.menthoros.backend.multitenancy.TenantContext).getTenantId()";

    private final CadastroAtletaService cadastroAtletaService;
    private final AtletaRepository atletaRepository;
    private final TreinoRealizadoRepository treinoRealizadoRepository;
    private final PerfilOnboardingAtletaRepository perfilOnboardingAtletaRepository;
    private final AthleteBaselineStateRepository athleteBaselineStateRepository;
    private final AthleteBaselineHistoryRepository athleteBaselineHistoryRepository;
    private final ProvaRepository provaRepository;
    private final ActivityNormalizer activityNormalizer;
    private final ActivityDedupService activityDedupService;
    private final BaselineCalculator baselineCalculator;
    private final ConfidenceScorer confidenceScorer;
    private final PlanningPolicyResolver planningPolicyResolver;
    private final CalibrationService calibrationService;
    private final AtletaProgressService atletaProgressService;
    private final ProvaEnricher provaEnricher;
    private final GarminProperties garminProperties;
    private final PlanoTreinoRepository planoTreinoRepository;
    private final EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public boolean possuiBaseline(UUID atletaId, UUID tenantId) {
        if (atletaId == null || tenantId == null) {
            throw new IllegalArgumentException("atletaId e tenantId nao podem ser nulos");
        }
        return athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId).isPresent();
    }

    @Override
    @Transactional
    public OnboardingContext montarContexto(UUID atletaId, UUID tenantId) {
        if (atletaId == null || tenantId == null) {
            throw new IllegalArgumentException("atletaId e tenantId nao podem ser nulos");
        }

        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta nao encontrado: " + atletaId));

        Optional<PerfilOnboardingAtleta> perfil = perfilOnboardingAtletaRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId);

        List<NormalizedActivity> historicoDeduplicado = normalizarEDeduplicarHistorico(atletaId, tenantId);

        BaselineResult baseline = baselineCalculator.calcular(
                atletaId, atleta.getNivelExperiencia(), historicoDeduplicado);

        ConfidenceScorerInput confidenceInput = montarConfidenceInput(atleta, perfil, historicoDeduplicado);
        ConfidenceScoreResult confidenceScore = confidenceScorer.calcular(confidenceInput);

        PlanningPolicy planningPolicy = planningPolicyResolver.resolver(confidenceScore.tier());

        AthleteBaselineState estado = persistirBaselineSnapshot(atletaId, tenantId, baseline, confidenceScore);
        CalibrationStage calibrationStage = resolverCalibrationStage(estado);

        AthleteBaseline athleteBaseline = new AthleteBaseline(baseline.ctl(), LocalDate.now());
        AthleteConstraints constraints = montarConstraints(atleta, perfil);
        double confidenceScoreNormalizado = confidenceScore.scoreBruto() / 100.0;

        log.info("OnboardingContext montado para atleta {}: ctl={}, confidenceScore={}, tier={}, calibrationStage={}",
                atletaId, baseline.ctl(), confidenceScoreNormalizado, confidenceScore.tier(), calibrationStage);

        return new OnboardingContext(athleteBaseline, confidenceScoreNormalizado, planningPolicy, constraints, calibrationStage);
    }

    @Override
    @Transactional
    public Prova criarOuAtualizarProvaAlvo(UUID atletaId, UUID tenantId, LocalDate dataProva,
                                            TipoProva tipoProva, DistanciaProva distancia,
                                            BigDecimal distanciaKm, String nomeProva) {
        if (atletaId == null || tenantId == null || dataProva == null || tipoProva == null || distancia == null) {
            throw new IllegalArgumentException(
                    "atletaId, tenantId, dataProva, tipoProva e distancia nao podem ser nulos");
        }
        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta nao encontrado: " + atletaId));

        List<Prova> provasAlvoAtuais = provaRepository.findByAtletaAndProvaAlvoTrue(atleta);

        Prova provaAlvo = provasAlvoAtuais.stream()
                .filter(p -> dataProva.equals(p.getDataProva()) && distancia == p.getDistancia())
                .findFirst()
                .orElseGet(Prova::new);

        if (provaAlvo.getId() == null) {
            provaAlvo.setAtleta(atleta);
            provaAlvo.setAssessoria(atleta.getAssessoria());
            provaAlvo.setDataProva(dataProva);
            provaAlvo.setDistancia(distancia);
            provaAlvo.setStatusProva(ProvaStatus.PLANEJADA);
        }
        provaAlvo.setTipoProva(tipoProva);
        provaAlvo.setDistanciaKm(distanciaKm);
        provaAlvo.setNomeProva(nomeProva != null && !nomeProva.isBlank() ? nomeProva : "Prova alvo (onboarding)");
        provaAlvo.setProvaAlvo(true);

        provaEnricher.aplicarDerivados(provaAlvo);

        Prova salva = provaRepository.save(provaAlvo);

        provasAlvoAtuais.stream()
                .filter(p -> !p.getId().equals(salva.getId()))
                .forEach(p -> {
                    // Trava antes de arquivar (add-season-plan-generate-tracer, D13): uma geração
                    // em curso sobre esta alvo termina antes, e o arquivamento a encontra. Refresh,
                    // não consulta com lock: `p` já está no contexto e a consulta devolveria o estado velho.
                    entityManager.refresh(p, LockModeType.PESSIMISTIC_WRITE);
                    p.setProvaAlvo(false);
                    provaRepository.save(p);
                    // Mesma regra de ProvaServiceImpl.garantirAlvoUnica: a alvo que perdeu o posto
                    // leva suas temporadas abertas a ARCHIVED.
                    planoTreinoRepository.archiveOpenSeasons(
                            p.getId(), tenantId, PlanoTreinoRepository.REASON_TARGET_REPLACED);
                });

        return salva;
    }

    @Override
    @Transactional
    public PerfilOnboardingAtleta salvarRascunho(
            UUID atletaId, UUID tenantId, OnboardingDraftInput input) {
        if (atletaId == null || tenantId == null || input == null) {
            throw new IllegalArgumentException("atletaId, tenantId e input nao podem ser nulos");
        }
        validarPosse(atletaId);
        validarCanalPorMarca(input.canalIntegracao(), input.dispositivoMarca());
        atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta nao encontrado: " + atletaId));

        PerfilOnboardingAtleta perfil = perfilOnboardingAtletaRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId)
                .orElseGet(() -> {
                    PerfilOnboardingAtleta novo = new PerfilOnboardingAtleta();
                    Atleta ref = new Atleta();
                    ref.setId(atletaId);
                    novo.setAtleta(ref);
                    novo.setTenantId(tenantId);
                    return novo;
                });

        perfil.setObjetivo(input.objetivo());
        perfil.setNivelExperiencia(input.nivelExperiencia());
        perfil.setDiasDisponiveis(input.diasDisponiveis());
        perfil.setVolumeSemanalMax(input.volumeSemanalMax());
        perfil.setTemLesao(input.temLesao());
        perfil.setDescricaoLesao(input.descricaoLesao());
        perfil.setDataUltimaLesao(input.dataUltimaLesao());
        perfil.setHistoricoLesoes(input.historicoLesoes());
        perfil.setMaiorTreinoRecenteKm(input.maiorTreinoRecenteKm());
        perfil.setDuracaoDisponivelMin(input.duracaoDisponivelMin());
        perfil.setRestricoes(input.restricoes());
        perfil.setModalidade(input.modalidade());
        perfil.setPercepcaoCondicionamento(input.percepcaoCondicionamento());
        perfil.setPreenchidoPorCoach(input.preenchidoPorCoach());
        perfil.setCanalIntegracao(input.canalIntegracao());
        perfil.setDispositivoMarca(input.dispositivoMarca());
        perfil.setDispositivoModelo(input.dispositivoModelo());

        return perfilOnboardingAtletaRepository.save(perfil);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PerfilOnboardingAtleta> buscarRascunho(UUID atletaId, UUID tenantId, boolean chamadorEhCoach) {
        if (atletaId == null || tenantId == null) {
            throw new IllegalArgumentException("atletaId e tenantId nao podem ser nulos");
        }
        validarPosseOuCoach(atletaId, chamadorEhCoach);
        Optional<PerfilOnboardingAtleta> perfil = perfilOnboardingAtletaRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId);
        // diasDisponiveis e @ElementCollection LAZY: sem open-in-view (application.yml), o controller
        // serializa a resposta fora da transacao — inicializa aqui, mesmo padrao de
        // AtletaServiceImpl.Hibernate.initialize(atleta.getDiasDisponiveis()), para evitar
        // LazyInitializationException/HttpMessageNotWritableException no GET.
        perfil.ifPresent(p -> Hibernate.initialize(p.getDiasDisponiveis()));
        return perfil;
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "atletas", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "atletas-list", key = TENANT_KEY, condition = HAS_TENANT),
            @CacheEvict(value = "metadados-atleta", key = "#atletaId + '_' + " + TENANT_KEY, condition = HAS_TENANT)
    })
    public OnboardingConclusionResult concluirOnboarding(UUID atletaId, UUID tenantId,
            LocalDate dataProva, TipoProva tipoProva, DistanciaProva distancia, BigDecimal distanciaKm, String nomeProva) {
        if (atletaId == null || tenantId == null) {
            throw new IllegalArgumentException("atletaId e tenantId nao podem ser nulos");
        }
        validarPosse(atletaId);
        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta nao encontrado: " + atletaId));
        // O validarPosseOuCoach já carregou o Atleta no contexto (o resolver junta a
        // transação), então uma consulta com FOR UPDATE devolveria a instância velha. Trava a linha e só então
        // faz o refresh: refresh(.., PESSIMISTIC_WRITE) leria os dados antes da trava (follow-on locking do
        // Hibernate, HHH000444). Ver ADR-0016.
        atletaRepository.lockRow(atletaId, tenantId);
        entityManager.refresh(atleta);
        PerfilOnboardingAtleta perfil = perfilOnboardingAtletaRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Rascunho de onboarding nao encontrado para atleta: " + atletaId));

        // O rascunho aceita marca nula (o relógio é uma etapa tardia do formulário); aqui ela é exigida.
        if (perfil.getDispositivoMarca() == null) {
            throw new DomainRuleViolationException("dispositivoMarca e obrigatorio para concluir o onboarding");
        }

        if (CadastroAtletaService.pendente(atleta) && perfil.getTemLesao() == null) {
            throw new DomainRuleViolationException("Informe se ha alguma lesao para concluir o onboarding");
        }

        // A lesão do rascunho só entra na primeira conclusão e nunca por cima de uma lesão ativa: o atleta
        // pode ter reportado depois de preencher o rascunho, e o rascunho antigo viraria true → false (D8).
        boolean primeiraConclusao = !"COMPLETO".equals(perfil.getStatus());
        boolean copiaLesao = primeiraConclusao && perfil.getTemLesao() != null
                && !Boolean.TRUE.equals(atleta.getTemLesao());
        if (copiaLesao && perfil.getTemLesao() && !preenchido(perfil.getDescricaoLesao())) {
            throw new DomainRuleViolationException("Descreva a lesao para concluir o onboarding");
        }

        // A resposta do atleta prevalece (DEC-20), mas o que ele não respondeu não apaga o que está gravado.
        // O nível é só do treinador (DEC-8) e não vem do rascunho.
        if (preenchido(perfil.getObjetivo())) {
            atleta.setObjetivo(perfil.getObjetivo());
        }
        if (perfil.getDiasDisponiveis() != null && !perfil.getDiasDisponiveis().isEmpty()) {
            // copia para uma nova lista — reusar a mesma instancia (colecao gerenciada do Hibernate)
            // entre Atleta.diasDisponiveis e PerfilOnboardingAtleta.diasDisponiveis causa
            // "Found shared references to a collection" no flush (achado ao testar manualmente a
            // conclusao do onboarding, task 9.1)
            atleta.setDiasDisponiveis(new ArrayList<>(perfil.getDiasDisponiveis()));
            if (atleta.getDiaPreferidoLongo() != null
                    && !atleta.getDiasDisponiveis().contains(atleta.getDiaPreferidoLongo())) {
                atleta.setDiaPreferidoLongo(null);
            }
        }
        if (perfil.getVolumeSemanalMax() != null) {
            atleta.setVolumeSemanalMax(perfil.getVolumeSemanalMax());
        }
        if (copiaLesao) {
            atleta.setTemLesao(perfil.getTemLesao());
            // detalhe não preenchido não apaga o histórico (CA10)
            if (preenchido(perfil.getDescricaoLesao())) {
                atleta.setDescricaoLesao(perfil.getDescricaoLesao());
            }
            if (perfil.getDataUltimaLesao() != null) {
                atleta.setDataUltimaLesao(perfil.getDataUltimaLesao());
            }
            if (preenchido(perfil.getHistoricoLesoes())) {
                atleta.setHistoricoLesoes(acumular(atleta.getHistoricoLesoes(), perfil.getHistoricoLesoes()));
            }
        }
        atletaRepository.save(atleta);

        perfil.setStatus("COMPLETO");
        PerfilOnboardingAtleta perfilConcluido = perfilOnboardingAtletaRepository.save(perfil);
        cadastroAtletaService.encerrarSePronto(atleta, false);

        // Prova alvo opcional (improve-athlete-onboarding-usability): sem dataProva, conclui sem
        // prova — o atleta cadastra depois em Provas. Com dataProva, a prova tem de vir inteira.
        Prova provaAlvo = null;
        if (dataProva != null) {
            if (tipoProva == null || distancia == null) {
                throw new DomainRuleViolationException(
                        "Para registrar a prova alvo no onboarding, informe tipoProva e distancia junto com dataProva");
            }
            provaAlvo = criarOuAtualizarProvaAlvo(atletaId, tenantId, dataProva, tipoProva, distancia, distanciaKm, nomeProva);
        }
        OnboardingContext context = montarContexto(atletaId, tenantId);
        ConfidenceTier tier = athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId)
                .map(AthleteBaselineState::getConfidenceTier)
                .map(ConfidenceTier::valueOf)
                .orElse(null);

        return new OnboardingConclusionResult(perfilConcluido, provaAlvo, context, tier);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CalibrationStatusResult> obterStatusCalibracao(UUID atletaId, UUID tenantId, boolean chamadorEhCoach) {
        if (atletaId == null || tenantId == null) {
            throw new IllegalArgumentException("atletaId e tenantId nao podem ser nulos");
        }
        validarPosseOuCoach(atletaId, chamadorEhCoach);

        AthleteBaselineState estado = athleteBaselineStateRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId)
                .orElse(null);
        if (estado == null || estado.getCalibracaoIniciadaEm() == null) {
            return Optional.empty();
        }

        int semanaDesdeInicioCalibracao = calcularSemanaDesdeInicioCalibracao(estado.getCalibracaoIniciadaEm(), LocalDate.now());
        CalibrationStage stage = calibrationService.determinarEstagio(semanaDesdeInicioCalibracao);

        return Optional.of(new CalibrationStatusResult(
                TrainingPhase.CALIBRATION, stage, semanaDesdeInicioCalibracao, estado.getConfidenceScore()));
    }

    /** O histórico guarda as liberações do sistema: o texto do atleta entra depois, sem substituir. */
    private static String acumular(String gravado, String informado) {
        return !preenchido(gravado) || gravado.equals(informado) ? informado : gravado + "\n" + informado;
    }

    private static boolean preenchido(String texto) {
        return texto != null && !texto.isBlank();
    }

    /**
     * D9 de garmin-connection: o canal GARMIN so vale para relogio Garmin, e com o canal habilitado
     * o relogio Garmin so vale com canal GARMIN. Canal nulo passa — o rascunho e parcial (CA8).
     */
    private void validarCanalPorMarca(CanalIntegracao canal, DispositivoMarca marca) {
        if (canal == null) {
            return;
        }
        if (canal == CanalIntegracao.GARMIN && marca != DispositivoMarca.GARMIN) {
            throw new DomainRuleViolationException(
                    "O canal GARMIN so e valido para relogio Garmin (marca informada: " + marca + ")");
        }
        if (garminProperties.habilitado() && marca == DispositivoMarca.GARMIN && canal != CanalIntegracao.GARMIN) {
            throw new DomainRuleViolationException(
                    "Para relogio Garmin o canal deve ser GARMIN (canal informado: " + canal + ")");
        }
    }

    /**
     * Bloqueia acesso de um atleta ao onboarding de outro atleta do mesmo tenant (IDOR) — mesmo
     * padrao de {@code CheckinProntidaoServiceImpl.validarPosseOuAdmin}. {@code @RequireTenant}
     * no controller so valida que {@code atletaId} pertence ao tenant, nao que pertence ao
     * chamador.
     */
    private void validarPosse(UUID atletaId) {
        UUID atletaIdAtual = atletaProgressService.resolverAtletaIdAtual();
        if (!atletaIdAtual.equals(atletaId)) {
            throw new AccessDeniedException("Atleta so pode acessar o proprio onboarding");
        }
    }

    /** Só para leituras: TECNICO/ADMIN leem qualquer atleta do tenant; as escritas usam validarPosse. */
    private void validarPosseOuCoach(UUID atletaId, boolean chamadorEhCoach) {
        if (!chamadorEhCoach) {
            validarPosse(atletaId);
        }
    }

    /**
     * Semana desde o inicio da calibracao — 1 na propria semana de {@code calibracaoIniciadaEm},
     * incrementando a cada semana seguinte. Extraido para um unico ponto (correcao QA 2026-07-21,
     * achado do clean-code-reviewer) — antes duplicado entre {@code obterStatusCalibracao} e
     * {@code avaliarCalibracaoSeAplicavel}, com risco de divergencia silenciosa se o timezone ou
     * arredondamento mudasse em um lugar so.
     */
    private int calcularSemanaDesdeInicioCalibracao(Instant calibracaoIniciadaEm, LocalDate dataReferencia) {
        LocalDate inicioCalibracao = calibracaoIniciadaEm.atZone(ZoneId.systemDefault()).toLocalDate();
        return (int) ChronoUnit.WEEKS.between(inicioCalibracao, dataReferencia) + 1;
    }

    @Override
    @Transactional
    public Optional<CalibrationEvaluation> avaliarCalibracaoSeAplicavel(
            UUID atletaId, UUID tenantId, LocalDate dataReferenciaSemana, InjuryRiskLevel injuryRiskLevel) {
        if (atletaId == null || tenantId == null || dataReferenciaSemana == null || injuryRiskLevel == null) {
            throw new IllegalArgumentException(
                    "atletaId, tenantId, dataReferenciaSemana e injuryRiskLevel nao podem ser nulos");
        }

        AthleteBaselineState estado = athleteBaselineStateRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId)
                .orElse(null);
        if (estado == null || estado.getCalibracaoIniciadaEm() == null) {
            return Optional.empty();
        }

        Atleta atleta = atletaRepository.findByIdAndTenantId(atletaId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Atleta nao encontrado: " + atletaId));

        int semanaDesdeInicioCalibracao = calcularSemanaDesdeInicioCalibracao(estado.getCalibracaoIniciadaEm(), dataReferenciaSemana);

        List<NormalizedActivity> historicoDeduplicado = normalizarEDeduplicarHistorico(atletaId, tenantId);
        Optional<PerfilOnboardingAtleta> perfil = perfilOnboardingAtletaRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId);
        ConfidenceScorerInput confidenceInput = montarConfidenceInput(atleta, perfil, historicoDeduplicado);

        CalibrationEvaluation evaluation = calibrationService.avaliarSemana(
                atletaId, tenantId, semanaDesdeInicioCalibracao, dataReferenciaSemana,
                atleta.getNivelExperiencia(), historicoDeduplicado, confidenceInput, injuryRiskLevel);

        if (evaluation.elegivelParaSairDaCalibracao()) {
            estado.setCalibracaoIniciadaEm(null);
            athleteBaselineStateRepository.save(estado);
        }

        return Optional.of(evaluation);
    }

    private List<NormalizedActivity> normalizarEDeduplicarHistorico(UUID atletaId, UUID tenantId) {
        List<TreinoRealizado> historicoBruto = treinoRealizadoRepository.findByAtletaIdAndTenantIdOrderByDataTreinoDesc(atletaId, tenantId);
        List<NormalizedActivity> normalizado = historicoBruto.stream()
                .map(activityNormalizer::toCanonical)
                .toList();
        return activityDedupService.deduplicar(normalizado, tenantId);
    }

    private ConfidenceScorerInput montarConfidenceInput(
            Atleta atleta, Optional<PerfilOnboardingAtleta> perfil, List<NormalizedActivity> historico) {
        boolean onboardingCompleto = perfil.map(PerfilOnboardingAtleta::isCompleto).orElse(false);
        boolean preenchidoPorCoach = perfil.map(PerfilOnboardingAtleta::isPreenchidoPorCoach).orElse(false);
        boolean temProvaRecente = temProvaRecente(atleta);
        DispositivoMarca dispositivoMarca = perfil.map(PerfilOnboardingAtleta::getDispositivoMarca).orElse(null);

        return new ConfidenceScorerInput(
                historico,
                onboardingCompleto,
                atleta.getFcMaxima(),
                atleta.getFcRepouso(),
                atleta.getPaceLimiar(),
                temProvaRecente,
                preenchidoPorCoach,
                dispositivoMarca
        );
    }

    private boolean temProvaRecente(Atleta atleta) {
        if (atleta.getProvas() == null) {
            return false;
        }
        LocalDate limite = LocalDate.now().minusDays(JANELA_PROVA_RECENTE_DIAS);
        return atleta.getProvas().stream()
                .map(Prova::getDataProva)
                .filter(java.util.Objects::nonNull)
                .anyMatch(data -> !data.isBefore(limite) && !data.isAfter(LocalDate.now()));
    }

    private AthleteConstraints montarConstraints(Atleta atleta, Optional<PerfilOnboardingAtleta> perfil) {
        List<java.time.DayOfWeek> diasDisponiveis = atleta.getDiasDisponiveis() == null
                ? List.of()
                : atleta.getDiasDisponiveis().stream().map(this::mapDiaSemana).toList();
        Integer duracaoMaximaMinutos = perfil.map(PerfilOnboardingAtleta::getDuracaoDisponivelMin).orElse(null);
        Integer maxSessoesPorSemana = diasDisponiveis.isEmpty() ? null : diasDisponiveis.size();

        return new AthleteConstraints(diasDisponiveis, maxSessoesPorSemana, duracaoMaximaMinutos, List.of());
    }

    private java.time.DayOfWeek mapDiaSemana(br.com.menthoros.backend.enums.DiaSemana dia) {
        return switch (dia) {
            case DOMINGO -> java.time.DayOfWeek.SUNDAY;
            case SEGUNDA -> java.time.DayOfWeek.MONDAY;
            case TERCA -> java.time.DayOfWeek.TUESDAY;
            case QUARTA -> java.time.DayOfWeek.WEDNESDAY;
            case QUINTA -> java.time.DayOfWeek.THURSDAY;
            case SEXTA -> java.time.DayOfWeek.FRIDAY;
            case SABADO -> java.time.DayOfWeek.SATURDAY;
        };
    }

    /**
     * Persiste o estado ATUAL do baseline (upsert, 1 linha por atleta) e uma linha nova no
     * histórico append-only (sessão de grilling 2026-07-21) — o estado sozinho não preserva a
     * evolução do score durante a calibração, dado necessário para calibrar as próprias
     * heurísticas hardcoded desta change com dado real de produção.
     */
    private AthleteBaselineState persistirBaselineSnapshot(UUID atletaId, UUID tenantId, BaselineResult baseline, ConfidenceScoreResult confidenceScore) {
        Instant calculatedAt = Instant.now();

        AthleteBaselineState estado = athleteBaselineStateRepository
                .findByAtletaIdAndTenantId(atletaId, tenantId)
                .orElseGet(AthleteBaselineState::new);
        // Distingue "nunca existiu linha" (id ainda nulo, atleta genuinamente novo) de "ja existe
        // linha, mas graduou" (calibracaoIniciadaEm foi zerada por avaliarCalibracaoSeAplicavel,
        // id permanece nao-nulo) — sem isso, um atleta que graduou com tier != A reiniciava a
        // calibracao no proximo montarContexto (fix-cold-start-load-model: saida deve ser definitiva).
        boolean atletaNuncaTeveEstado = estado.getId() == null;

        if (estado.getAtleta() == null) {
            Atleta ref = new Atleta();
            ref.setId(atletaId);
            estado.setAtleta(ref);
        }
        estado.setTenantId(tenantId);
        estado.setCtlEstimado(baseline.ctl());
        estado.setAtlEstimado(baseline.atl());
        estado.setTsbEstimado(baseline.tsb());
        estado.setCtlFlag(baseline.ctlOrigem());
        estado.setAtlFlag(baseline.atlOrigem());
        estado.setTsbFlag(baseline.tsbOrigem());
        estado.setConfidenceScore(confidenceScore.scoreBruto());
        estado.setConfidenceTier(confidenceScore.tier().name());
        estado.setCalculatedAt(calculatedAt);

        if (atletaNuncaTeveEstado && confidenceScore.tier() != ConfidenceTier.A) {
            estado.setCalibracaoIniciadaEm(calculatedAt);
        }

        athleteBaselineStateRepository.save(estado);

        AthleteBaselineHistory historico = new AthleteBaselineHistory();
        historico.setAtletaId(atletaId);
        historico.setTenantId(tenantId);
        historico.setEvento(EVENTO_RECALCULO_ONBOARDING_CONTEXT);
        historico.setCtlEstimado(baseline.ctl());
        historico.setAtlEstimado(baseline.atl());
        historico.setTsbEstimado(baseline.tsb());
        historico.setCtlFlag(baseline.ctlOrigem());
        historico.setAtlFlag(baseline.atlOrigem());
        historico.setTsbFlag(baseline.tsbOrigem());
        historico.setConfidenceScore(confidenceScore.scoreBruto());
        historico.setConfidenceTier(confidenceScore.tier().name());
        historico.setCalculatedAt(calculatedAt);

        athleteBaselineHistoryRepository.save(historico);

        return estado;
    }

    /**
     * Resolve o {@link CalibrationStage} para o regime cold-start do modelo de carga (ADR-0012):
     * presente enquanto o atleta está em calibração ({@code calibracaoIniciadaEm != null}), {@code null}
     * quando graduou (a saída zera o campo) ou nunca calibrou (tier A). {@code null} sinaliza ao
     * {@code LoadTargetResolver} o caminho normal (CTL de PMC, sem rampa/cap).
     */
    private CalibrationStage resolverCalibrationStage(AthleteBaselineState estado) {
        Instant iniciada = estado.getCalibracaoIniciadaEm();
        if (iniciada == null) {
            return null;
        }
        int semana = calcularSemanaDesdeInicioCalibracao(iniciada, LocalDate.now());
        return calibrationService.determinarEstagio(semana);
    }
}
