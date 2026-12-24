package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.input.EtapaInputDto;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoAddDto;
import br.com.menthoros.backend.dto.input.TreinoPlanejadoPatchDto;
import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.EtapaMapper;
import br.com.menthoros.backend.mapper.TreinoMapper;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.TreinoPlanejadoService;
import br.com.menthoros.backend.services.helper.TssCalculatorService;
import br.com.menthoros.backend.util.Utils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Slf4j
@RequiredArgsConstructor
@Service
public class TreinoPlanejadoServiceImpl implements TreinoPlanejadoService {

    private static final int LIMITE_TREINOS_POR_SEMANA = 14;
    static final String METRICA_REVISAO_MARCADA = "plano_treino_revisao_marcado_total";
    static final String MENSAGEM_TREINO_DE_PROVA = "O treino da prova é gerado pelo cadastro da prova. "
            + "Para mudar ou remover, edite ou cancele a prova.";
    static final String MENSAGEM_EXCLUSAO_PLANO_REABERTO =
            "Não dá para excluir treinos enquanto o plano está em revisão. Edite o treino (para tirar a carga, "
                    + "troque por descanso); o atleta vê a mudança quando você aprovar.";

    private final PlanoSemanalRepository planoSemanalRepository;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final TssCalculatorService tssCalculatorService;
    private final TreinoMapper treinoMapper;
    private final EtapaMapper etapaMapper;
    private final io.micrometer.core.instrument.MeterRegistry meterRegistry;
    private final PostApprovalEditCoordinator postApprovalEditCoordinator;

