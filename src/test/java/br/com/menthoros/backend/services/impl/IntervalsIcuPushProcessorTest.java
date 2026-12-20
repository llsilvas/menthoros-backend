package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.domain.workout.StructuredWorkout;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.PushResult;
import br.com.menthoros.backend.services.WorkoutChannel;
import br.com.menthoros.backend.services.helper.IntervalsIcuWorkoutConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Fronteira transacional (hardening): {@link IntervalsIcuPushProcessor} usa um
 * {@code TransactionTemplate} PRÓPRIO (REQUIRES_NEW) construído a partir do
 * {@link PlatformTransactionManager} injetado. Um {@code PlatformTransactionManager} mockado
 * (todos os métodos no-op) é suficiente aqui: o {@code TransactionTemplate} real delega
 * start/commit/rollback ao mock, mas executa o callback (claim/marcação) inline e de forma
 * síncrona — os mocks de converter/channel/repository continuam sendo os únicos pontos de
 * verificação de comportamento.
 */
@ExtendWith(MockitoExtension.class)
class IntervalsIcuPushProcessorTest {

    private static final String PLATAFORMA = "INTERVALS_ICU";

    @Mock private IntervalsIcuWorkoutConverter converter;
    @Mock private WorkoutChannel workoutChannel;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private PlatformTransactionManager transactionManager;

    private IntervalsIcuPushProcessor processor;

    private UUID treinoId;
    private UUID tenantId;
    private IntegracaoExterna conexao;

    @BeforeEach
    void setUp() {
        treinoId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        conexao = new IntegracaoExterna();
        conexao.setId(UUID.randomUUID());
        conexao.setTenantId(tenantId);
        conexao.setPlataforma(FonteDados.INTERVALS_ICU);

        processor = new IntervalsIcuPushProcessor(converter, workoutChannel, treinoPlanejadoRepository,
                transactionManager, java.time.Clock.systemDefaultZone());
    }

    @Nested
    @DisplayName("processar")
    class Processar {

