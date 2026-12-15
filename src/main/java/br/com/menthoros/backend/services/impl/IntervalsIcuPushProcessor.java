package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.domain.workout.StructuredWorkout;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.PushResult;
import br.com.menthoros.backend.services.WorkoutChannel;
import br.com.menthoros.backend.services.helper.IntervalsIcuWorkoutConverter;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Processa o push de um único {@link TreinoPlanejado} para o intervals.icu: conversão para
 * {@link StructuredWorkout}, claim atômico (transição condicional + {@code @Version}), chamada ao
 * {@link WorkoutChannel} e marcação do resultado.
 *
 * <p><b>Fronteira transacional (hardening):</b> cada treino é processado em transações PRÓPRIAS e
 * curtas — TX-A (reload fresco + claim) e TX-B (marcação do resultado) via
 * {@link TransactionTemplate} com {@code REQUIRES_NEW}; a chamada HTTP acontece FORA de qualquer
 * transação (nenhuma conexão de banco fica presa durante a rede). Um claim perdido
 * ({@link OptimisticLockingFailureException}) descarta apenas a TX-A daquele treino — as marcações
 * dos demais treinos do lote nunca são arrastadas por rollback alheio (CA1 da change
 * intervals-icu-push-hardening; achado convergente Claude+Codex na change-mãe).
 *
 * <p>Colaborador compartilhado entre {@link IntervalsIcuPushListener} (gatilho na aprovação do
 * plano) e {@link IntervalsIcuRetrySchedulerImpl} (retry periódico). Um throw inesperado do channel
 * após o claim nunca pode deixar o treino preso em {@code SINCRONIZANDO} — degrada para
 * {@code ERRO_TEMPORARIO} na TX-B.
 */
@Slf4j
@Component
public class IntervalsIcuPushProcessor {


    static final String MOTIVO_FC_SEM_META =
            "Meta de FC não enviada: o atleta não tem FC de limiar medida. "
                    + "A etapa foi enviada sem meta. Cadastre a FC de limiar e reenvie o treino.";

    static final String MOTIVO_FC_COM_RITMO =
            "Meta de FC não enviada: o atleta não tem FC de limiar medida. "
                    + "A etapa foi enviada com o ritmo prescrito. Cadastre a FC de limiar e reenvie "
                    + "o treino para prescrever por FC.";

    static final String MOTIVO_FC_MISTO =
            "Meta de FC não enviada: o atleta não tem FC de limiar medida. "
                    + "Parte das etapas foi enviada com o ritmo prescrito e parte foi sem meta. "
                    + "Cadastre a FC de limiar e reenvie o treino.";

    private final IntervalsIcuWorkoutConverter converter;
    private final WorkoutChannel workoutChannel;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final TransactionTemplate txPropria;
    private final Clock clock;