    /**
     * Adiciona um treino manualmente ao plano durante a revisão do coach.
     *
     * Idempotent: NO — cria nova entidade a cada chamada.
     * Side Effects: Database insert (TreinoPlanejado + EtapaTreino via cascade)
     * Tenant-aware: YES
     */
    @Override
    @Transactional
    public TreinoPlanejadoOutputDto adicionarTreino(UUID planoId, TreinoPlanejadoAddDto dto) {
        if (planoId == null) {
            throw new IllegalArgumentException("Identificador do plano é obrigatório");
        }
        if (dto == null) {
            throw new IllegalArgumentException("Dados de adição são obrigatórios");
        }

        UUID tenantId = TenantContext.getRequiredTenantId();
        int etapasCount = dto.etapas() != null ? dto.etapas().size() : 0;

        log.info("coach-adicionou-treino: planoId={}, tenantId={}, tipoTreino={}, comEtapas={}",
                planoId, tenantId, dto.tipoTreino(), etapasCount);

        // Lock antes do fetch com dependências (D7): a consulta com joins não aceita FOR UPDATE, e a
        // segunda leitura devolve a mesma instância, já travada.
        travarPlano(planoId, tenantId);
        PlanoSemanal plano = planoSemanalRepository.findByIdWithDependenciesAndTenant(planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Plano não encontrado: " + planoId));

        validarEstadoDoPlanoParaAdicao(plano, dto, tenantId);

        TipoTreino tipoTreino = converterTipoTreino(dto.tipoTreino());
        DiaSemana diaSemana = Utils.converterDayOfWeekParaDiaSemana(dto.dataTreino().getDayOfWeek());
        Duration duracaoMin = dto.duracaoMin() != null ? Duration.ofMinutes(dto.duracaoMin()) : Duration.ZERO;
        Integer tssPlanejado = calcularTss(dto, duracaoMin);

        TreinoPlanejado treino = construirTreinoParaAdicao(dto, plano, tipoTreino, diaSemana, duracaoMin, tssPlanejado);
        marcarRevisaoSePlanoReaberto(plano, treino);

        TreinoPlanejado salvo = treinoPlanejadoRepository.save(treino);
        ajustarVolumePlano(plano, salvo.distanciaEfetivaKm());
        removerDescansoDoDia(plano, diaSemana);
        planoSemanalRepository.save(plano);
        TreinoPlanejadoOutputDto output = treinoMapper.toOutputDto(salvo);
        log.info("Treino adicionado: treinoId={}, planoId={}, tenantId={}", salvo.getId(), planoId, tenantId);
        return output;
    }

    // O treino da prova é espelho do registro da Prova: só muda por ela.
    private void recusarTreinoDeProva(TreinoPlanejado treino) {
        if (treino.isVinculadoAProva()) {
            throw new DomainRuleViolationException(MENSAGEM_TREINO_DE_PROVA);
        }
    }

    /**
     * Edita campos prescritos de um TreinoPlanejado de um plano AGUARDANDO_REVISAO ou APROVADO.
     * Aplica patch semântico: apenas os campos não-nulos do DTO são alterados. Em plano APROVADO
     * (coach-editar-treino-aprovado) a edição passa pela regra de editabilidade e, com canal
     * conectado, reenvia só este treino ao relógio depois do commit.
     *
     * Idempotent: NO — altera o estado do treino a cada chamada.
     * Side Effects: Database update (TreinoPlanejado); quando a distância muda, também ajusta e
     * persiste volumePlanejadoKm/volumeAlvoKm do PlanoSemanal (mesmo agregado que
     * adicionarTreino/excluirTreino mantêm). Em plano APROVADO, marca editedAfterApprovalAt e, com
     * canal, volta a sincronização a AGUARDANDO_RETRY e publica WorkoutEditedAfterApprovalEvent.
     * Tenant-aware: YES
     *
     * @throws DomainRuleViolationException plano em outro status, treino não editável ou resultado
     *                                      não exportável ao relógio (422)
     * @throws DomainConflictException      envio ao relógio em andamento (409)
     */
    @Override
    @Transactional
    public TreinoPlanejadoOutputDto editarTreino(UUID planoId, UUID treinoId, TreinoPlanejadoPatchDto patch) {
        if (planoId == null) {
            throw new IllegalArgumentException("Identificador do plano é obrigatório");
        }
        if (treinoId == null) {
            throw new IllegalArgumentException("Identificador do treino é obrigatório");
        }
        if (patch == null) {
            throw new IllegalArgumentException("Dados de edição são obrigatórios");
        }

        UUID tenantId = TenantContext.getRequiredTenantId();

        log.info("Editando treino: treinoId={}, planoId={}, tenantId={}", treinoId, planoId, tenantId);

        PlanoSemanal plano = travarPlano(planoId, tenantId);

        validarEstadoDoPlanoParaEdicao(plano);
        boolean planoAprovado = plano.getReviewStatus() == PlanoReviewStatus.APROVADO;

        TreinoPlanejado treino = treinoPlanejadoRepository
                .findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Treino não encontrado: " + treinoId));

        recusarTreinoDeProva(treino);

        LocalDate novaData = patch.dataTreino() != null && !patch.dataTreino().equals(treino.getDataTreino())
                ? patch.dataTreino() : null;
        if (novaData != null) {
            validarDataDentroDoPlano(plano, novaData);
        }
        // Antes de qualquer mutação (D1): o aprovado é o que o atleta vê até a aprovação.
        if (plano.isReaberto() && !treino.isRevisaoPendente()) {
            treino.capturarAprovado();
        }
        String snapshotAntes = planoAprovado
                ? postApprovalEditCoordinator.checkBeforePatch(plano, treino, novaData) : null;

        BigDecimal distanciaAnterior = treino.getDistanciaKm();
        BigDecimal distanciaEfetivaAnterior = treino.distanciaEfetivaKm();
        Duration duracaoAnterior = treino.getDuracaoMin();

        if (novaData != null) {
            moverTreinoParaData(plano, treino, novaData, tenantId);
        }
        aplicarPatch(treino, patch);
        recalcularTssSeNecessario(treino, patch, distanciaAnterior, duracaoAnterior);

        if (planoAprovado && postApprovalEditCoordinator.inalterado(treino, snapshotAntes)) {
            log.info("Patch sem mudança em plano aprovado, sem reenvio: treinoId={}, tenantId={}", treinoId, tenantId);
        } else if (planoAprovado) {
            // editadoPeloCoach mede a revisão da proposta da IA; ajuste da semana real fica fora dela.
            postApprovalEditCoordinator.applyAfterPatch(plano, treino, snapshotAntes, patch.editReason());
        } else {
            treino.setEditadoPeloCoach(true);
            marcarRevisaoSePlanoReaberto(plano, treino);
        }

        TreinoPlanejado salvo = treinoPlanejadoRepository.save(treino);

        BigDecimal distanciaEfetivaNova = treino.distanciaEfetivaKm();
        if (distanciaEfetivaAnterior.compareTo(distanciaEfetivaNova) != 0) {
            ajustarVolumePlano(plano, distanciaEfetivaNova.subtract(distanciaEfetivaAnterior));
            planoSemanalRepository.save(plano);
        }

        log.info("Treino editado com sucesso: treinoId={}, tenantId={}", treinoId, tenantId);

        return treinoMapper.toOutputDto(salvo);
    }

    @Override
    @Transactional
    public void excluirTreino(UUID planoId, UUID treinoId) {
        if (planoId == null) {
            throw new IllegalArgumentException("Identificador do plano é obrigatório");
        }
        if (treinoId == null) {
            throw new IllegalArgumentException("Identificador do treino é obrigatório");
        }

        UUID tenantId = TenantContext.getRequiredTenantId();

        PlanoSemanal plano = travarPlano(planoId, tenantId);
        // Em plano aprovado o treino já foi ao relógio, e a exclusão apagaria em cascata o registro da
        // edição pós-aprovação (coach-editar-treino-aprovado: excluir em plano aprovado é non-goal).
        if (plano.getReviewStatus() == PlanoReviewStatus.APROVADO) {
            throw new DomainRuleViolationException("Treino de plano aprovado não pode ser excluído.");
        }
        TreinoPlanejado treinoPlanejado = treinoPlanejadoRepository
                .findByIdAndPlanoSemanalIdAndTenantId(treinoId, planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Treino não encontrado: " + treinoId));
        recusarTreinoDeProva(treinoPlanejado);
        // Sem marcador para esconder uma ausência: o treino sumiria do atleta na hora (D9).
        if (plano.isReaberto()) {
            throw new DomainRuleViolationException(MENSAGEM_EXCLUSAO_PLANO_REABERTO);
        }

        log.info("Excluindo treino: planoId={}, treinoId={}", planoId, treinoId);

        treinoPlanejadoRepository.delete(treinoPlanejado);
        // Sem isto, save(plano) faz merge em cascata do filho removido ainda presente na coleção
        // (ObjectDeletedException: deleted instance passed to merge).
        if (plano.getTreinosPlanejados() != null) {
            plano.getTreinosPlanejados().removeIf(t -> treinoId.equals(t.getId()));
        }
        ajustarVolumePlano(plano, treinoPlanejado.distanciaEfetivaKm().negate());
        avisarSeDiaFicouSemPrescricao(plano, treinoPlanejado.getDiaSemana(), treinoPlanejado.getId(), tenantId);
        planoSemanalRepository.save(plano);

        log.info("Treino excluido com sucesso: planoId={}, treinoId={}", planoId, treinoId);
    }

    private PlanoSemanal travarPlano(UUID planoId, UUID tenantId) {
        return planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId)
                .orElseThrow(() -> new DomainNotFoundException("Plano não encontrado: " + planoId));
    }

    /**
     * Escrita do treinador em plano reaberto deixa o treino em revisão até a aprovação (D2). O treino
     * vinculado à prova fica de fora: o conteúdo vem da prova, que o atleta já vê (D8). Só a aprovação
     * desliga — por isso nenhuma edição limpa o marcador.
     */
    private void marcarRevisaoSePlanoReaberto(PlanoSemanal plano, TreinoPlanejado treino) {
        if (!plano.isReaberto() || treino.isVinculadoAProva() || treino.isRevisaoPendente()) {
            return;
        }
        treino.setRevisaoPendente(true);
        if (treino.getDataOrigemRevisao() != null) {
            plano.registrarDiaOrigemRevisao(treino.getDataOrigemRevisao());
        }
        meterRegistry.counter(METRICA_REVISAO_MARCADA).increment();
    }

    /** Variação líquida em uma chamada só: o clamp em zero vale uma vez sobre o resultado (D2). */
    private void ajustarVolumePlano(PlanoSemanal plano, BigDecimal variacaoKm) {
        if (variacaoKm.signum() == 0) {
            return;
        }
        BigDecimal volumeAtual = plano.getVolumePlanejadoKm() != null
                ? plano.getVolumePlanejadoKm() : BigDecimal.ZERO;
        BigDecimal novoVolume = volumeAtual.add(variacaoKm).max(BigDecimal.ZERO);
        plano.setVolumePlanejadoKm(novoVolume);
        plano.setVolumeAlvoKm(novoVolume);
    }

    /**
     * Excluir o último treino de um dia deixa o dia sem treino <b>e</b> sem descanso — o mesmo
     * "dia em branco" que a regra de cobertura existe para evitar (add-descanso-explicito-por-fadiga,
     * achado do /qa). Aqui é decisão explícita do treinador, não omissão da IA, então o plano não é
     * rejeitado: fica registrado no log e no contador, para a frequência real não cair sem ninguém ver.
     */
    private void avisarSeDiaFicouSemPrescricao(PlanoSemanal plano, DiaSemana dia, UUID treinoIgnorado, UUID tenantId) {
        if (dia == null) return;

        boolean sobrouTreinoNoDia = plano.getTreinosPlanejados() != null && plano.getTreinosPlanejados().stream()
                .anyMatch(t -> !t.getId().equals(treinoIgnorado) && dia.equals(t.getDiaSemana()));
        boolean temDescansoNoDia = plano.getRestDaysOuVazio().stream()
                .anyMatch(d -> dia.name().equalsIgnoreCase(d.dayOfWeek()));

        if (!sobrouTreinoNoDia && !temDescansoNoDia) {
            log.warn("coach-deixou-dia-sem-prescricao: planoId={}, dia={}, tenantId={}",
                    plano.getId(), dia.name(), tenantId);
            meterRegistry.counter("plano_dia_sem_prescricao", "origem", "coach").increment();
        }
    }

    /**
     * O treinador prescreveu treino num dia que a IA marcou como descanso — é ele discordando, e o
     * descanso sai (add-descanso-explicito-por-fadiga, CA14). O sinal da discordância já existe no
     * treino: {@code adicionadoPeloCoach}.
     */
    private void removerDescansoDoDia(PlanoSemanal plano, DiaSemana diaSemana) {
        var descansos = plano.getRestDaysOuVazio();
        if (descansos.isEmpty() || diaSemana == null) return;

        // ArrayList por causa do merge do Hibernate — ver PlanGenerationPersister.removerDescansosDeDiasComTreino
        var mantidos = new java.util.ArrayList<>(descansos.stream()
                .filter(d -> d.dayOfWeek() == null || !diaSemana.name().equalsIgnoreCase(d.dayOfWeek().trim()))
                .toList());
        if (mantidos.size() != descansos.size()) {
            log.info("coach-substituiu-descanso-por-treino: planoId={}, dia={}", plano.getId(), diaSemana.name());
            plano.setRestDays(mantidos);
        }
    }

    private void validarEstadoDoPlanoParaAdicao(PlanoSemanal plano, TreinoPlanejadoAddDto dto, UUID tenantId) {
        if (plano.getReviewStatus() != PlanoReviewStatus.AGUARDANDO_REVISAO) {
            throw new DomainRuleViolationException(
                    "Plano não está em revisão. Status atual: " + plano.getReviewStatus());
        }
        validarDataDentroDoPlano(plano, dto.dataTreino());
        long totalTreinos = treinoPlanejadoRepository.countByPlanoSemanalIdAndTenantId(plano.getId(), tenantId);
        if (totalTreinos >= LIMITE_TREINOS_POR_SEMANA) {
            throw new DomainRuleViolationException("Limite de " + LIMITE_TREINOS_POR_SEMANA
                    + " treinos por semana atingido");
        }
    }

    /** Regra única de semana fechada, para a adição e para a mudança de data na edição. */
    private void validarDataDentroDoPlano(PlanoSemanal plano, LocalDate data) {
        if (data.isBefore(plano.getSemanaInicio()) || data.isAfter(plano.getSemanaFim())) {
            throw new DomainRuleViolationException(
                    "Data do treino fora do intervalo do plano: " + data
                    + " não está entre " + plano.getSemanaInicio() + " e " + plano.getSemanaFim());
        }
    }

    /**
     * Mover de dia tem os mesmos efeitos de adicionar no destino e excluir na origem: o descanso do
     * destino sai (discordância explícita do treinador) e a origem sem prescrição fica registrada.
     * O volume do plano não muda. A data já foi validada contra a semana do plano.
     */
    private void moverTreinoParaData(PlanoSemanal plano, TreinoPlanejado treino, LocalDate novaData, UUID tenantId) {
        DiaSemana diaOrigem = treino.getDiaSemana();
        DiaSemana diaDestino = Utils.converterDayOfWeekParaDiaSemana(novaData.getDayOfWeek());
        log.info("Movendo treino de dia: treinoId={}, de={}, para={}, tenantId={}",
                treino.getId(), treino.getDataTreino(), novaData, tenantId);
        treino.setDataTreino(novaData);
        treino.setDiaSemana(diaDestino);
        removerDescansoDoDia(plano, diaDestino);
        planoSemanalRepository.save(plano);
        avisarSeDiaFicouSemPrescricao(plano, diaOrigem, treino.getId(), tenantId);
    }

    private void validarEstadoDoPlanoParaEdicao(PlanoSemanal plano) {
        if (plano.getReviewStatus() != PlanoReviewStatus.AGUARDANDO_REVISAO
                && plano.getReviewStatus() != PlanoReviewStatus.APROVADO) {
            throw new DomainRuleViolationException(
                    "Treino só pode ser editado quando o plano está aguardando revisão ou aprovado.");
        }
    }

    private TipoTreino converterTipoTreino(String tipoTreinoStr) {
        try {
            return TipoTreino.fromValue(tipoTreinoStr);
        } catch (IllegalArgumentException e) {
            throw new DomainRuleViolationException("Tipo de treino inválido: " + tipoTreinoStr);
        }
    }

    private Integer calcularTss(TreinoPlanejadoAddDto dto, Duration duracaoMin) {
        if (dto.tssPlanejado() != null) {
            return dto.tssPlanejado();
        }
        if (dto.duracaoMin() != null) {
            return tssCalculatorService.calcularTssEstimado(duracaoMin, dto.percepcaoEsforcoEsperada());
        }
        return null;
    }

    private TreinoPlanejado construirTreinoParaAdicao(TreinoPlanejadoAddDto dto, PlanoSemanal plano,
                                                      TipoTreino tipoTreino, DiaSemana diaSemana,
                                                      Duration duracaoMin, Integer tssPlanejado) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setPlanoSemanal(plano);
        treino.setDataTreino(dto.dataTreino());
        treino.setDiaSemana(diaSemana);
        treino.setTipoTreino(tipoTreino);
        treino.setDescricao(dto.descricao());
        treino.setDistanciaKm(dto.distanciaKm() != null ? BigDecimal.valueOf(dto.distanciaKm()) : null);
        treino.setDuracaoMin(duracaoMin);
        treino.setZonaAlvo(dto.zonaAlvo() != null && dto.zonaAlvo().isBlank() ? null : dto.zonaAlvo());
        treino.setPercepcaoEsforcoEsperada(dto.percepcaoEsforcoEsperada());
        treino.setTssPlanejado(tssPlanejado);
        treino.setObservacao(dto.observacoes());
        treino.setAdicionadoPeloCoach(true);
        treino.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
        treino.setFonteDados(FonteDados.MANUAL);

        if (dto.etapas() != null && !dto.etapas().isEmpty()) {
            treino.setEtapas(construirEtapasParaAdicao(dto.etapas(), treino));
        }

        return treino;
    }

