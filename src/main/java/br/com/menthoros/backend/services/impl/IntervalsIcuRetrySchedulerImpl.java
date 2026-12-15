package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.repository.IntegracaoExternaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.GarminConnectionService;
import br.com.menthoros.backend.services.impl.IntervalsIcuPushProcessor.ProcessamentoResultado;
import br.com.menthoros.backend.services.impl.IntervalsIcuPushProcessor.ResultadoPush;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Reprocessa periodicamente treinos planejados que ficaram em estado de retry do push para o
 * intervals.icu ({@code AGUARDANDO_RETRY}, {@code ERRO_TEMPORARIO}, {@code ERRO_LIMITE_RATE}) —
 * padrão de {@link DailyActivitySyncSchedulerImpl}: erro por treino não aborta o batch, validação
 * de tenant com log de segurança, log estruturado.
 *
 * <p>NUNCA varre {@code SINCRONIZANDO} (treino sendo processado agora pelo
 * {@link IntervalsIcuPushListener} ou por outro worker deste scheduler) nem
 * {@code PENDENTE}/{@code NAO_SINCRONIZADO} (treino recém-aprovado ainda não tocado pelo
 * listener) — a precedência do listener sobre o retry é uma invariante de segurança (spec
 * 3.3 + 8.2): tocar esses estados aqui duplicaria o processamento de um treino que outro worker
 * já reclamou ou ainda nem começou.
 *
 * <p>Quando o atleta não tem mais conexão ativa com o intervals.icu (desconectou depois do push
 * original), o treino é pulado sem qualquer mutação de estado — decisão deliberada: o retry nunca
 * vai suceder sem reconexão, mas se o atleta reconectar depois, o próximo ciclo deste scheduler
 * retoma o retry automaticamente a partir do mesmo estado. Escalar para {@code ERRO_AUTENTICACAO}
 * ou {@code DESABILITADO} aqui destruiria essa recuperação automática e exigiria reprocessamento
 * manual do coach.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IntervalsIcuRetrySchedulerImpl {

    private final GarminConnectionService connectionService;
    private final IntervalsIcuPushProcessor pushProcessor;
    private final TreinoPlanejadoRepository treinoPlanejadoRepository;
    private final IntegracaoExternaRepository integracaoExternaRepository;
    private final IntervalsIcuPushListener pushListener;

    /**
     * Varre e reprocessa treinos planejados nos estados de retry do push intervals.icu.
     *
     * <p><b>Idempotente:</b> YES — mesmo claim atômico do {@link IntervalsIcuPushProcessor}
     * (transição condicional + {@code @Version}); reexecutar sobre o mesmo treino converge para o
     * mesmo estado final.
     * <p><b>Side Effects:</b> chamada HTTP externa (push, fora de TX) + atualização de
     * {@link TreinoPlanejado} em TXs próprias e curtas do processor — este método NÃO abre
     * transação de lote (CA1 do hardening): claim perdido em um treino não arrasta os demais.
     * Ao final do ciclo, toda {@link IntegracaoExterna} com ao menos um retry
     * {@code PROCESSADO_SUCESSO} tem {@code ultimaSincronizacao}
     * atualizado exatamente uma vez, mesmo com múltiplos treinos bem-sucedidos da mesma
     * conexão no ciclo (CA3 do hardening).
     * <p><b>Tenant-aware:</b> YES — job de sistema sem contexto de requisição HTTP; cada treino usa
     * o próprio {@code tenantId} ({@code treino.getTenantId()}) nas operações, nunca
     * {@code TenantContext}. Mismatch entre o tenant do treino e a assessoria do atleta é logado
     * como violação de segurança e o treino é pulado.
     */
    @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT5M")
    public void reprocessarPendentes() {
        List<TreinoPlanejado> candidatos = treinoPlanejadoRepository.findAllAguardandoRetryIntervalsIcu();
        log.info("Retry intervals.icu: {} treinos candidatos a reprocessamento", candidatos.size());

        Map<UUID, IntegracaoExterna> conexoesComSucesso = new HashMap<>();
        Set<UUID> planosReprocessados = new HashSet<>();
        int processados = 0;
        for (TreinoPlanejado treino : candidatos) {
            try {
                if (processarRetry(treino, conexoesComSucesso, planosReprocessados)) {
                    processados++;
                }
            } catch (Exception e) {
                // Erro em um treino não pode abortar o processamento dos demais.
                log.error("Erro inesperado no retry do treino {}: {}", treino.getId(), e.getMessage(), e);
            }
        }
        atualizarUltimaSincronizacao(conexoesComSucesso);
        log.info("Retry intervals.icu concluído: {} de {} treinos processados", processados, candidatos.size());
    }

    /**
     * @return true se o treino chegou a ser processado (push tentado via
     *         {@link IntervalsIcuPushProcessor}), false se pulado sem mutação de estado.
     */
    private boolean processarRetry(TreinoPlanejado treino, Map<UUID, IntegracaoExterna> conexoesComSucesso,
                                   Set<UUID> planosReprocessados) {
        UUID treinoId = treino.getId();

        // O lote do plano já passou por este treino neste ciclo; o snapshot da lista está velho.
        if (treino.getPlanoSemanal() != null && planosReprocessados.contains(treino.getPlanoSemanal().getId())) {
            return false;
        }

        // Limite de tentativas já esgotado finaliza como estado final sem nova chamada de rede —
        // independente da janela de retry ter passado ou não.
        if (treino.atingiuLimiteTentativas()) {
            treino.setStatusSincronizacao(StatusSincronizacao.ERRO_PERMANENTE);
            treinoPlanejadoRepository.save(treino);
            log.info("Retry intervals.icu: treino {} atingiu limite de tentativas, escalado para ERRO_PERMANENTE",
                    treinoId);
            return false;
        }

        // Janela de 5 minutos entre tentativas ainda não vencida — pula sem mutação.
        if (!treino.podeRetentarSincronizacao()) {
            return false;
        }

        UUID atletaId = resolverAtletaTenantValidado(treino);
        if (atletaId == null) {
            return false;
        }
        UUID tenantId = treino.getTenantId();

        Optional<IntegracaoExterna> conexaoOpt = connectionService.conexaoDeCanal(atletaId, tenantId);
        if (conexaoOpt.isEmpty()) {
            log.info("Retry intervals.icu pulado: atleta {} sem conexão ativa. treino={}", atletaId, treinoId);
            return false;
        }
        IntegracaoExterna conexao = conexaoOpt.get();

        ResultadoPush resultado = pushProcessor.processar(treinoId, tenantId, conexao);
        if (resultado.tipo() == ProcessamentoResultado.PROCESSADO_SUCESSO) {
            conexoesComSucesso.putIfAbsent(conexao.getId(), conexao);
        }
        // D6d: o claim resetou o vínculo de um treino que virou não exportável (ex.: revisão aprovada
        // como DESCANSO) e o evento antigo ficou no dispositivo. Só o listener reconcilia órfãos —
        // com os treinos em revisão no conjunto e a janela da semana inteira (data movida inclusa).
        if (resultado.tipo() == ProcessamentoResultado.NAO_EXPORTAVEL && resultado.vinculoRemovido()) {
            UUID planoId = treino.getPlanoSemanal().getId();
            planosReprocessados.add(planoId);
            pushListener.reprocessarPlano(planoId, atletaId, tenantId);
        }
        return true;
    }

    /**
     * Grava só a coluna {@code ultimaSincronizacao}, uma única vez por conexão, em todas as que
     * tiveram ao menos um retry bem-sucedido no ciclo (CA3 do hardening) — o mesmo instante é usado
     * para todas, refletindo que pertencem ao mesmo ciclo do scheduler.
     */
    private void atualizarUltimaSincronizacao(Map<UUID, IntegracaoExterna> conexoesComSucesso) {
        if (conexoesComSucesso.isEmpty()) {
            return;
        }
        Instant agora = Instant.now();
        for (IntegracaoExterna conexao : conexoesComSucesso.values()) {
            // Sem save da entidade: a instância é anterior ao reprocessamento de plano do ciclo e
            // apagaria o lastSyncError que ele gravou.
            integracaoExternaRepository.atualizarUltimaSincronizacao(conexao.getId(), conexao.getTenantId(), agora);
        }
    }

    /**
     * Resolve o atletaId a partir do treino, validando em profundidade que a assessoria do atleta
     * bate com {@code treino.getTenantId()} — defesa contra dado corrompido, via helper
     * compartilhado {@link IntervalsIcuPushProcessor#tenantValido} (mesmo log SECURITY do
     * {@link IntervalsIcuPushListener}).
     *
     * @return o atletaId validado, ou {@code null} quando o treino deve ser pulado
     */
    private UUID resolverAtletaTenantValidado(TreinoPlanejado treino) {
        Atleta atleta = treino.getAtleta();
        if (atleta == null || atleta.getAssessoria() == null) {
            log.warn("Retry intervals.icu pulado: treino {} sem atleta/assessoria resolvida", treino.getId());
            return null;
        }
        UUID tenantDoAtleta = atleta.getAssessoria().getId();
        if (!IntervalsIcuPushProcessor.tenantValido(treino.getId(), treino.getTenantId(), tenantDoAtleta)) {
            return null;
        }
        return atleta.getId();
    }
}