    public IntervalsIcuPushProcessor(IntervalsIcuWorkoutConverter converter,
                                     WorkoutChannel workoutChannel,
                                     TreinoPlanejadoRepository treinoPlanejadoRepository,
                                     PlatformTransactionManager transactionManager,
                                     Clock clock) {
        this.clock = clock;
        this.converter = converter;
        this.workoutChannel = workoutChannel;
        this.treinoPlanejadoRepository = treinoPlanejadoRepository;
        this.txPropria = new TransactionTemplate(transactionManager);
        this.txPropria.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Valida que o tenant encontrado para o treino bate com o esperado — ponto único da validação
     * compartilhada entre {@link IntervalsIcuPushListener} (tenant do evento × tenant do treino) e
     * {@link IntervalsIcuRetrySchedulerImpl} (tenant do treino × assessoria do atleta).
     *
     * <p><b>Idempotente:</b> YES — leitura pura.
     * <p><b>Side Effects:</b> log de segurança (padrão SECURITY) quando há mismatch.
     * <p><b>Tenant-aware:</b> YES — é a própria defesa de isolamento multi-tenant.
     *
     * @return {@code true} se os tenants batem; {@code false} quando o chamador deve pular o
     *         treino sem qualquer mutação de estado
     */
    public static boolean tenantValido(UUID treinoId, UUID tenantEsperado, UUID tenantEncontrado) {
        if (Objects.equals(tenantEsperado, tenantEncontrado)) {
            return true;
        }
        log.error("SECURITY: treino {} associado a tenant divergente. esperado={}, encontrado={}",
                treinoId, tenantEsperado, tenantEncontrado);
        return false;
    }

    /**
     * Processa o push de um treino, recarregando-o fresco DENTRO da própria fronteira
     * transacional (o chamador nunca passa a entidade — só o id, já validado no tenant).
     *
     * <p><b>Idempotente:</b> YES — reclama (claim) o treino apenas se ainda não foi assumido por
     * outro worker e reenvia o mesmo {@code externalId} determinístico; reexecutar após falha
     * parcial converge para o mesmo estado final (upsert no canal externo).
     * <p><b>Side Effects:</b> chamada HTTP externa (push, fora de TX) + atualização do treino em
     * duas TXs próprias e curtas (claim; marcação de resultado). Treino sincronizado que virou
     * não exportável tem o vínculo resetado na TX-A (o evento externo vira órfão e é reconciliado
     * pelo chamador).
     * <p><b>Tenant-aware:</b> YES — reload por {@code findByIdAndTenantId} com o tenant informado.
     *
     * @param treinoId id do treino a processar
     * @param tenantId tenant dono do treino (do evento, no listener; do próprio registro, no retry)
     * @param conexao  conexão ativa do atleta com o intervals.icu
     * @return desfecho + metadados do push (evento criado × atualizado, id do evento)
     */
    public ResultadoPush processar(UUID treinoId, UUID tenantId, IntegracaoExterna conexao) {
        ClaimResultado claim = claimComReleitura(treinoId, tenantId);
        if (claim == null) {
            return ResultadoPush.simples(ProcessamentoResultado.CLAIM_PERDIDO);
        }
        if (claim.tipo != null) {
            return new ResultadoPush(claim.tipo, false, null, claim.externalIdRelido(), claim.vinculoRemovido());
        }

        // Rede FORA de transação — nenhuma conexão de banco presa durante o HTTP. O channel
        // promete nunca lançar; violação de contrato degrada para ERRO_TEMPORARIO na TX-B.
        PushResult resultado;
        try {
            resultado = workoutChannel.push(conexao, claim.workout, claim.eventIdArmazenado);
        } catch (Exception e) {
            log.error("Erro inesperado no push do treino {} (violação de contrato do channel): {}",
                    treinoId, e.getMessage(), e);
            resultado = PushResult.erro(StatusSincronizacao.ERRO_TEMPORARIO,
                    "Erro inesperado no push " + conexao.getPlataforma().getLabel() + ": " + e.getMessage());
        }

        final PushResult resultadoFinal = resultado;
        boolean autenticacaoFalhou = marcarComReleitura(treinoId, tenantId, conexao.getPlataforma().name(),
                resultadoFinal, claim);

        ProcessamentoResultado tipo;
        if (autenticacaoFalhou) {
            tipo = ProcessamentoResultado.PROCESSADO_ERRO_AUTENTICACAO;
        } else {
            tipo = resultadoFinal.sucesso()
                    ? ProcessamentoResultado.PROCESSADO_SUCESSO
                    : ProcessamentoResultado.PROCESSADO_ERRO;
        }
        return new ResultadoPush(tipo, resultadoFinal.sucesso() && resultadoFinal.criadoNovo(),
                resultadoFinal.eventId(), claim.externalIdRelido(), false);
    }

    /**
     * TX-A com uma releitura em conflito otimista (D6c): o conflito pode vir de outra escrita que
     * não é push (status de execução), e então ninguém mais enviaria. Na releitura, outro worker de
     * fato no ar cai em {@code envioEmAndamento} e sai {@code CLAIM_PERDIDO} pelo caminho normal.
     *
     * @return {@code null} quando os dois claims seguidos conflitaram
     */
    private @Nullable ClaimResultado claimComReleitura(UUID treinoId, UUID tenantId) {
        try {
            return txPropria.execute(status -> claimNaTx(treinoId, tenantId));
        } catch (OptimisticLockingFailureException primeiro) {
            log.info("Conflito no claim do treino {}: relendo uma vez", treinoId);
        }
        try {
            return txPropria.execute(status -> claimNaTx(treinoId, tenantId));
        } catch (OptimisticLockingFailureException segundo) {
            // Limite aceito (N7o): o treino fica no estado gravado pela escrita concorrente.
            log.warn("Dois conflitos seguidos no claim do treino {}: desistindo deste envio", treinoId);
            return null;
        }
    }

    /**
     * TX-B com uma releitura em conflito otimista (D6c). A releitura vê a versão nova e cai no ramo
     * de divergência de {@link #marcarNaTx}, que deixa o treino em {@code AGUARDANDO_RETRY}.
     *
     * @return true quando o erro marcado foi especificamente de autenticação
     */
    private boolean marcarComReleitura(UUID treinoId, UUID tenantId, String plataforma, PushResult resultado,
                                       ClaimResultado claim) {
        try {
            return Boolean.TRUE.equals(txPropria.execute(
                    status -> marcarNaTx(treinoId, tenantId, plataforma, resultado, claim)));
        } catch (OptimisticLockingFailureException primeiro) {
            log.info("Conflito na marcação do treino {}: relendo uma vez", treinoId);
        }
        try {
            return Boolean.TRUE.equals(txPropria.execute(
                    status -> marcarNaTx(treinoId, tenantId, plataforma, resultado, claim)));
        } catch (OptimisticLockingFailureException segundo) {
            // Limite aceito (N7o): o treino fica em SINCRONIZANDO até o próximo evento depois da janela.
            log.warn("Dois conflitos seguidos na marcação do treino {}: resultado do envio não gravado", treinoId);
            return falhaDeAutenticacao(resultado);
        }
    }

    /**
     * TX-A: reload fresco, exportabilidade (com reset de vínculo stale) e claim atômico.
     * Lança {@link OptimisticLockingFailureException} para fora do template em claim perdido.
     */
    private ClaimResultado claimNaTx(UUID treinoId, UUID tenantId) {
        TreinoPlanejado treino = treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId).orElse(null);
        if (treino == null) {
            log.warn("Push intervals.icu pulado: treino {} não encontrado no tenant {}", treinoId, tenantId);
            return ClaimResultado.encerrado(ProcessamentoResultado.NAO_ENCONTRADO);
        }

        // Claim condicional (coach-editar-treino-aprovado, D2): outro push deste treino está no ar.
        // Reclamar de novo enviaria duas vezes ao mesmo tempo — no Garmin, sem externalId, um
        // workout duplicado. Fora da janela é claim preso e é retomado.
        if (treino.getStatusSincronizacao() == StatusSincronizacao.SINCRONIZANDO
                && treino.envioEmAndamento(LocalDateTime.now(clock))) {
            log.info("Push do treino {} já em andamento por outro worker; claim não reclamado", treinoId);
            return ClaimResultado.encerrado(ProcessamentoResultado.CLAIM_PERDIDO, treino.getExternalId(), false);
        }

        // Depois da checagem de envio no ar (esse sai CLAIM_PERDIDO e suspende a reconciliação do
        // lote) e antes da conversão (um DESCANSO em revisão não pode resetar o vínculo aprovado).
        if (treino.isRevisaoPendente()) {
            log.info("Push do treino {} adiado: em revisão pelo treinador até a re-aprovação", treinoId);
            return ClaimResultado.encerrado(ProcessamentoResultado.EM_REVISAO, treino.getExternalId(), false);
        }

        Optional<IntervalsIcuWorkoutConverter.ResultadoConversao> conversaoOpt = converter.converter(treino);
        if (conversaoOpt.isEmpty()) {
            // Treino que já esteve sincronizado e virou não exportável (ex.: coach o transformou
            // em DESCANSO): o evento externo vira órfão (o chamador o reconcilia) e o estado
            // local acompanha — reset completo. Treino nunca sincronizado sai sem mutação.
            boolean vinculoRemovido = treino.getExternalId() != null
                    || (treino.getStatusSincronizacao() != null
                            && treino.getStatusSincronizacao().estaSincronizado());
            if (vinculoRemovido) {
                treino.resetarSincronizacao();
                treinoPlanejadoRepository.save(treino);
            }
            return ClaimResultado.encerrado(ProcessamentoResultado.NAO_EXPORTAVEL, null, vinculoRemovido);
        }

        String externalIdRelido = treino.getExternalId();
        Long eventIdArmazenado = parseEventId(externalIdRelido);
        treino.registrarTentativaSincronizacao();
        treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZANDO);
        treinoPlanejadoRepository.saveAndFlush(treino);
        IntervalsIcuWorkoutConverter.ResultadoConversao conversao = conversaoOpt.get();
        String motivoParcial = motivoParcial(conversao);
        if (motivoParcial != null) {
            log.warn("Treino {}: meta de FC descartada (atleta sem FC de limiar medida) — {}",
                    treinoId, motivoParcial);
        }
        // Lida depois do flush, já incrementada: a TX-B compara com ela (D6b).
        return ClaimResultado.reclamado(conversao.workout(), eventIdArmazenado, motivoParcial, treino.getVersao(),
                externalIdRelido);
    }

    /**
     * TX-B: reload pós-claim e marcação do resultado. Ninguém mais toca treino em
     * {@code SINCRONIZANDO} (scheduler não varre; novo claim perderia no {@code @Version}).
     *
     * @return true quando o erro marcado foi especificamente de autenticação
     */
    private boolean marcarNaTx(UUID treinoId, UUID tenantId, String plataforma, PushResult resultado,
                               ClaimResultado claim) {
        TreinoPlanejado treino = treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId).orElse(null);
        if (treino == null) {
            log.warn("Treino {} sumiu entre o claim e a marcação (deleção concorrente) — resultado descartado",
                    treinoId);
            return false;
        }
        String motivoParcial = claim.motivoParcial();

        // D6b: houve escrita no treino durante o envio (ex.: edição aprovada). O que foi enviado não
        // descreve o conteúdo atual — volta para o retry, com tentativas zeradas, em qualquer desfecho.
        if (!Objects.equals(claim.versao(), treino.getVersao())) {
            if (resultado.sucesso()) {
                treino.marcarComoSincronizado(plataforma);
                treino.setExternalId(String.valueOf(resultado.eventId()));
            }
            treino.reiniciarSincronizacao(LocalDateTime.now(clock));
            log.info("Treino {} mudou durante o envio (versão {} -> {}): reenvio agendado",
                    treinoId, claim.versao(), treino.getVersao());
            treinoPlanejadoRepository.save(treino);
            return falhaDeAutenticacao(resultado);
        }

        boolean autenticacaoFalhou = false;
        if (resultado.sucesso()) {
            treino.marcarComoSincronizado(plataforma);
            treino.setExternalId(String.valueOf(resultado.eventId()));
            if (motivoParcial != null) {
                // O push funcionou, mas alguma prescrição de FC não pôde ser honrada. No payload
                // isso é indistinguível de "o treinador escolheu sem objetivo" — e são opostos.
                // O motivo distingue os dois desfechos possíveis: a etapa saiu sem meta, ou saiu
                // com o ritmo. Dizer "sem meta" quando o relógio está controlando ritmo seria o
                // aviso afirmar o que não aconteceu.
                treino.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO_PARCIAL);
                treino.setErroSincronizacao(motivoParcial);
            }
        } else {
            treino.marcarErroSincronizacao(resultado.statusErro(), resultado.mensagem());
            if (treino.atingiuLimiteTentativas()) {
                treino.setStatusSincronizacao(StatusSincronizacao.ERRO_PERMANENTE);
            }
            autenticacaoFalhou = resultado.statusErro() == StatusSincronizacao.ERRO_AUTENTICACAO;
        }
        treinoPlanejadoRepository.save(treino);
        return autenticacaoFalhou;
    }

    /** Qual desfecho o treinador precisa ver — {@code null} quando nada foi descartado. */
    private @Nullable String motivoParcial(IntervalsIcuWorkoutConverter.ResultadoConversao conversao) {
        boolean semMeta = conversao.fcDescartadaSemMeta();
        boolean comRitmo = conversao.fcDescartadaComRitmo();
        if (semMeta && comRitmo) {
            return MOTIVO_FC_MISTO;
        }
        if (comRitmo) {
            return MOTIVO_FC_COM_RITMO;
        }
        return semMeta ? MOTIVO_FC_SEM_META : null;
    }

    private @Nullable Long parseEventId(@Nullable String externalId) {
        if (externalId == null) {
            return null;
        }
        try {
            return Long.valueOf(externalId);
        } catch (NumberFormatException e) {
            log.warn("externalId '{}' não é um eventId numérico válido, tratando como primeiro push", externalId);
            return null;
        }
    }

    private static boolean falhaDeAutenticacao(PushResult resultado) {
        return !resultado.sucesso() && resultado.statusErro() == StatusSincronizacao.ERRO_AUTENTICACAO;
    }

    /** Estado interno entre a TX-A e a fase de rede. */
    private record ClaimResultado(@Nullable ProcessamentoResultado tipo,
                                  @Nullable StructuredWorkout workout,
                                  @Nullable Long eventIdArmazenado,
                                  @Nullable String motivoParcial,
                                  @Nullable Long versao,
                                  @Nullable String externalIdRelido,
                                  boolean vinculoRemovido) {
        /** Desfecho sem releitura do treino (não encontrado). */
        static ClaimResultado encerrado(ProcessamentoResultado tipo) {
            return new ClaimResultado(tipo, null, null, null, null, null, false);
        }

        static ClaimResultado encerrado(ProcessamentoResultado tipo, @Nullable String externalIdRelido,
                                        boolean vinculoRemovido) {
            return new ClaimResultado(tipo, null, null, null, null, externalIdRelido, vinculoRemovido);
        }

        static ClaimResultado reclamado(StructuredWorkout workout, @Nullable Long eventIdArmazenado,
                                        @Nullable String motivoParcial, @Nullable Long versao,
                                        @Nullable String externalIdRelido) {
            return new ClaimResultado(null, workout, eventIdArmazenado, motivoParcial, versao,
                    externalIdRelido, false);
        }
    }

    /**
     * Desfecho do processamento + metadados para o chamador decidir passos adicionais
     * (reconciliação de órfãos, nudge anti-debounce, agregação por lote).
     *
     * @param tipo             desfecho do processamento
     * @param criadoNovo       true quando o push CRIOU um evento novo (POST) — false em atualização
     *                         (PUT), erro ou desfecho sem rede
     * @param eventId          id do evento no intervals.icu quando o push teve sucesso; null nos demais
     * @param externalIdRelido vínculo do treino como a TX-A o releu — mais novo que o da lista do lote,
     *                         que pode ter sido carregada antes de outro envio gravar o id (D6e); null
     *                         sem releitura ou sem vínculo
     * @param vinculoRemovido  true só quando a TX-A resetou o vínculo de um treino que virou não
     *                         exportável: o evento antigo virou órfão e precisa de reconciliação (D6d)
     */
    public record ResultadoPush(ProcessamentoResultado tipo, boolean criadoNovo, @Nullable Long eventId,
                                @Nullable String externalIdRelido, boolean vinculoRemovido) {

        public ResultadoPush(ProcessamentoResultado tipo, boolean criadoNovo, @Nullable Long eventId) {
            this(tipo, criadoNovo, eventId, null, false);
        }

        static ResultadoPush simples(ProcessamentoResultado tipo) {
            return new ResultadoPush(tipo, false, null);
        }
    }

    /** Desfecho do processamento de um treino. */
    public enum ProcessamentoResultado {
        /** Treino não encontrado no tenant (deleção concorrente) — nenhuma mutação. */
        NAO_ENCONTRADO,
        /** Treino não é exportável (ex.: virou DESCANSO) — vínculo stale resetado se existia. */
        NAO_EXPORTAVEL,
        /** Outro worker já reclamou o treino nesta janela — desistência silenciosa. */
        CLAIM_PERDIDO,
        /**
         * Treino em revisão pelo treinador em plano reaberto — nada sai para o dispositivo e nada
         * muda no estado de sincronização; a versão aprovada anterior continua lá. NÃO é saída
         * antecipada para a reconciliação: o vínculo atual segue no conjunto, senão vira órfão.
         */
        EM_REVISAO,
        /** Push bem-sucedido, resultado persistido no treino. */
        PROCESSADO_SUCESSO,
        /** Push com erro (não-autenticação), resultado persistido no treino. */
        PROCESSADO_ERRO,
        /** Como {@link #PROCESSADO_ERRO}, mas o erro foi especificamente de autenticação. */
        PROCESSADO_ERRO_AUTENTICACAO
    }
}