    private List<EtapaTreino> construirEtapasParaAdicao(List<EtapaInputDto> etapasDto, TreinoPlanejado treino) {
        List<EtapaTreino> etapas = new ArrayList<>();
        int ordem = 1;
        for (EtapaInputDto dto : etapasDto) {
            if ("BLOCO".equalsIgnoreCase(dto.tipoEtapa())) {
                ordem = expandirBloco(dto, treino, etapas, ordem);
            } else {
                etapas.add(buildEtapaSimples(dto, treino, ordem++, null, null));
            }
        }
        return etapas;
    }

    /**
     * Expande um {@code BLOCO} em N cópias das sub-etapas, todas com o mesmo {@code blocoId}.
     * Usado pela adição <b>e</b> pelo patch — eram dois caminhos, e só o da adição gravava o
     * agrupamento, então editar um treino desfazia a série.
     */
    private int expandirBloco(EtapaInputDto blocoDto, TreinoPlanejado treino,
                              List<EtapaTreino> etapas, int ordemInicial) {
        List<EtapaInputDto> subEtapas = blocoDto.subEtapas() != null ? blocoDto.subEtapas() : List.of();
        if (subEtapas.isEmpty()) {
            throw new DomainRuleViolationException("Bloco repetido deve conter ao menos uma sub-etapa");
        }
        for (EtapaInputDto sub : subEtapas) {
            if (sub.subEtapas() != null && !sub.subEtapas().isEmpty()) {
                throw new DomainRuleViolationException("Sub-etapas não podem conter sub-etapas aninhadas");
            }
        }
        int reps = blocoDto.blocoRepeticoes() != null && blocoDto.blocoRepeticoes() > 0
                ? blocoDto.blocoRepeticoes() : 1;
        if (reps > 20) {
            throw new DomainRuleViolationException("blocoRepeticoes não pode exceder 20");
        }
        UUID blocoId = UUID.randomUUID();
        int ordem = ordemInicial;
        for (int r = 0; r < reps; r++) {
            for (EtapaInputDto sub : subEtapas) {
                etapas.add(buildEtapaSimples(sub, treino, ordem++, blocoId, reps));
            }
        }
        return ordem;
    }