        @Test
        @DisplayName("treino não encontrado no tenant retorna NAO_ENCONTRADO sem qualquer mutação")
        void naoEncontradoRetornaSemMutacao() {
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.empty());

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.NAO_ENCONTRADO);
            assertThat(resultado.criadoNovo()).isFalse();
            assertThat(resultado.eventId()).isNull();
            verify(treinoPlanejadoRepository, never()).save(any());
            verify(treinoPlanejadoRepository, never()).saveAndFlush(any());
            verify(workoutChannel, never()).push(any(), any(), any());
        }

        @Test
        @DisplayName("não exportável sem vínculo prévio (nunca sincronizado) retorna NAO_EXPORTAVEL sem save")
        void naoExportavelSemEstadoPrevioNaoSalva() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.empty());

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.NAO_EXPORTAVEL);
            verify(treinoPlanejadoRepository, never()).save(any());
            verify(workoutChannel, never()).push(any(), any(), any());
        }

        @Test
        @DisplayName("não exportável com externalId/status sincronizado reseta o vínculo (NAO_SINCRONIZADO, "
                + "externalId nulo) e salva")
        void naoExportavelComEstadoSincronizadoReseta() {
            TreinoPlanejado t = treino("777", StatusSincronizacao.SINCRONIZADO);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.empty());

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.NAO_EXPORTAVEL);
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.NAO_SINCRONIZADO);
            assertThat(t.getExternalId()).isNull();
            verify(treinoPlanejadoRepository).save(t);
            verify(workoutChannel, never()).push(any(), any(), any());
        }

        @Test
        @DisplayName("CA5: conexão Garmin grava GARMIN como plataforma e o workoutId como externalId")
        void gravaPlataformaDaConexaoGarmin() {
            conexao.setPlataforma(FonteDados.GARMIN);
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(1000042L));

            processor.processar(treinoId, tenantId, conexao);

            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(t.getExternalId()).isEqualTo("1000042");
            assertThat(t.getExportadoPara()).isEqualTo("[\"GARMIN\"]");
        }

        @Test
        @DisplayName("claim: registrarTentativa + SINCRONIZANDO + saveAndFlush acontecem ANTES do push")
        void claimAntesDoPush() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();
            AtomicReference<StatusSincronizacao> statusNoClaim = new AtomicReference<>();
            AtomicReference<Integer> tentativasNoClaim = new AtomicReference<>();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenAnswer(invocation -> {
                TreinoPlanejado arg = invocation.getArgument(0);
                statusNoClaim.set(arg.getStatusSincronizacao());
                tentativasNoClaim.set(arg.getTentativasSincronizacao());
                return arg;
            });
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            processor.processar(treinoId, tenantId, conexao);

            assertThat(statusNoClaim.get()).isEqualTo(StatusSincronizacao.SINCRONIZANDO);
            assertThat(tentativasNoClaim.get()).isEqualTo(1);

            InOrder ordem = inOrder(treinoPlanejadoRepository, workoutChannel);
            ordem.verify(treinoPlanejadoRepository).saveAndFlush(t);
            ordem.verify(workoutChannel).push(eq(conexao), eq(workout), isNull());
        }

        @Test
        @DisplayName("treino já SINCRONIZANDO dentro da janela: CLAIM_PERDIDO sem mutação nem push (coach-editar-treino-aprovado)")
        void sincronizandoRecenteNaoReclama() {
            TreinoPlanejado t = treino("123", StatusSincronizacao.SINCRONIZANDO);
            t.setUltimaTentativaSincronizacao(java.time.LocalDateTime.now().minusMinutes(1));
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.CLAIM_PERDIDO);
            verify(treinoPlanejadoRepository, never()).saveAndFlush(any());
            verifyNoInteractions(converter, workoutChannel);
        }

        @Test
        @DisplayName("SINCRONIZANDO preso além da janela é reclamado de novo")
        void sincronizandoPresoReclama() {
            TreinoPlanejado t = treino("123", StatusSincronizacao.SINCRONIZANDO);
            t.setUltimaTentativaSincronizacao(java.time.LocalDateTime.now()
                    .minus(TreinoPlanejado.JANELA_SINCRONIZANDO).minusMinutes(1));
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenThrow(new OptimisticLockingFailureException("stale"));

            processor.processar(treinoId, tenantId, conexao);

            verify(treinoPlanejadoRepository).saveAndFlush(t);
        }

        @Test
        @DisplayName("saveAndFlush lança OptimisticLockingFailureException retorna CLAIM_PERDIDO sem push")
        void claimPerdidoNaoChamaPush() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenThrow(new OptimisticLockingFailureException("stale"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.CLAIM_PERDIDO);
            assertThat(resultado.criadoNovo()).isFalse();
            assertThat(resultado.eventId()).isNull();
            verify(workoutChannel, never()).push(any(), any(), any());
        }

        @Test
        @DisplayName("push com sucesso (okCriado) marca sincronizado, criadoNovo=true, eventId e externalId numérico")
        void sucessoOkCriadoMarcaSincronizado() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            assertThat(resultado.criadoNovo()).isTrue();
            assertThat(resultado.eventId()).isEqualTo(111L);
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(t.getExternalId()).isEqualTo("111");
            verify(treinoPlanejadoRepository).save(t);
        }

        @Test
        @DisplayName("meta de FC descartada: push bem-sucedido vira SINCRONIZADO_PARCIAL com o motivo")
        void metaDescartadaMarcaParcial() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(
                    new IntervalsIcuWorkoutConverter.ResultadoConversao(workout, true, false)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            // O push funcionou — o desfecho continua sucesso e o vínculo é gravado.
            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            assertThat(t.getExternalId()).isEqualTo("111");
            // ...mas o treinador precisa saber que a prescrição dele não foi honrada.
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO_PARCIAL);
            assertThat(t.getErroSincronizacao())
                    .isEqualTo(IntervalsIcuPushProcessor.MOTIVO_FC_SEM_META);
        }

        @Test
        @DisplayName("FC descartada com ritmo: o motivo diz que a etapa foi com o ritmo prescrito")
        void metaDescartadaComRitmoInformaORitmo() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(
                    new IntervalsIcuWorkoutConverter.ResultadoConversao(workout, false, true)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            processor.processar(treinoId, tenantId, conexao);

            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO_PARCIAL);
            assertThat(t.getErroSincronizacao()).isEqualTo(IntervalsIcuPushProcessor.MOTIVO_FC_COM_RITMO);
            assertThat(t.getErroSincronizacao()).contains("ritmo prescrito");
        }

        @Test
        @DisplayName("os dois desfechos no mesmo treino: motivo misto")
        void metaDescartadaMistaInformaOsDois() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(
                    new IntervalsIcuWorkoutConverter.ResultadoConversao(workout, true, true)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            processor.processar(treinoId, tenantId, conexao);

            assertThat(t.getErroSincronizacao()).isEqualTo(IntervalsIcuPushProcessor.MOTIVO_FC_MISTO);
        }

        @Test
        @DisplayName("sem meta descartada: SINCRONIZADO limpo, sem motivo — o outro caminho até \"sem objetivo\"")
        void semDescarteNaoMarcaParcial() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            processor.processar(treinoId, tenantId, conexao);

            // Treinador que escolheu não prescrever meta não gera aviso nenhum: é prescrição válida.
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(t.getErroSincronizacao()).isNull();
        }

        @Test
        @DisplayName("push com sucesso (okAtualizado) retorna criadoNovo=false")
        void sucessoOkAtualizadoCriadoNovoFalse() {
            TreinoPlanejado t = treino("111", StatusSincronizacao.ERRO_TEMPORARIO);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), eq(111L))).thenReturn(PushResult.okAtualizado(111L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            assertThat(resultado.criadoNovo()).isFalse();
            assertThat(resultado.eventId()).isEqualTo(111L);
        }

        @Test
        @DisplayName("erro de autenticação retorna PROCESSADO_ERRO_AUTENTICACAO")
        void erroAutenticacaoRetornaTipoDedicado() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull()))
                    .thenReturn(PushResult.erro(StatusSincronizacao.ERRO_AUTENTICACAO, "token expirado"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo())
                    .isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_ERRO_AUTENTICACAO);
            assertThat(resultado.criadoNovo()).isFalse();
            assertThat(resultado.eventId()).isNull();
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.ERRO_AUTENTICACAO);
        }

        @Test
        @DisplayName("erro com limite de tentativas esgotado escala o treino para ERRO_PERMANENTE")
        void erroComLimiteEsgotadoEscalaParaErroPermanente() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.ERRO_TEMPORARIO);
            t.setTentativasSincronizacao(4); // registrarTentativaSincronizacao() leva a 5 => atingiuLimiteTentativas()
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull()))
                    .thenReturn(PushResult.erro(StatusSincronizacao.ERRO_TEMPORARIO, "timeout"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_ERRO);
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.ERRO_PERMANENTE);
        }

        @Test
        @DisplayName("channel LANÇA (violação de contrato) degrada para ERRO_TEMPORARIO e nunca deixa o "
                + "treino preso em SINCRONIZANDO")
        void channelLancaDegradaParaErroTemporario() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull()))
                    .thenThrow(new RuntimeException("violação de contrato"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_ERRO);
            assertThat(t.getStatusSincronizacao())
                    .isEqualTo(StatusSincronizacao.ERRO_TEMPORARIO)
                    .isNotEqualTo(StatusSincronizacao.SINCRONIZANDO);
            assertThat(t.getErroSincronizacao()).contains("violação de contrato").contains("intervals.icu");
            verify(treinoPlanejadoRepository).save(t);
        }

        @Test
        @DisplayName("channel LANÇA com conexão Garmin: a mensagem persistida cita Garmin Connect, não intervals.icu")
        void channelLancaCitaGarmin() {
            conexao.setPlataforma(FonteDados.GARMIN);
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenThrow(new RuntimeException("boom"));

            processor.processar(treinoId, tenantId, conexao);

            assertThat(t.getErroSincronizacao()).contains("Garmin Connect").doesNotContain("intervals.icu");
        }

        @Test
        @DisplayName("treino some entre a TX-A (claim) e a TX-B (marcação): resultado descartado sem NPE")
        void treinoSomeEntreClaimEMarcacaoSemNpe() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(t))
                    .thenReturn(Optional.empty());
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(999L));

            assertThatCode(() -> processor.processar(treinoId, tenantId, conexao)).doesNotThrowAnyException();

            verify(treinoPlanejadoRepository, never()).save(any());
        }

        @Test
        @DisplayName("externalId não numérico é tratado como primeiro push (eventIdArmazenado null)")
        void externalIdNaoNumericoTratadoComoPrimeiroPush() {
            TreinoPlanejado t = treino("nao-numerico", StatusSincronizacao.ERRO_TEMPORARIO);
            StructuredWorkout workout = workout();

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(555L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            verify(workoutChannel).push(eq(conexao), eq(workout), isNull());
        }

        @Test
        @DisplayName("N7g: treino em revisão retorna EM_REVISAO sem mutação, sem tentativa e sem push")
        void emRevisaoNaoMutaNemEnvia() {
            TreinoPlanejado t = treino("123", StatusSincronizacao.AGUARDANDO_RETRY);
            t.setTentativasSincronizacao(2);
            t.setRevisaoPendente(true);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.EM_REVISAO);
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(t.getTentativasSincronizacao()).isEqualTo(2);
            verify(treinoPlanejadoRepository, never()).save(any());
            verify(treinoPlanejadoRepository, never()).saveAndFlush(any());
            verifyNoInteractions(converter, workoutChannel);
        }

        @Test
        @DisplayName("D6: treino em revisão que virou DESCANSO sai EM_REVISAO sem resetar o vínculo")
        void emRevisaoNaoExportavelPreservaVinculo() {
            TreinoPlanejado t = treino("123", StatusSincronizacao.SINCRONIZADO);
            t.setRevisaoPendente(true);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.EM_REVISAO);
            assertThat(t.getExternalId()).isEqualTo("123");
            assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            verifyNoInteractions(converter);
        }

        @Test
        @DisplayName("D6/D6e: treino em revisão com envio no ar sai CLAIM_PERDIDO, não EM_REVISAO")
        void emRevisaoComEnvioNoArSaiClaimPerdido() {
            TreinoPlanejado t = treino(null, StatusSincronizacao.SINCRONIZANDO);
            t.setUltimaTentativaSincronizacao(java.time.LocalDateTime.now().minusMinutes(1));
            t.setRevisaoPendente(true);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.CLAIM_PERDIDO);
            verifyNoInteractions(converter, workoutChannel);
        }

        @Test
        @DisplayName("N7k: versão mudou durante o envio e o push teve sucesso — AGUARDANDO_RETRY com o externalId gravado")
        void versaoDivergenteComSucessoAguardaRetry() {
            TreinoPlanejado noClaim = treino(null, StatusSincronizacao.PENDENTE);
            noClaim.setVersao(1L);
            TreinoPlanejado editado = treino(null, StatusSincronizacao.SINCRONIZANDO);
            editado.setVersao(3L);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(noClaim), Optional.of(editado));
            when(converter.converter(noClaim)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(noClaim)).thenAnswer(inv -> {
                noClaim.setVersao(2L);
                return noClaim;
            });
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            assertThat(editado.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(editado.getExternalId()).isEqualTo("111");
            assertThat(editado.getTentativasSincronizacao()).isZero();
            verify(treinoPlanejadoRepository).save(editado);
        }

        @Test
        @DisplayName("N7n: versão mudou e o envio antigo falhou na última tentativa — AGUARDANDO_RETRY zerado, não ERRO_PERMANENTE")
        void versaoDivergenteComErroNaUltimaTentativaNaoEsgota() {
            TreinoPlanejado noClaim = treino("500", StatusSincronizacao.ERRO_TEMPORARIO);
            noClaim.setTentativasSincronizacao(4);
            noClaim.setVersao(1L);
            TreinoPlanejado editado = treino("500", StatusSincronizacao.SINCRONIZANDO);
            editado.setTentativasSincronizacao(5);
            editado.setVersao(3L);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(noClaim), Optional.of(editado));
            when(converter.converter(noClaim)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(noClaim)).thenAnswer(inv -> {
                noClaim.setVersao(2L);
                return noClaim;
            });
            when(workoutChannel.push(eq(conexao), eq(workout), eq(500L)))
                    .thenReturn(PushResult.erro(StatusSincronizacao.ERRO_TEMPORARIO, "timeout"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_ERRO);
            assertThat(editado.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(editado.getTentativasSincronizacao()).isZero();
            assertThat(editado.getErroSincronizacao()).isNull();
            assertThat(editado.getExternalId()).isEqualTo("500");
        }

        @Test
        @DisplayName("N7o: conflito otimista na marcação é refeito uma vez com releitura")
        void conflitoNaMarcacaoRefeitoUmaVez() {
            TreinoPlanejado noClaim = treino(null, StatusSincronizacao.PENDENTE);
            noClaim.setVersao(1L);
            TreinoPlanejado primeiraLeitura = treino(null, StatusSincronizacao.SINCRONIZANDO);
            primeiraLeitura.setVersao(2L);
            TreinoPlanejado releitura = treino(null, StatusSincronizacao.SINCRONIZANDO);
            releitura.setVersao(3L);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(noClaim), Optional.of(primeiraLeitura), Optional.of(releitura));
            when(converter.converter(noClaim)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(noClaim)).thenAnswer(inv -> {
                noClaim.setVersao(2L);
                return noClaim;
            });
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));
            when(treinoPlanejadoRepository.save(primeiraLeitura)).thenThrow(new OptimisticLockingFailureException("edição"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            assertThat(releitura.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
            assertThat(releitura.getExternalId()).isEqualTo("111");
            verify(treinoPlanejadoRepository).save(releitura);
        }

        @Test
        @DisplayName("N7o: dois conflitos seguidos na marcação não relançam e devolvem o resultado do HTTP")
        void doisConflitosNaMarcacaoNaoRelancam() {
            TreinoPlanejado noClaim = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(noClaim));
            when(converter.converter(noClaim)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(noClaim)).thenReturn(noClaim);
            when(workoutChannel.push(eq(conexao), eq(workout), isNull())).thenReturn(PushResult.okCriado(111L));
            when(treinoPlanejadoRepository.save(noClaim)).thenThrow(new OptimisticLockingFailureException("edição"));

            IntervalsIcuPushProcessor.ResultadoPush[] resultado = new IntervalsIcuPushProcessor.ResultadoPush[1];
            assertThatCode(() -> resultado[0] = processor.processar(treinoId, tenantId, conexao))
                    .doesNotThrowAnyException();

            assertThat(resultado[0].tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            verify(treinoPlanejadoRepository, times(2)).save(noClaim);
        }

        @Test
        @DisplayName("N7o: conflito no claim que não é outro worker é refeito com releitura e envia")
        void conflitoNoClaimRefeitoUmaVez() {
            TreinoPlanejado primeira = treino("123", StatusSincronizacao.SINCRONIZADO);
            TreinoPlanejado releitura = treino("123", StatusSincronizacao.SINCRONIZADO);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(primeira), Optional.of(releitura));
            when(converter.converter(any())).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(primeira)).thenThrow(new OptimisticLockingFailureException("execução"));
            when(treinoPlanejadoRepository.saveAndFlush(releitura)).thenReturn(releitura);
            when(workoutChannel.push(eq(conexao), eq(workout), eq(123L))).thenReturn(PushResult.okAtualizado(123L));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.PROCESSADO_SUCESSO);
            verify(workoutChannel).push(eq(conexao), eq(workout), eq(123L));
        }

        @Test
        @DisplayName("N7o: dois conflitos seguidos no claim retornam CLAIM_PERDIDO sem relançar nem enviar")
        void doisConflitosNoClaimDesistem() {
            TreinoPlanejado primeira = treino(null, StatusSincronizacao.PENDENTE);
            TreinoPlanejado releitura = treino(null, StatusSincronizacao.PENDENTE);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId))
                    .thenReturn(Optional.of(primeira), Optional.of(releitura));
            when(converter.converter(any())).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(any())).thenThrow(new OptimisticLockingFailureException("stale"));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.tipo()).isEqualTo(IntervalsIcuPushProcessor.ProcessamentoResultado.CLAIM_PERDIDO);
            assertThat(resultado.externalIdRelido()).isNull();
            verify(treinoPlanejadoRepository, times(2)).saveAndFlush(any());
            verify(workoutChannel, never()).push(any(), any(), any());
        }

        @Test
        @DisplayName("D6d: vinculoRemovido só quando o claim reseta o vínculo de treino não exportável")
        void vinculoRemovidoSoNoReset() {
            TreinoPlanejado vinculado = treino("777", StatusSincronizacao.SINCRONIZADO);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(vinculado));
            when(converter.converter(vinculado)).thenReturn(Optional.empty());

            IntervalsIcuPushProcessor.ResultadoPush comReset = processor.processar(treinoId, tenantId, conexao);

            TreinoPlanejado nunca = treino(null, StatusSincronizacao.PENDENTE);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(nunca));
            when(converter.converter(nunca)).thenReturn(Optional.empty());

            IntervalsIcuPushProcessor.ResultadoPush semReset = processor.processar(treinoId, tenantId, conexao);

            assertThat(comReset.vinculoRemovido()).isTrue();
            assertThat(semReset.vinculoRemovido()).isFalse();
        }

        @Test
        @DisplayName("N7s: EM_REVISAO devolve o externalId relido, que pode ter sido gravado depois da carga do lote")
        void emRevisaoDevolveExternalIdRelido() {
            TreinoPlanejado t = treino("1000042", StatusSincronizacao.AGUARDANDO_RETRY);
            t.setRevisaoPendente(true);
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));

            IntervalsIcuPushProcessor.ResultadoPush resultado = processor.processar(treinoId, tenantId, conexao);

            assertThat(resultado.externalIdRelido()).isEqualTo("1000042");
        }

        @Test
        @DisplayName("D6e: erro de push devolve o externalId relido no claim; NAO_ENCONTRADO não devolve nada")
        void erroDevolveExternalIdRelidoENaoEncontradoNao() {
            TreinoPlanejado t = treino("500", StatusSincronizacao.ERRO_TEMPORARIO);
            StructuredWorkout workout = workout();
            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(t));
            when(converter.converter(t)).thenReturn(Optional.of(conversao(workout)));
            when(treinoPlanejadoRepository.saveAndFlush(t)).thenReturn(t);
            when(workoutChannel.push(eq(conexao), eq(workout), eq(500L)))
                    .thenReturn(PushResult.erro(StatusSincronizacao.ERRO_TEMPORARIO, "timeout"));

            IntervalsIcuPushProcessor.ResultadoPush comErro = processor.processar(treinoId, tenantId, conexao);

            when(treinoPlanejadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.empty());
            IntervalsIcuPushProcessor.ResultadoPush naoEncontrado = processor.processar(treinoId, tenantId, conexao);

            assertThat(comErro.externalIdRelido()).isEqualTo("500");
            assertThat(naoEncontrado.externalIdRelido()).isNull();
        }
    }

    @Nested
    @DisplayName("tenantValido")
    class TenantValido {

        @Test
        @DisplayName("tenants iguais retorna true")
        void tenantsIguaisRetornaTrue() {
            assertThat(IntervalsIcuPushProcessor.tenantValido(treinoId, tenantId, tenantId)).isTrue();
        }

        @Test
        @DisplayName("tenants divergentes retorna false")
        void tenantsDivergentesRetornaFalse() {
            assertThat(IntervalsIcuPushProcessor.tenantValido(treinoId, tenantId, UUID.randomUUID())).isFalse();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private TreinoPlanejado treino(String externalId, StatusSincronizacao status) {
        TreinoPlanejado t = new TreinoPlanejado();
        t.setId(treinoId);
        t.setTenantId(tenantId);
        t.setExternalId(externalId);
        t.setTipoTreino(TipoTreino.REGENERATIVO);
        t.setStatusSincronizacao(status);
        t.setTentativasSincronizacao(0);
        return t;
    }

    private StructuredWorkout workout() {
        return new StructuredWorkout("menthoros-x", "TREINO", null, LocalDate.now(), "desc", List.of());
    }

    /** Conversão sem meta descartada — o caso normal; o descarte tem teste próprio. */
    private IntervalsIcuWorkoutConverter.ResultadoConversao conversao(StructuredWorkout workout) {
        return new IntervalsIcuWorkoutConverter.ResultadoConversao(workout, false, false);
    }
}
