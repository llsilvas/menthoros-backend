package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.PlanoSemanalOutputDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.AthleteBaselineState;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.enums.OrigemAprovacao;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.events.PlanoAprovadoEvent;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.exception.DomainConflictException;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.mapper.PlanoSemanalMapper;
import br.com.menthoros.backend.repository.AthleteBaselineStateRepository;
import br.com.menthoros.backend.repository.PlanoSemanalRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.services.impl.PlanoReviewServiceImpl;
import br.com.menthoros.backend.services.onboarding.ConfidenceTier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import br.com.menthoros.backend.entity.RevisaoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.ConsumedReviewOutcome;
import br.com.menthoros.backend.enums.FocusSource;
import org.mockito.Mock;
import br.com.menthoros.backend.services.helper.ConsumedReviewOutcomeResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PlanoReviewServiceImplTest {

    @Mock private PlanoSemanalRepository planoSemanalRepository;
    @Mock private PlanoSemanalMapper planoSemanalMapper;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AthleteBaselineStateRepository athleteBaselineStateRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private br.com.menthoros.backend.services.GarminConnectionService garminConnectionService;
    @Mock private br.com.menthoros.backend.repository.SeasonWeekRepository seasonWeekRepository;
    // Reais, não mocks: o resolver é lógica pura e o registry em memória deixa a métrica
    // observável — mockar aqui esconderia o desfecho em vez de exercitá-lo.
    @Spy private ConsumedReviewOutcomeResolver outcomeResolver = new ConsumedReviewOutcomeResolver();
    @Spy private MeterRegistry meterRegistry = new SimpleMeterRegistry();
    @InjectMocks private PlanoReviewServiceImpl service;

    private UUID tenantId;
    private UUID planoId;
    private UUID atletaId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        planoId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
    }

    // =========================================================================
    // listarPlanosPendentes
    // =========================================================================

    @Nested
    @DisplayName("listarPlanosPendentes")
    class ListarPlanosPendentes {

        @Test
        @DisplayName("retorna lista mapeada de planos AGUARDANDO_REVISAO do tenant")
        void retornaListaMapeada() {
            PlanoSemanal plano = planoAguardando();
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.AGUARDANDO_REVISAO);

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.AGUARDANDO_REVISAO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPendentes(tenantId);

            assertThat(resultado).containsExactly(dto);
        }

        @Test
        @DisplayName("retorna lista vazia quando não há planos pendentes")
        void retornaVazioSemPendentes() {
            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.AGUARDANDO_REVISAO), any(LocalDate.class)))
                    .thenReturn(List.of());

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPendentes(tenantId);

            assertThat(resultado).isEmpty();
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando tenantId é nulo")
        void lancaExcecaoParaTenantIdNulo() {
            assertThatThrownBy(() -> service.listarPlanosPendentes(null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("tenantId");

            verifyNoInteractions(planoSemanalRepository);
        }
    }

    // =========================================================================
    // aprovarPlano
    // =========================================================================

    @Nested
    @DisplayName("aprovarPlano")
    class AprovarPlano {

        @Test
        @DisplayName("plano que consumiu revisão sem ajuste do coach registra NO_ADJUSTMENT (CA8)")
        void registraDesfechoSemAjuste() {
            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            plano.setConsumedReview(RevisaoSemanal.builder()
                    .id(UUID.randomUUID()).focusSource(FocusSource.TEMPLATE).build());
            plano.setConsumedReviewOutcome(ConsumedReviewOutcome.PENDING);
            plano.setTreinosPlanejados(List.of(new TreinoPlanejado()));

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(any())).thenReturn(plano);
            when(planoSemanalMapper.toOutputDtoSafe(plano))
                    .thenReturn(outputDto(PlanoReviewStatus.APROVADO));

            service.aprovarPlano(planoId, tenantId);

            assertThat(plano.getConsumedReviewOutcome()).isEqualTo(ConsumedReviewOutcome.NO_ADJUSTMENT);
            assertThat(meterRegistry.counter("weekly_review.outcome",
                    "outcome", "NO_ADJUSTMENT", "focus_source", "TEMPLATE").count()).isEqualTo(1.0);
        }

        @Test
        @DisplayName("plano sem revisão consumida não recebe desfecho nem métrica")
        void semRevisaoNaoRegistraDesfecho() {
            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            plano.setConsumedReviewOutcome(ConsumedReviewOutcome.NOT_CONSUMED);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(any())).thenReturn(plano);
            when(planoSemanalMapper.toOutputDtoSafe(plano))
                    .thenReturn(outputDto(PlanoReviewStatus.APROVADO));

            service.aprovarPlano(planoId, tenantId);

            assertThat(plano.getConsumedReviewOutcome()).isEqualTo(ConsumedReviewOutcome.NOT_CONSUMED);
            assertThat(meterRegistry.find("weekly_review.outcome").counters()).isEmpty();
        }

        @Test
        @DisplayName("happy path: AGUARDANDO_REVISAO → APROVADO; reviewComment zerado; publica PlanoAprovadoEvent")
        void aprovaPlanoPendente() {
            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.APROVADO);

            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(any())).thenReturn(plano);
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            PlanoSemanalOutputDto resultado = service.aprovarPlano(planoId, tenantId);

            assertThat(resultado).isEqualTo(dto);

            ArgumentCaptor<PlanoSemanal> saveCaptor = ArgumentCaptor.forClass(PlanoSemanal.class);
            verify(planoSemanalRepository).save(saveCaptor.capture());
            assertThat(saveCaptor.getValue().getReviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
            assertThat(saveCaptor.getValue().getReviewComment()).isNull();
            assertThat(saveCaptor.getValue().getOrigemAprovacao()).isEqualTo(OrigemAprovacao.COACH);

            // Verifica que o evento foi publicado com os dados corretos
            ArgumentCaptor<PlanoAprovadoEvent> eventCaptor = ArgumentCaptor.forClass(PlanoAprovadoEvent.class);
            verify(eventPublisher).publishEvent(eventCaptor.capture());
            PlanoAprovadoEvent evento = eventCaptor.getValue();
            assertThat(evento.planoId()).isEqualTo(planoId);
            assertThat(evento.atletaId()).isEqualTo(atletaId);
            assertThat(evento.tenantId()).isEqualTo(tenantId);
        }

        @Test
        @DisplayName("lança DomainNotFoundException quando plano não existe no tenant")
        void lancaNotFoundQuandoPlanoAusente() {
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.aprovarPlano(planoId, tenantId))
                    .isInstanceOf(DomainNotFoundException.class);

            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança DomainRuleViolationException quando plano já está APROVADO; NÃO publica evento")
        void lancaRuleViolationQuandoJaAprovado() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.APROVADO);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.of(plano));

            assertThatThrownBy(() -> service.aprovarPlano(planoId, tenantId))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Aprovado");

            verify(planoSemanalRepository, never()).save(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("lança DomainRuleViolationException quando plano está REJEITADO; NÃO publica evento")
        void lancaRuleViolationQuandoRejeitado() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.REJEITADO);
            when(planoSemanalRepository.findByIdAndTenantIdForUpdate(planoId, tenantId))
                    .thenReturn(Optional.of(plano));

            assertThatThrownBy(() -> service.aprovarPlano(planoId, tenantId))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Rejeitado");

            verify(planoSemanalRepository, never()).save(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("lança IllegalArgumentException para planoId nulo")
        void lancaExcecaoParaPlanoIdNulo() {
            assertThatThrownBy(() -> service.aprovarPlano(null, tenantId))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(planoSemanalRepository);
        }

    }

    // =========================================================================
    // aprovarTransicao (athlete-onboarding-baseline, extraído para reuso pelo auto-approve)
    // =========================================================================

    @Nested
    @DisplayName("aprovarTransicao")
    class AprovarTransicao {

        @Test
        @DisplayName("aplica os mesmos 4 efeitos de aprovarPlano: status, comment, save, evento — mais a origem")
        void aplicaOsMesmosEfeitosDeAprovarPlano() {
            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            when(planoSemanalRepository.save(any())).thenReturn(plano);

            PlanoSemanal resultado = service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

            assertThat(resultado.getReviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
            assertThat(resultado.getReviewComment()).isNull();
            assertThat(resultado.getOrigemAprovacao()).isEqualTo(OrigemAprovacao.COACH);
            verify(planoSemanalRepository).save(plano);

            ArgumentCaptor<PlanoAprovadoEvent> eventCaptor = ArgumentCaptor.forClass(PlanoAprovadoEvent.class);
            verify(eventPublisher).publishEvent(eventCaptor.capture());
            assertThat(eventCaptor.getValue().atletaId()).isEqualTo(atletaId);
            assertThat(eventCaptor.getValue().tenantId()).isEqualTo(tenantId);
        }

        @Test
        @DisplayName("N7b: publica todos os treinos em revisão do plano (add-reopened-plan-workout-freeze, D3)")
        void limpaMarcadorDeTodosOsTreinos() {
            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            plano.setMotivoReabertura(br.com.menthoros.backend.enums.MotivoReaberturaRevisao.PROVA_INSERIDA);
            br.com.menthoros.backend.entity.TreinoPlanejado editado = new br.com.menthoros.backend.entity.TreinoPlanejado();
            editado.setRevisaoPendente(true);
            br.com.menthoros.backend.entity.TreinoPlanejado criado = new br.com.menthoros.backend.entity.TreinoPlanejado();
            criado.setRevisaoPendente(true);
            plano.setTreinosPlanejados(new java.util.ArrayList<>(java.util.List.of(editado, criado)));
            when(planoSemanalRepository.save(any())).thenReturn(plano);

            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

            assertThat(plano.getTreinosPlanejados())
                    .noneMatch(br.com.menthoros.backend.entity.TreinoPlanejado::isRevisaoPendente);
        }

        @Test
        @DisplayName("grava AUTO_CONFIANCA_ALTA quando chamado pelo auto-approve")
        void gravaOrigemAutoConfiancaAlta() {
            PlanoSemanal planoNovo = planoComStatus(null); // plano recem-criado, sem reviewStatus ainda
            planoNovo.setAtleta(Atleta.builder().id(atletaId).build());
            when(planoSemanalRepository.save(any())).thenReturn(planoNovo);

            PlanoSemanal resultado = service.aprovarTransicao(planoNovo, tenantId, OrigemAprovacao.AUTO_CONFIANCA_ALTA);

            assertThat(resultado.getReviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
            assertThat(resultado.getOrigemAprovacao()).isEqualTo(OrigemAprovacao.AUTO_CONFIANCA_ALTA);
        }

        @Test
        @DisplayName("nao valida transicao — chamador e responsavel (usado pelo auto-approve em plano novo)")
        void naoValidaTransicaoDeOrigem() {
            PlanoSemanal planoNovo = planoComStatus(null); // plano recem-criado, sem reviewStatus ainda
            planoNovo.setAtleta(Atleta.builder().id(atletaId).build());
            when(planoSemanalRepository.save(any())).thenReturn(planoNovo);

            PlanoSemanal resultado = service.aprovarTransicao(planoNovo, tenantId, OrigemAprovacao.AUTO_CONFIANCA_ALTA);

            assertThat(resultado.getReviewStatus()).isEqualTo(PlanoReviewStatus.APROVADO);
        }

        @Test
        @DisplayName("delta da temporada: alvo 400, aprovado 360 registra 10 com origem=COACH, direcao=ABAIXO")
        void deltaAbaixoDoAlvo() {
            PlanoSemanal plano = planoDaTemporada(400.0, 200, 160);

            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

            var resumo = meterRegistry.find("season-plan.approved.deviation.abs.pct")
                    .tag("origem", "COACH").tag("direcao", "ABAIXO").summary();
            assertThat(resumo).isNotNull();
            assertThat(resumo.count()).isEqualTo(1);
            assertThat(resumo.totalAmount()).isEqualTo(10.0);
        }

        @Test
        @DisplayName("delta da temporada: acima do alvo e auto-aprovado registra origem=AUTO_CONFIANCA_ALTA, direcao=ACIMA")
        void deltaAcimaAutoAprovado() {
            PlanoSemanal plano = planoDaTemporada(400.0, 300, 140);

            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.AUTO_CONFIANCA_ALTA);

            var resumo = meterRegistry.find("season-plan.approved.deviation.abs.pct")
                    .tag("origem", "AUTO_CONFIANCA_ALTA").tag("direcao", "ACIMA").summary();
            assertThat(resumo.totalAmount()).isEqualTo(10.0);
        }

        @Test
        @DisplayName("delta da temporada: zero registra direcao=NO_ALVO; treino sem TSS conta 0")
        void deltaNoAlvo() {
            PlanoSemanal plano = planoDaTemporada(400.0, 400, null);

            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

            var resumo = meterRegistry.find("season-plan.approved.deviation.abs.pct").tag("direcao", "NO_ALVO").summary();
            assertThat(resumo.count()).isEqualTo(1);
            assertThat(resumo.totalAmount()).isZero();
        }

        @Test
        @DisplayName("reaprovação (plano reaberto) não registra o delta de novo")
        void reaprovacaoNaoContaDuasVezes() {
            PlanoSemanal plano = planoDaTemporada(400.0, 360);

            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);
            plano.setReviewStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            service.aprovarTransicao(plano, tenantId, OrigemAprovacao.COACH);

            assertThat(meterRegistry.find("season-plan.approved.deviation.abs.pct").summary().count()).isEqualTo(1);
        }

        @Test
        @DisplayName("sem semana da temporada, ou alvo nulo/zero, não registra o delta")
        void semSemanaNaoRegistra() {
            PlanoSemanal semSemana = planoAguardando();
            semSemana.setAtleta(Atleta.builder().id(atletaId).build());
            when(planoSemanalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            service.aprovarTransicao(semSemana, tenantId, OrigemAprovacao.COACH);

            service.aprovarTransicao(planoDaTemporada(0.0, 100), tenantId, OrigemAprovacao.COACH);
            service.aprovarTransicao(planoDaTemporada(null, 100), tenantId, OrigemAprovacao.COACH);

            assertThat(meterRegistry.find("season-plan.approved.deviation.abs.pct").summaries()).isEmpty();
        }

        private PlanoSemanal planoDaTemporada(Double targetTss, Integer... tss) {
            UUID seasonWeekId = UUID.randomUUID();
            br.com.menthoros.backend.entity.SeasonWeek semana = new br.com.menthoros.backend.entity.SeasonWeek();
            semana.setTargetTss(targetTss);
            when(seasonWeekRepository.findByIdAndTenantId(seasonWeekId, tenantId)).thenReturn(java.util.Optional.of(semana));

            PlanoSemanal plano = planoAguardando();
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            plano.setSeasonWeekId(seasonWeekId);
            List<TreinoPlanejado> treinos = new java.util.ArrayList<>();
            for (Integer t : tss) {
                TreinoPlanejado treino = new TreinoPlanejado();
                treino.setTssPlanejado(t);
                treinos.add(treino);
            }
            plano.setTreinosPlanejados(treinos);
            when(planoSemanalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            return plano;
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando plano é nulo")
        void lancaExcecaoParaPlanoNulo() {
            assertThatThrownBy(() -> service.aprovarTransicao(null, tenantId, OrigemAprovacao.COACH))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(planoSemanalRepository, eventPublisher);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando tenantId é nulo")
        void lancaExcecaoParaTenantIdNulo() {
            PlanoSemanal plano = planoAguardando();
            assertThatThrownBy(() -> service.aprovarTransicao(plano, null, OrigemAprovacao.COACH))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(planoSemanalRepository, eventPublisher);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando origem é nula")
        void lancaExcecaoParaOrigemNula() {
            PlanoSemanal plano = planoAguardando();
            assertThatThrownBy(() -> service.aprovarTransicao(plano, tenantId, null))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(planoSemanalRepository, eventPublisher);
        }
    }

    // =========================================================================
    // rejeitarPlano
    // =========================================================================

    @Nested
    @DisplayName("rejeitarPlano")
    class RejeitarPlano {

        @Test
        @DisplayName("happy path: AGUARDANDO_REVISAO → REJEITADO; reviewComment persistido")
        void rejeitaPlanoPendente() {
            PlanoSemanal plano = planoAguardando();
            String motivo = "Volume excessivo para a fase atual";
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.REJEITADO);

            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId))
                    .thenReturn(Optional.of(plano));
            when(planoSemanalRepository.save(any())).thenReturn(plano);
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            PlanoSemanalOutputDto resultado = service.rejeitarPlano(planoId, tenantId, motivo);

            assertThat(resultado).isEqualTo(dto);

            ArgumentCaptor<PlanoSemanal> captor = ArgumentCaptor.forClass(PlanoSemanal.class);
            verify(planoSemanalRepository).save(captor.capture());
            assertThat(captor.getValue().getReviewStatus()).isEqualTo(PlanoReviewStatus.REJEITADO);
            assertThat(captor.getValue().getReviewComment()).isEqualTo(motivo);
        }

        @Test
        @DisplayName("lança DomainNotFoundException quando plano não existe no tenant (cross-tenant)")
        void lancaNotFoundParaCrossTenant() {
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.rejeitarPlano(planoId, tenantId, "motivo"))
                    .isInstanceOf(DomainNotFoundException.class);

            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança DomainRuleViolationException quando plano já está REJEITADO")
        void lancaRuleViolationQuandoJaRejeitado() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.REJEITADO);
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId))
                    .thenReturn(Optional.of(plano));

            assertThatThrownBy(() -> service.rejeitarPlano(planoId, tenantId, "motivo"))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Rejeitado");

            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança DomainRuleViolationException quando plano está APROVADO")
        void lancaRuleViolationQuandoAprovado() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.APROVADO);
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId))
                    .thenReturn(Optional.of(plano));

            assertThatThrownBy(() -> service.rejeitarPlano(planoId, tenantId, "motivo"))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("Aprovado");

            verify(planoSemanalRepository, never()).save(any());
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando motivo é nulo")
        void lancaExcecaoParaMotivoNulo() {
            assertThatThrownBy(() -> service.rejeitarPlano(planoId, tenantId, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Motivo");
            verifyNoInteractions(planoSemanalRepository);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando motivo está em branco")
        void lancaExcecaoParaMotivoEmBranco() {
            assertThatThrownBy(() -> service.rejeitarPlano(planoId, tenantId, "   "))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Motivo");
            verifyNoInteractions(planoSemanalRepository);
        }
    }

    // =========================================================================
    // listarPlanosPorStatus
    // =========================================================================

    @Nested
    @DisplayName("listarPlanosPorStatus")
    class ListarPlanosPorStatus {

        @Test
        @DisplayName("retorna planos APROVADOS do tenant")
        void retornaAprovados() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.APROVADO);
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.APROVADO);

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.APROVADO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.APROVADO);

            assertThat(resultado).containsExactly(dto);
            verify(planoSemanalRepository)
                    .findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                            eq(tenantId), eq(PlanoReviewStatus.APROVADO), any(LocalDate.class));
        }

        @Test
        @DisplayName("retorna planos REJEITADOS do tenant")
        void retornaRejeitados() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.REJEITADO);
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.REJEITADO);

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.REJEITADO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.REJEITADO);

            assertThat(resultado).containsExactly(dto);
        }

        @Test
        @DisplayName("retorna lista vazia quando não há planos com o status")
        void retornaVazioSemPlanos() {
            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.APROVADO), any(LocalDate.class)))
                    .thenReturn(List.of());

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.APROVADO);

            assertThat(resultado).isEmpty();
            verifyNoMoreInteractions(planoSemanalMapper);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando tenantId é nulo")
        void lancaExcecaoParaTenantIdNulo() {
            assertThatThrownBy(() -> service.listarPlanosPorStatus(null, PlanoReviewStatus.APROVADO))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("tenantId");
            verifyNoInteractions(planoSemanalRepository);
        }

        @Test
        @DisplayName("lança IllegalArgumentException quando reviewStatus é nulo")
        void lancaExcecaoParaStatusNulo() {
            assertThatThrownBy(() -> service.listarPlanosPorStatus(tenantId, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("reviewStatus");
            verifyNoInteractions(planoSemanalRepository);
        }

        @Test
        @DisplayName("enriquece o DTO com confidenceTier do baseline de onboarding do atleta (Cenario B/C)")
        void enriqueceComConfidenceTierQuandoAtletaTemSnapshot() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.AGUARDANDO_REVISAO);
            AthleteBaselineState snapshot = new AthleteBaselineState();
            snapshot.setConfidenceTier("B");

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.AGUARDANDO_REVISAO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.of(snapshot));

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.AGUARDANDO_REVISAO);

            assertThat(resultado).hasSize(1);
            assertThat(resultado.get(0).confidenceTier()).isEqualTo(ConfidenceTier.B);
        }

        @Test
        @DisplayName("confidenceTier fica nulo quando o atleta ainda não tem AthleteBaselineState")
        void confidenceTierNuloSemSnapshot() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
            plano.setAtleta(Atleta.builder().id(atletaId).build());
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.AGUARDANDO_REVISAO);

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.AGUARDANDO_REVISAO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);
            when(athleteBaselineStateRepository.findByAtletaIdAndTenantId(atletaId, tenantId))
                    .thenReturn(Optional.empty());

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.AGUARDANDO_REVISAO);

            assertThat(resultado.get(0).confidenceTier()).isNull();
        }

        @Test
        @DisplayName("confidenceTier fica nulo quando o plano não tem atleta carregado")
        void confidenceTierNuloSemAtletaCarregado() {
            PlanoSemanal plano = planoComStatus(PlanoReviewStatus.AGUARDANDO_REVISAO); // sem setAtleta
            PlanoSemanalOutputDto dto = outputDto(PlanoReviewStatus.AGUARDANDO_REVISAO);

            when(planoSemanalRepository.findByAssessoriaIdAndReviewStatusOrderBySemanaInicioAsc(
                    eq(tenantId), eq(PlanoReviewStatus.AGUARDANDO_REVISAO), any(LocalDate.class)))
                    .thenReturn(List.of(plano));
            when(planoSemanalMapper.toOutputDtoSafe(plano)).thenReturn(dto);

            List<PlanoSemanalOutputDto> resultado = service.listarPlanosPorStatus(tenantId, PlanoReviewStatus.AGUARDANDO_REVISAO);

            assertThat(resultado.get(0).confidenceTier()).isNull();
            verifyNoInteractions(athleteBaselineStateRepository);
        }
    }

    // =========================================================================
    // reenviarSincronizacao
    // =========================================================================

    @Nested
    @DisplayName("reenviarSincronizacao")
    class ReenviarSincronizacao {

        @Test
        @DisplayName("reinicia os treinos em erro, publica o evento e devolve a contagem (CA1)")
        void reiniciaTreinosEmErroEPublica() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            List<TreinoPlanejado> treinos = List.of(
                    treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE),
                    treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE));
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId)).thenReturn(treinos);

            stubCanalConectado();
            int reenviados = service.reenviarSincronizacao(planoId, tenantId);

            assertThat(reenviados).isEqualTo(2);
            assertThat(treinos).allSatisfy(t -> {
                assertThat(t.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.AGUARDANDO_RETRY);
                assertThat(t.getTentativasSincronizacao()).isZero();
            });
            verify(treinoPlanejadoRepository).saveAll(treinos);
            ArgumentCaptor<PlanoAprovadoEvent> captor = ArgumentCaptor.forClass(PlanoAprovadoEvent.class);
            verify(eventPublisher).publishEvent(captor.capture());
            assertThat(captor.getValue()).isEqualTo(new PlanoAprovadoEvent(planoId, atletaId, tenantId));
        }

        @Test
        @DisplayName("só reinicia os treinos em erro e não toca os sincronizados (CA2)")
        void soReiniciaOsEmErro() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            TreinoPlanejado sincronizado = treinoComStatus(StatusSincronizacao.SINCRONIZADO);
            sincronizado.setExternalId("123");
            TreinoPlanejado emErro = treinoComStatus(StatusSincronizacao.ERRO_AUTENTICACAO);
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(sincronizado, emErro));

            stubCanalConectado();
            int reenviados = service.reenviarSincronizacao(planoId, tenantId);

            assertThat(reenviados).isEqualTo(1);
            assertThat(sincronizado.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.SINCRONIZADO);
            assertThat(sincronizado.getTentativasSincronizacao()).isEqualTo(5);
            assertThat(sincronizado.getExternalId()).isEqualTo("123");
            verify(treinoPlanejadoRepository).saveAll(List.of(emErro));
        }

        @Test
        @DisplayName("sem treino em erro não publica evento nem grava (CA5)")
        void semTreinoEmErroNaoPublica() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(treinoComStatus(StatusSincronizacao.SINCRONIZADO)));

            int reenviados = service.reenviarSincronizacao(planoId, tenantId);

            assertThat(reenviados).isZero();
            verify(treinoPlanejadoRepository, never()).saveAll(any());
            verifyNoInteractions(eventPublisher);
        }

        @ParameterizedTest
        @EnumSource(value = PlanoReviewStatus.class, names = "APROVADO", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("plano fora de APROVADO lança DomainRuleViolationException (CA3)")
        void planoNaoAprovadoRejeita(PlanoReviewStatus status) {
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId))
                    .thenReturn(Optional.of(planoComStatus(status)));

            assertThatThrownBy(() -> service.reenviarSincronizacao(planoId, tenantId))
                    .isInstanceOf(DomainRuleViolationException.class);
            verifyNoInteractions(treinoPlanejadoRepository, eventPublisher);
        }

        @Test
        @DisplayName("plano inexistente no tenant lança DomainNotFoundException")
        void planoInexistente() {
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.reenviarSincronizacao(planoId, tenantId))
                    .isInstanceOf(DomainNotFoundException.class);
            verifyNoInteractions(treinoPlanejadoRepository, eventPublisher);
        }

        @Test
        @DisplayName("push em andamento lança DomainConflictException sem reiniciar nada (CA11)")
        void pushEmAndamentoConflita() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            TreinoPlanejado emErro = treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE);
            TreinoPlanejado sincronizando = treinoComStatus(StatusSincronizacao.SINCRONIZANDO);
            sincronizando.setUltimaTentativaSincronizacao(LocalDateTime.now().minusMinutes(1));
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(emErro, sincronizando));

            assertThatThrownBy(() -> service.reenviarSincronizacao(planoId, tenantId))
                    .isInstanceOf(DomainConflictException.class);
            assertThat(emErro.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.ERRO_PERMANENTE);
            verify(treinoPlanejadoRepository, never()).saveAll(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("atleta sem canal conectado lança DomainRuleViolationException sem reiniciar (CA10)")
        void semCanalRejeita() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            TreinoPlanejado emErro = treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE);
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(emErro));
            when(garminConnectionService.conexaoDeCanal(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.reenviarSincronizacao(planoId, tenantId))
                    .isInstanceOf(DomainRuleViolationException.class)
                    .hasMessageContaining("canal");
            assertThat(emErro.getStatusSincronizacao()).isEqualTo(StatusSincronizacao.ERRO_PERMANENTE);
            verify(treinoPlanejadoRepository, never()).saveAll(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("AGUARDANDO_RETRY parado há 30 min ou mais não bloqueia o reenvio")
        void aguardandoRetryParadoNaoBloqueia() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            TreinoPlanejado parado = treinoComStatus(StatusSincronizacao.AGUARDANDO_RETRY);
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(parado, treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE)));
            stubCanalConectado();

            int reenviados = service.reenviarSincronizacao(planoId, tenantId);

            assertThat(reenviados).isEqualTo(1);
        }

        @Test
        @DisplayName("SINCRONIZANDO preso há mais de 10 min não bloqueia o reenvio")
        void sincronizandoPresoNaoBloqueia() {
            PlanoSemanal plano = planoAprovadoComAtleta();
            TreinoPlanejado preso = treinoComStatus(StatusSincronizacao.SINCRONIZANDO);
            preso.setUltimaTentativaSincronizacao(LocalDateTime.now().minusMinutes(30));
            when(planoSemanalRepository.findByIdAndTenantId(planoId, tenantId)).thenReturn(Optional.of(plano));
            when(treinoPlanejadoRepository.findAllByPlanoSemanalIdAndTenantId(planoId, tenantId))
                    .thenReturn(List.of(preso, treinoComStatus(StatusSincronizacao.ERRO_PERMANENTE)));

            stubCanalConectado();
            int reenviados = service.reenviarSincronizacao(planoId, tenantId);

            assertThat(reenviados).isEqualTo(1);
            verify(eventPublisher).publishEvent(any(PlanoAprovadoEvent.class));
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private PlanoSemanal planoAprovadoComAtleta() {
        PlanoSemanal plano = planoComStatus(PlanoReviewStatus.APROVADO);
        plano.setAtleta(Atleta.builder().id(atletaId).build());
        return plano;
    }

    private void stubCanalConectado() {
        when(garminConnectionService.conexaoDeCanal(atletaId, tenantId))
                .thenReturn(Optional.of(new br.com.menthoros.backend.entity.IntegracaoExterna()));
    }

    private TreinoPlanejado treinoComStatus(StatusSincronizacao status) {
        TreinoPlanejado treino = new TreinoPlanejado();
        treino.setStatusSincronizacao(status);
        treino.setTentativasSincronizacao(5);
        treino.setUltimaTentativaSincronizacao(LocalDateTime.now().minusHours(1));
        return treino;
    }

    private PlanoSemanal planoAguardando() {
        return planoComStatus(PlanoReviewStatus.AGUARDANDO_REVISAO);
    }

    private PlanoSemanal planoComStatus(PlanoReviewStatus reviewStatus) {
        return PlanoSemanal.builder()
                .id(planoId)
                .status(PlanoStatus.PLANEJADO)
                .reviewStatus(reviewStatus)
                .semanaInicio(LocalDate.now())
                .semanaFim(LocalDate.now().plusDays(6))
                .build();
    }

    private PlanoSemanalOutputDto outputDto(PlanoReviewStatus reviewStatus) {
        return new PlanoSemanalOutputDto(
                planoId.toString(), LocalDate.now(), LocalDate.now().plusDays(6),
                40.0, 0.0, 40.0, null, null, PlanoStatus.PLANEJADO,
                null, "Semana base", List.of(), reviewStatus, null, null, "Ana Silva", null, null, null, null, null, null, java.util.List.of(), null, false, null, null);
    }
}