    private void aplicarPatch(TreinoPlanejado treino, TreinoPlanejadoPatchDto patch) {
        if (patch.tipoTreino() != null) {
            treino.setTipoTreino(patch.tipoTreino());
        }
        if (patch.descricao() != null) {
            treino.setDescricao(patch.descricao());
        }
        if (patch.distanciaKm() != null) {
            treino.setDistanciaKm(patch.distanciaKm());
        }
        if (patch.duracaoMin() != null) {
            treino.setDuracaoMin(patch.duracaoMin());
        }
        if (patch.zonaAlvo() != null) {
            // String vazia é a limpeza explícita: ausente/nulo preserva, e o treino que perdeu a zona
            // derivável não pode seguir com a anterior.
            treino.setZonaAlvo(patch.zonaAlvo().isBlank() ? null : patch.zonaAlvo());
        }
        if (patch.percepcaoEsforcoEsperada() != null) {
            treino.setPercepcaoEsforcoEsperada(patch.percepcaoEsforcoEsperada());
        }
        if (patch.observacao() != null) {
            treino.setObservacao(patch.observacao());
        }
        if (patch.etapas() != null) {
            aplicarEtapasPatch(treino, expandirRepeticoes(patch.etapas()));
        }
    }

    /**
     * Expande blocos INTERVALADO com repeticoes > 1 em N pares [INTERVALADO(rep=1), RECUPERACAO(rep=1)].
     * Normaliza tipoEtapa para uppercase. O RECUPERACAO imediatamente seguinte é consumido como template.
     *
     * Exemplo: [AQUECIMENTO, INTERVALADO(rep=4), RECUPERACAO, DESAQUECIMENTO]
     *       → [AQUECIMENTO, INT, REC, INT, REC, INT, REC, INT, REC, DESAQUECIMENTO]
     */
    private List<EtapaInputDto> expandirRepeticoes(List<EtapaInputDto> etapas) {
        List<EtapaInputDto> expandido = new ArrayList<>();
        int i = 0;
        while (i < etapas.size()) {
            EtapaInputDto atual = etapas.get(i);
            String tipo = atual.tipoEtapa() != null ? atual.tipoEtapa().toUpperCase() : "";
            int reps = atual.repeticoes() != null ? atual.repeticoes() : 1;

            if ("INTERVALADO".equals(tipo) && reps > 1) {
                EtapaInputDto recuperacao = null;
                if (i + 1 < etapas.size()) {
                    String tipoProximo = etapas.get(i + 1).tipoEtapa() != null
                            ? etapas.get(i + 1).tipoEtapa().toUpperCase() : "";
                    if ("RECUPERACAO".equals(tipoProximo)) {
                        recuperacao = etapas.get(i + 1);
                        i++;
                    }
                }
                for (int r = 0; r < reps; r++) {
                    expandido.add(comRepeticoes(atual, 1));
                    if (recuperacao != null) {
                        expandido.add(comRepeticoes(recuperacao, 1));
                    }
                }
            } else {
                expandido.add(atual);
            }
            i++;
        }
        return expandido;
    }

    private static EtapaInputDto comRepeticoes(EtapaInputDto dto, int repeticoes) {
        return new EtapaInputDto(
                dto.tipoEtapa() != null ? dto.tipoEtapa().toUpperCase() : null,
                dto.descricaoEtapa(),
                dto.duracaoMin(),
                dto.distanciaKm(),
                dto.fcAlvoEtapa(),
                dto.ritmoAlvo(),
                repeticoes,
                dto.blocoRepeticoes(),
                null,
                dto.alvoPrimario(),
                dto.duracaoSeg()
        );
    }

    /**
     * Substitui as etapas do treino pelas do patch, expandindo os {@code BLOCO} pelo mesmo caminho
     * da adição ({@link #expandirBloco}) — e portanto gravando {@code blocoId}.
     *
     * <p>Antes, o patch mapeava cada DTO direto com {@code etapaMapper.toEntity} e o
     * {@code blocoId} ficava nulo ({@code EtapaMapper} o ignora de propósito, já que ele nunca vem
     * do cliente). Resultado: editar um treino desfazia o agrupamento da série. A expansão em DTO
     * que existia aqui não tinha como carregar o agrupamento — {@code EtapaInputDto} não tem esse
     * campo —, por isso a expansão passou a construir entidades diretamente.</p>
     */
    private void aplicarEtapasPatch(TreinoPlanejado treino, List<EtapaInputDto> etapasDto) {
        Hibernate.initialize(treino.getEtapas());
        if (treino.getEtapas() == null) {
            treino.setEtapas(new ArrayList<>());
        }
        treino.getEtapas().clear();

        int ordem = 1;
        for (EtapaInputDto dto : etapasDto) {
            if ("BLOCO".equalsIgnoreCase(dto.tipoEtapa())) {
                ordem = expandirBloco(dto, treino, treino.getEtapas(), ordem);
            } else {
                treino.getEtapas().add(buildEtapaSimples(dto, treino, ordem++, null, null));
            }
        }
    }

    private void recalcularTssSeNecessario(TreinoPlanejado treino, TreinoPlanejadoPatchDto patch,
                                           BigDecimal distanciaAnterior, Duration duracaoAnterior) {
        if (patch.tssPlanejado() != null) {
            treino.setTssPlanejado(patch.tssPlanejado());
            return;
        }
        boolean mudouDistancia = patch.distanciaKm() != null
                && !patch.distanciaKm().equals(distanciaAnterior);
        boolean mudouDuracao = patch.duracaoMin() != null
                && !patch.duracaoMin().equals(duracaoAnterior);

        if (mudouDistancia || mudouDuracao) {
            int tssRecalculado = tssCalculatorService.calcularTssEstimado(
                    treino.getDuracaoMin(), treino.getPercepcaoEsforcoEsperada()
            );
            treino.setTssPlanejado(tssRecalculado);
        }
    }

    private EtapaTreino buildEtapaSimples(EtapaInputDto dto, TreinoPlanejado treino,
                                          int ordem, UUID blocoId, Integer blocoRepeticoes) {
        EtapaTreino etapa = etapaMapper.toEntity(dto);
        etapa.setBlocoId(blocoId);
        etapa.setBlocoRepeticoes(blocoRepeticoes);
        etapa.setOrdem(ordem);
        etapa.setTreinoPlanejado(treino);
        return etapa;
    }
}
