package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.dto.output.Aderencia4SemanasDto;
import br.com.menthoros.backend.dto.output.AderenciasSemanalDto;
import br.com.menthoros.backend.dto.output.AtletaHomeDto;
import br.com.menthoros.backend.dto.output.PmcPontoDto;
import br.com.menthoros.backend.dto.output.ReadinessDto;
import br.com.menthoros.backend.dto.output.RecordeDto;
import br.com.menthoros.backend.dto.output.ZonaDistribuicaoDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.CheckinProntidao;
import br.com.menthoros.backend.entity.EtapaRealizada;
import br.com.menthoros.backend.entity.FaixaZonaManual;
import br.com.menthoros.backend.entity.MetricasDiarias;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import org.mapstruct.factory.Mappers;
import br.com.menthoros.backend.mapper.EtapaMapper;
import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ModoZonas;
import br.com.menthoros.backend.enums.NivelProntidao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.CheckinProntidaoRepository;
import br.com.menthoros.backend.repository.MetricasDiariasRepository;
import br.com.menthoros.backend.repository.PlanoMetadadosRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.repository.projection.DistanciaDiaProjection;
import br.com.menthoros.backend.services.helper.AtletaHojeResolver;
import br.com.menthoros.backend.services.helper.ZonaTreinoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AtletaProgressServiceImpl")
class AtletaProgressServiceImplTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 6, 17);

    @Mock private AtletaRepository atletaRepository;
    @Mock private MetricasDiariasRepository metricasDiariasRepository;
    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;
    @Mock private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock private PlanoMetadadosRepository planoMetadadosRepository;
    @Mock private ZonaTreinoService zonaTreinoService;
    @Mock private br.com.menthoros.backend.security.AuthenticatedAtletaResolver atletaResolver;
    @Mock private CheckinProntidaoRepository checkinProntidaoRepository;
    @Mock private AdherenceCalculator adherenceCalculator;

    private AtletaProgressServiceImpl service;

    private UUID tenantId;
    private UUID atletaId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        atletaId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
        atleta = Atleta.builder().id(atletaId).nome("Teste").build();
        Clock clock = Clock.fixed(Instant.parse("2026-06-17T12:00:00Z"), ZoneOffset.UTC);
        service = new AtletaProgressServiceImpl(
                atletaRepository, metricasDiariasRepository, treinoRealizadoRepository,
                treinoPlanejadoRepository, planoMetadadosRepository, zonaTreinoService, atletaResolver,
                checkinProntidaoRepository, Mappers.getMapper(EtapaMapper.class), clock,
                new AtletaHojeResolver(clock), adherenceCalculator);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** Stub do gate de tenant — chamado pelos métodos que validam o atleta. */
    private void atletaExisteNoTenant() {
        when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
    }

    @Nested
    @DisplayName("getHistoricoPmc")
    class GetHistoricoPmc {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("mapeia a série PMC do intervalo")
        void mapeiaSerie() {
            when(metricasDiariasRepository.findByAtletaIdAndDataBetweenOrderByDataAsc(eq(atletaId), any(), any()))
                    .thenReturn(List.of(
                            metrica(LocalDate.of(2026, 6, 1), 50.0, 60.0, -10.0, 80),
                            metrica(LocalDate.of(2026, 6, 2), 51.0, 58.0, -7.0, 0)));

            List<PmcPontoDto> serie = service.getHistoricoPmc(atletaId, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 2));

            assertThat(serie).hasSize(2);
            assertThat(serie.get(0)).isEqualTo(new PmcPontoDto(LocalDate.of(2026, 6, 1), 50.0, 60.0, -10.0, 80, "ACUMULANDO_FADIGA"));
            // statusForma resolvido pelo backend a partir do TSB (tsb=-10 → ACUMULANDO_FADIGA; tsb=-7 → FATIGADO)
            assertThat(serie).extracting(PmcPontoDto::statusForma)
                    .containsExactly("ACUMULANDO_FADIGA", "FATIGADO");
        }

        @Test
        @DisplayName("default = últimos 90 dias quando from/to ausentes")
        void defaultNoventaDias() {
            when(metricasDiariasRepository.findByAtletaIdAndDataBetweenOrderByDataAsc(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            service.getHistoricoPmc(atletaId, null, null);

            ArgumentCaptor<LocalDate> fromCap = ArgumentCaptor.forClass(LocalDate.class);
            ArgumentCaptor<LocalDate> toCap = ArgumentCaptor.forClass(LocalDate.class);
            verify(metricasDiariasRepository).findByAtletaIdAndDataBetweenOrderByDataAsc(eq(atletaId), fromCap.capture(), toCap.capture());
            assertThat(toCap.getValue()).isEqualTo(HOJE);
            assertThat(fromCap.getValue()).isEqualTo(HOJE.minusDays(90));
        }

        @Test
        @DisplayName("sem dados retorna lista vazia")
        void semDadosVazio() {
            when(metricasDiariasRepository.findByAtletaIdAndDataBetweenOrderByDataAsc(eq(atletaId), any(), any()))
                    .thenReturn(List.of());
            assertThat(service.getHistoricoPmc(atletaId, null, null)).isEmpty();
        }

        @Test
        @DisplayName("from depois de to lança DomainRuleViolationException")
        void fromDepoisDeTo() {
            assertThatThrownBy(() -> service.getHistoricoPmc(atletaId, LocalDate.of(2026, 6, 10), LocalDate.of(2026, 6, 1)))
                    .isInstanceOf(DomainRuleViolationException.class);
        }

        @Test
        @DisplayName("atleta de outro tenant → not found")
        void crossTenantNotFound() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getHistoricoPmc(atletaId, null, null))
                    .isInstanceOf(DomainNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("getDistribuicaoZonas")
    class GetDistribuicaoZonas {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("soma das zonas = duração total")
        void somaIgualTotal() {
            TreinoRealizado treino = new TreinoRealizado();
            treino.setEtapasRealizadas(List.of(etapa(140, 600), etapa(170, 300)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treino));
            when(zonaTreinoService.identificarZonaFC(140, atleta)).thenReturn(2);
            when(zonaTreinoService.identificarZonaFC(170, atleta)).thenReturn(4);

            ZonaDistribuicaoDto z = service.getDistribuicaoZonas(atletaId, null, null);

            assertThat(z.z2()).isEqualTo(600);
            assertThat(z.z4()).isEqualTo(300);
            assertThat(z.z1() + z.z2() + z.z3() + z.z4() + z.z5()).isEqualTo(z.duracaoTotalSegundos());
            assertThat(z.duracaoTotalSegundos()).isEqualTo(900);
        }

        @Test
        @DisplayName("período sem treinos → zeros")
        void semTreinosZeros() {
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());
            ZonaDistribuicaoDto z = service.getDistribuicaoZonas(atletaId, null, null);
            assertThat(z.duracaoTotalSegundos()).isZero();
        }

        @Test
        @DisplayName("etapa sem FC é ignorada")
        void etapaSemFcIgnorada() {
            TreinoRealizado treino = new TreinoRealizado();
            treino.setEtapasRealizadas(List.of(etapa(null, 600), etapa(150, 300)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treino));
            when(zonaTreinoService.identificarZonaFC(150, atleta)).thenReturn(3);

            ZonaDistribuicaoDto z = service.getDistribuicaoZonas(atletaId, null, null);

            assertThat(z.z3()).isEqualTo(300);
            assertThat(z.duracaoTotalSegundos()).isEqualTo(300);
        }

        @Test
        @DisplayName("atleta de outro tenant → not found")
        void crossTenantNotFound() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getDistribuicaoZonas(atletaId, null, null))
                    .isInstanceOf(DomainNotFoundException.class);
        }

        @Test
        @DisplayName("FC máxima medida e limiar ausente → zona estimada, classificada sobre 0,85 × FC máxima")
        void limiarAusenteComFcMaximaEstimada() {
            atleta.setFcMaxima(200);
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoCom(etapa(165, 600))));

            ZonaDistribuicaoDto z = servicoComZonasReais().getDistribuicaoZonas(atletaId, null, null);

            // limiar estimado = 170: 165 cai na Z4 (94%..100%); sobre a FC máxima (200) cairia abaixo da Z1
            assertThat(z.z4()).isEqualTo(600);
            assertThat(z.zonesEstimated()).isTrue();
        }

        @Test
        @DisplayName("limiar medido e FC máxima ausente → zona medida, classificada sobre o limiar")
        void limiarMedidoSemFcMaxima() {
            atleta.setFcLimiar(170);
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoCom(etapa(165, 600))));

            ZonaDistribuicaoDto z = servicoComZonasReais().getDistribuicaoZonas(atletaId, null, null);

            assertThat(z.z4()).isEqualTo(600);
            assertThat(z.zonesEstimated()).isFalse();
        }

        @Test
        @DisplayName("modo MANUAL com limiar ausente → medida, classificada pelas faixas do treinador")
        void modoManualContaComoMedido() {
            atleta.setModoZonasFc(ModoZonas.MANUAL);
            atleta.setZonasManuaisFc(List.of(new FaixaZonaManual(1, 100, 120), new FaixaZonaManual(2, 121, 140),
                    new FaixaZonaManual(3, 141, 160), new FaixaZonaManual(4, 161, 175),
                    new FaixaZonaManual(5, 176, 200)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoCom(etapa(150, 600))));

            ZonaDistribuicaoDto z = servicoComZonasReais().getDistribuicaoZonas(atletaId, null, null);

            assertThat(z.z3()).isEqualTo(600);
            assertThat(z.zonesEstimated()).isFalse();
        }

        @Test
        @DisplayName("limiar e FC máxima ausentes → zona estimada sobre o padrão conservador")
        void limiarEFcMaximaAusentes() {
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoCom(etapa(150, 600))));

            ZonaDistribuicaoDto z = servicoComZonasReais().getDistribuicaoZonas(atletaId, null, null);

            // FC máxima padrão 180 → limiar estimado 153: 150 cai na Z4 (143,8..153)
            assertThat(z.z4()).isEqualTo(600);
            assertThat(z.zonesEstimated()).isTrue();
        }

        @Test
        @DisplayName("período sem treinos ainda informa se a zona é estimada")
        void semTreinosInformaEstimada() {
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            ZonaDistribuicaoDto z = service.getDistribuicaoZonas(atletaId, null, null);

            assertThat(z.duracaoTotalSegundos()).isZero();
            assertThat(z.zonesEstimated()).isTrue();
        }
    }

    @Nested
    @DisplayName("getRecordes")
    class GetRecordes {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("retorna o melhor tempo por distância (banda 10k)")
        void melhorTempoPorDistancia() {
            TreinoRealizado lento = treinoDist("10.0", Duration.ofMinutes(50), LocalDate.of(2026, 5, 1));
            TreinoRealizado rapido = treinoDist("10.1", Duration.ofMinutes(45), LocalDate.of(2026, 5, 8));
            TreinoRealizado foraDaBanda = treinoDist("15.0", Duration.ofMinutes(40), LocalDate.of(2026, 5, 9));
            when(treinoRealizadoRepository.findByAtletaIdOrderByDataTreinoDesc(atletaId))
                    .thenReturn(List.of(lento, rapido, foraDaBanda));

            List<RecordeDto> recordes = service.getRecordes(atletaId);

            assertThat(recordes).extracting(RecordeDto::distancia).containsExactly("10k");
            RecordeDto rec10k = recordes.get(0);
            assertThat(rec10k.tempoSegundos()).isEqualTo(45 * 60);
            assertThat(rec10k.treinoRealizadoId()).isEqualTo(rapido.getId());
        }

        @Test
        @DisplayName("sem treinos → lista vazia")
        void semTreinosVazio() {
            when(treinoRealizadoRepository.findByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(List.of());
            assertThat(service.getRecordes(atletaId)).isEmpty();
        }
    }

    @Nested
    @DisplayName("getReadinessAtual")
    class GetReadinessAtual {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
            when(checkinProntidaoRepository.findByAtletaIdAndData(atletaId, HOJE, tenantId))
                    .thenReturn(Optional.empty());
        }

        @Test
        @DisplayName("com check-in de hoje: usa readinessScore/nivelProntidao persistidos, sem recalcular")
        void comCheckinDeHoje() {
            when(checkinProntidaoRepository.findByAtletaIdAndData(atletaId, HOJE, tenantId))
                    .thenReturn(Optional.of(checkin(HOJE, new BigDecimal("0.82"), NivelProntidao.PRONTO)));
            stubReadiness(10.0, 6); // fatores objetivos continuam populados no DTO mesmo com check-in

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.score()).isEqualTo(82); // do check-in (0.82 * 100), não 75 (fórmula objetiva)
            assertThat(r.classificacao()).isEqualTo("PRONTO"); // nivelProntidao do check-in, não "BOM"
            assertThat(r.nota()).contains("check-in de hoje");
            assertThat(r.fatores().tsbProntidao()).isEqualTo(10.0); // fatores objetivos preservados como contexto
        }

        @ParameterizedTest(name = "readinessScore={0} → score={1}")
        @DisplayName("com check-in de hoje: score respeita os limites 0 e 100 (BVA)")
        @CsvSource({ "0.00, 0", "1.00, 100", "0.995, 100", "0.004, 0" })
        void comCheckinDeHojeScoreNosLimites(String readinessScore, int scoreEsperado) {
            when(checkinProntidaoRepository.findByAtletaIdAndData(atletaId, HOJE, tenantId))
                    .thenReturn(Optional.of(checkin(HOJE, new BigDecimal(readinessScore), NivelProntidao.PRONTO)));
            stubReadiness(10.0, 6);

            assertThat(service.getReadinessAtual(atletaId).score()).isEqualTo(scoreEsperado);
        }

        @ParameterizedTest(name = "nivelProntidao={0}")
        @DisplayName("com check-in de hoje: classificacao repassa cada valor do enum NivelProntidao")
        @EnumSource(NivelProntidao.class)
        void comCheckinDeHojeClassificacaoPorEnum(NivelProntidao nivel) {
            when(checkinProntidaoRepository.findByAtletaIdAndData(atletaId, HOJE, tenantId))
                    .thenReturn(Optional.of(checkin(HOJE, new BigDecimal("0.82"), nivel)));
            stubReadiness(10.0, 6);

            assertThat(service.getReadinessAtual(atletaId).classificacao()).isEqualTo(nivel.name());
        }

        @Test
        @DisplayName("check-in de outro dia (não hoje) é ignorado — mantém fallback objetivo")
        void checkinDeOutroDiaNaoConta() {
            when(checkinProntidaoRepository.findByAtletaIdAndData(atletaId, HOJE, tenantId))
                    .thenReturn(Optional.empty()); // repository já filtra por data — outro dia não retorna aqui
            stubReadiness(10.0, 6);

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.score()).isEqualTo(75); // fallback objetivo, não o do check-in de outro dia
            assertThat(r.nota()).contains("faça seu check-in de hoje");
        }

        @Test
        @DisplayName("sem check-in de hoje e sem sinais objetivos: nota não nega mais a existência do check-in")
        void semCheckinESemSinaisNotaAjustada() {
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.empty());

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.nota()).contains("sem check-in subjetivo hoje");
        }

        @Test
        @DisplayName("compõe score a partir do TSB de prontidão (BOM)")
        void scoreComSinais() {
            stubReadiness(10.0, 6);
            ReadinessDto r = service.getReadinessAtual(atletaId);
            assertThat(r.score()).isEqualTo(75); // 60 + 1.5*10
            assertThat(r.classificacao()).isEqualTo("BOM");
            assertThat(r.fatores().tsbProntidao()).isEqualTo(10.0);
            assertThat(r.fatores().ultimoRpe()).isEqualTo(6);
        }

        @Test
        @DisplayName("RPE no limiar (==8) reduz o score")
        void rpeLimiarReduz() {
            stubReadiness(10.0, 8);
            assertThat(service.getReadinessAtual(atletaId).score()).isEqualTo(70); // 75 - 5
        }

        @Test
        @DisplayName("RPE alto (>8) reduz o score")
        void rpeAltoReduz() {
            stubReadiness(10.0, 9);
            assertThat(service.getReadinessAtual(atletaId).score()).isEqualTo(70);
        }

        @Test
        @DisplayName("TSB alto → OTIMO")
        void otimo() {
            stubReadiness(14.0, 5);
            assertThat(service.getReadinessAtual(atletaId).classificacao()).isEqualTo("OTIMO"); // 81
        }

        @Test
        @DisplayName("TSB levemente negativo → MODERADO")
        void moderado() {
            stubReadiness(-10.0, 5);
            assertThat(service.getReadinessAtual(atletaId).classificacao()).isEqualTo("MODERADO"); // 45
        }

        @Test
        @DisplayName("TSB muito negativo → BAIXO")
        void baixo() {
            stubReadiness(-20.0, 5);
            assertThat(service.getReadinessAtual(atletaId).classificacao()).isEqualTo("BAIXO"); // 30
        }

        @Test
        @DisplayName("sem sinais → score nulo, sem erro")
        void semSinaisDefault() {
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.empty());

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.score()).isNull();
            assertThat(r.classificacao()).isEqualTo("INDISPONIVEL");
            assertThat(r.nota()).isNotBlank();
        }

        @Test
        @DisplayName("1.12 — vários realizados no mesmo dia: RPE do último registrado com RPE, sem olhar o sem RPE")
        void variosRealizadosNoDiaLeUltimoComRpe() {
            LocalDate ontem = HOJE.minusDays(1);
            TreinoRealizado manha = realizadoDoDia(ontem, 5, ontem.atTime(7, 0));
            TreinoRealizado tarde = realizadoDoDia(ontem, 9, ontem.atTime(18, 0));
            TreinoRealizado noiteSemRpe = realizadoDoDia(ontem, null, ontem.atTime(21, 0));
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.of(meta(10.0, 50.0, 44.0)));
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.of(manha));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(atletaId, ontem, ontem))
                    .thenReturn(List.of(manha, noiteSemRpe, tarde));

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.fatores().ultimoRpe()).isEqualTo(9);
        }

        @Test
        @DisplayName("1.12 — mesmo criadoEm: desempata pelo id, independente da ordem da consulta")
        void desempatePorId() {
            LocalDate ontem = HOJE.minusDays(1);
            TreinoRealizado a = realizadoDoDia(ontem, 4, ontem.atTime(8, 0));
            a.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
            TreinoRealizado b = realizadoDoDia(ontem, 7, ontem.atTime(8, 0));
            b.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.of(a));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(atletaId, ontem, ontem))
                    .thenReturn(List.of(b, a), List.of(a, b));

            Integer primeira = service.getReadinessAtual(atletaId).fatores().ultimoRpe();
            Integer segunda = service.getReadinessAtual(atletaId).fatores().ultimoRpe();

            assertThat(primeira).isEqualTo(7);
            assertThat(segunda).isEqualTo(7);
        }

        @Test
        @DisplayName("1.12 / A9b — último dia sem nenhum RPE → fator ausente (null), sem herdar RPE de dia anterior")
        void ultimoDiaSemRpeFatorAusente() {
            LocalDate ontem = HOJE.minusDays(1);
            TreinoRealizado concluido = realizadoDoDia(ontem, null, ontem.atTime(9, 0));
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.of(meta(10.0, 50.0, 44.0)));
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.of(concluido));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(atletaId, ontem, ontem))
                    .thenReturn(List.of(concluido));

            ReadinessDto r = service.getReadinessAtual(atletaId);

            assertThat(r.fatores().ultimoRpe()).isNull();
            assertThat(r.score()).isEqualTo(75); // sem RPE, nenhum ajuste: o fator falta, não vale zero
        }

        private TreinoRealizado realizadoDoDia(LocalDate data, Integer rpe, java.time.LocalDateTime criadoEm) {
            TreinoRealizado t = new TreinoRealizado();
            t.setId(UUID.randomUUID());
            t.setDataTreino(data);
            t.setPercepcaoEsforco(rpe);
            t.setCriadoEm(criadoEm);
            return t;
        }

        private void stubReadiness(Double tsbProntidao, Integer rpe) {
            when(planoMetadadosRepository.findByAtletaId(atletaId)).thenReturn(Optional.of(meta(tsbProntidao, 50.0, 44.0)));
            TreinoRealizado ultimo = treinoRpe(rpe);
            when(treinoRealizadoRepository.findTopByAtletaIdOrderByDataTreinoDesc(atletaId)).thenReturn(Optional.of(ultimo));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(atletaId, ultimo.getDataTreino(), ultimo.getDataTreino()))
                    .thenReturn(List.of(ultimo));
        }

        private CheckinProntidao checkin(LocalDate data, BigDecimal readinessScore, NivelProntidao nivelProntidao) {
            return CheckinProntidao.builder()
                    .id(UUID.randomUUID())
                    .data(data)
                    .readinessScore(readinessScore)
                    .nivelProntidao(nivelProntidao)
                    .build();
        }
    }

    @Nested
    @DisplayName("getHome")
    class GetHome {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("CA27: lesão ativa expõe temLesao e a descrição")
        void comLesaoAtiva() {
            atleta.setTemLesao(true);
            atleta.setDescricaoLesao("dor no joelho");

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.temLesao()).isTrue();
            assertThat(home.descricaoLesao()).isEqualTo("dor no joelho");
        }

        @Test
        @DisplayName("sem lesão ativa a descrição é omitida, mesmo com texto antigo na entidade")
        void semLesaoOmiteDescricao() {
            atleta.setTemLesao(false);
            atleta.setDescricaoLesao("texto antigo");

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.temLesao()).isFalse();
            assertThat(home.descricaoLesao()).isNull();
        }

        @Test
        @DisplayName("temLesao nulo na entidade conta como sem lesão")
        void temLesaoNulo() {
            atleta.setTemLesao(null);

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.temLesao()).isFalse();
            assertThat(home.descricaoLesao()).isNull();
        }

        @Test
        @DisplayName("inclui próximo treino (janela hoje..+14) e métricas-chave")
        void comProximoTreino() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE.plusDays(1));
            tp.setTipoTreino(TipoTreino.INTERVALADO);
            tp.setDescricao("6x800m");
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId))
                    .thenReturn(Optional.of(metrica(HOJE, 52.0, 44.0, 8.0, 0)));

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.proximoTreino()).isNotNull();
            assertThat(home.proximoTreino().tipoTreino()).isEqualTo("INTERVALADO");
            assertThat(home.metricasChave().ctl()).isEqualTo(52.0);
        }

        @Test
        @DisplayName("expõe etapas (com bloco), duração em minutos inteiros e zona alvo do próximo treino")
        void comEtapasDuracaoEZona() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE);
            tp.setTipoTreino(TipoTreino.INTERVALADO);
            tp.setDescricao("2x(4' forte / 2' leve)");
            tp.setDuracaoMin(Duration.ofMinutes(45));
            tp.setZonaAlvo("Z4");
            tp.setTssPlanejado(70);
            tp.setIntensidadePlanejada(0.95);
            UUID bloco = UUID.randomUUID();
            tp.setEtapas(List.of(
                    EtapaTreino.builder().ordem(1).tipoEtapa("AQUECIMENTO").duracaoMin(10).build(),
                    EtapaTreino.builder().ordem(2).tipoEtapa("ESFORCO").duracaoMin(4).blocoId(bloco).blocoRepeticoes(2).build(),
                    EtapaTreino.builder().ordem(3).tipoEtapa("RECUPERACAO").duracaoMin(2).blocoId(bloco).blocoRepeticoes(2).build(),
                    EtapaTreino.builder().ordem(4).tipoEtapa("ESFORCO").duracaoMin(4).blocoId(bloco).blocoRepeticoes(2).build(),
                    EtapaTreino.builder().ordem(5).tipoEtapa("RECUPERACAO").duracaoMin(2).blocoId(bloco).blocoRepeticoes(2).build()));
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());

            AtletaHomeDto.ProximoTreino proximo = service.getHome(atletaId).proximoTreino();

            assertThat(proximo.duracaoMin()).isEqualTo(45);
            assertThat(proximo.zonaAlvo()).isEqualTo("Z4");
            assertThat(proximo.tssPlanejado()).isEqualTo(70);
            assertThat(proximo.intensidadePlanejada()).isEqualTo(0.95);
            assertThat(proximo.etapas()).hasSize(5);
            assertThat(proximo.etapas().get(1).blocoId()).isEqualTo(bloco);
            assertThat(proximo.etapas().get(1).blocoRepeticoes()).isEqualTo(2);
            assertThat(proximo.etapas().get(0).blocoId()).isNull();
        }

        @Test
        @DisplayName("Duration.ZERO é a sentinela de 'não prescrita' → duracaoMin omitida, não 0")
        void duracaoZeroEhAusencia() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE);
            tp.setTipoTreino(TipoTreino.FACIL);
            tp.setDuracaoMin(Duration.ZERO);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());

            assertThat(service.getHome(atletaId).proximoTreino().duracaoMin()).isNull();
        }

        @Test
        @DisplayName("treino sem etapas nem duração → campos omitidos (null), sem lista vazia inventada")
        void semEtapas() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE);
            tp.setTipoTreino(TipoTreino.FACIL);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());

            AtletaHomeDto.ProximoTreino proximo = service.getHome(atletaId).proximoTreino();

            assertThat(proximo.etapas()).isNull();
            assertThat(proximo.duracaoMin()).isNull();
            assertThat(proximo.zonaAlvo()).isNull();
        }

        @Test
        @DisplayName("sem próximo treino → omite, mantém métricas")
        void semProximoTreino() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any())).thenReturn(List.of());
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId))
                    .thenReturn(Optional.of(metrica(HOJE, 52.0, 44.0, 8.0, 0)));

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.proximoTreino()).isNull();
            assertThat(home.metricasChave().tsb()).isEqualTo(8.0);
        }

        @Test
        @DisplayName("N10: busca só treinos visíveis, de hoje a hoje+14, no tenant corrente")
        void janelaDeTreinosVisiveis() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any()))
                    .thenReturn(List.of());

            service.getHome(atletaId);

            verify(treinoPlanejadoRepository)
                    .findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14));
            verify(treinoPlanejadoRepository, never()).findByAtletaIdAndDataBetween(any(), any(), any());
        }

        @Test
        @DisplayName("'hoje' vem no fuso do atleta: às 23:50 de Manaus o servidor em UTC já virou o dia")
        void hojeNoFusoDoAtleta() {
            // 03:50Z do dia 18 = 23:50 do dia 17 em Manaus (UTC−4); o clock do setUp é UTC
            Clock madrugadaUtc = Clock.fixed(Instant.parse("2026-06-18T03:50:00Z"), ZoneOffset.UTC);
            service = new AtletaProgressServiceImpl(
                    atletaRepository, metricasDiariasRepository, treinoRealizadoRepository,
                    treinoPlanejadoRepository, planoMetadadosRepository, zonaTreinoService, atletaResolver,
                    checkinProntidaoRepository, Mappers.getMapper(EtapaMapper.class), madrugadaUtc,
                    new AtletaHojeResolver(madrugadaUtc), adherenceCalculator);
            atleta.setTimezone("America/Manaus");
            TreinoPlanejado deHoje = new TreinoPlanejado();
            deHoje.setDataTreino(HOJE);
            deHoje.setTipoTreino(TipoTreino.FACIL);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(deHoje));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());

            AtletaHomeDto home = service.getHome(atletaId);

            assertThat(home.hoje()).isEqualTo(HOJE);
            assertThat(home.proximoTreino().data()).isEqualTo(HOJE);
        }

        @Test
        @DisplayName("realizado de hoje entra com origem, RPE e carimbo de feedback; o mais recente vence")
        void comRealizadoHoje() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any())).thenReturn(List.of());
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            TreinoRealizado antigo = realizado(HOJE, FonteDados.MANUAL, 6, LocalDateTime.of(2026, 6, 17, 7, 0));
            TreinoRealizado recente = realizado(HOJE, FonteDados.INTERVALS_ICU, null, LocalDateTime.of(2026, 6, 17, 9, 0));
            recente.setDistanciaKm(new BigDecimal("12.5"));
            recente.setDeviceName("Forerunner 970");
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE))
                    .thenReturn(List.of(antigo, recente));

            AtletaHomeDto.RealizadoHoje hoje = service.getHome(atletaId).realizadoHoje();

            assertThat(hoje.id()).isEqualTo(recente.getId());
            assertThat(hoje.fonteDados()).isEqualTo("INTERVALS_ICU");
            assertThat(hoje.deviceName()).isEqualTo("Forerunner 970");
            assertThat(hoje.tipoTreino()).isEqualTo("FACIL");
            assertThat(hoje.duracaoMin()).isEqualTo(50);
            assertThat(hoje.distanciaKm()).isEqualByComparingTo("12.5");
            assertThat(hoje.percepcaoEsforco()).isNull();
            assertThat(hoje.feedbackRegistradoEm()).isNull();
        }

        @Test
        @DisplayName("realizado com sensações e comentário: atravessam para o hero mostrar o resumo completo (D3)")
        void realizadoComSensacoesEComentario() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any())).thenReturn(List.of());
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            TreinoRealizado tr = realizado(HOJE, FonteDados.MANUAL, 6, LocalDateTime.of(2026, 6, 17, 7, 0));
            tr.setSensacoes(java.util.Set.of(br.com.menthoros.backend.enums.Sensacao.PERNAS_PESADAS));
            tr.setFeedbackAtleta("Difícil no final");
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of(tr));

            AtletaHomeDto.RealizadoHoje hoje = service.getHome(atletaId).realizadoHoje();

            assertThat(hoje.sensacoes()).containsExactly(br.com.menthoros.backend.enums.Sensacao.PERNAS_PESADAS);
            assertThat(hoje.feedbackAtleta()).isEqualTo("Difícil no final");
        }

        @Test
        @DisplayName("sem realizado hoje → realizadoHoje omitido")
        void semRealizadoHoje() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any())).thenReturn(List.of());
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of());

            assertThat(service.getHome(atletaId).realizadoHoje()).isNull();
        }

        @Test
        @DisplayName("realizado com feedback carimbado: o carimbo atravessa (o hero decide 'Como foi?' vs resumo por ele)")
        void realizadoComFeedbackCarimbado() {
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(eq(atletaId), eq(tenantId), any(), any())).thenReturn(List.of());
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            TreinoRealizado tr = realizado(HOJE, FonteDados.MANUAL, 6, LocalDateTime.of(2026, 6, 17, 7, 0));
            tr.setFeedbackRegistradoEm(LocalDateTime.of(2026, 6, 17, 19, 0));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of(tr));

            assertThat(service.getHome(atletaId).realizadoHoje().feedbackRegistradoEm())
                    .isEqualTo(LocalDateTime.of(2026, 6, 17, 19, 0));
        }

        @Test
        @DisplayName("próximo treino pulado: statusTreino e motivoPulo atravessam (D1 PULADO)")
        void proximoTreinoPulado() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE);
            tp.setTipoTreino(TipoTreino.FACIL);
            tp.setStatusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PERDIDO);
            tp.setMotivoPulo(br.com.menthoros.backend.enums.MotivoPulo.DOR);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of());

            AtletaHomeDto.ProximoTreino proximo = service.getHome(atletaId).proximoTreino();

            assertThat(proximo.statusTreino()).isEqualTo("PERDIDO");
            assertThat(proximo.motivoPulo()).isEqualTo("DOR");
        }

        @Test
        @DisplayName("1.12 — PERDIDO declarado sem motivo expõe puladoEm; PERDIDO sem declaração omite")
        void puladoEmSoNoDeclarado() {
            TreinoPlanejado declarado = new TreinoPlanejado();
            declarado.setDataTreino(HOJE);
            declarado.setTipoTreino(TipoTreino.FACIL);
            declarado.setStatusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PERDIDO);
            declarado.setPuladoEm(HOJE.atTime(7, 30));
            TreinoPlanejado semRegistro = new TreinoPlanejado();
            semRegistro.setDataTreino(HOJE);
            semRegistro.setTipoTreino(TipoTreino.FACIL);
            semRegistro.setStatusTreino(br.com.menthoros.backend.enums.TreinoExecucaoStatus.PERDIDO);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(declarado), List.of(semRegistro));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of());

            AtletaHomeDto.ProximoTreino comDeclaracao = service.getHome(atletaId).proximoTreino();
            AtletaHomeDto.ProximoTreino semDeclaracao = service.getHome(atletaId).proximoTreino();

            assertThat(comDeclaracao.puladoEm()).isEqualTo(HOJE.atTime(7, 30));
            assertThat(comDeclaracao.motivoPulo()).isNull();
            assertThat(comDeclaracao.statusTreino()).isEqualTo("PERDIDO");
            assertThat(semDeclaracao.puladoEm()).isNull();
            assertThat(semDeclaracao.statusTreino()).isEqualTo("PERDIDO");
        }

        @Test
        @DisplayName("próximo treino pendente: statusTreino presente, motivoPulo ausente")
        void proximoTreinoPendente() {
            TreinoPlanejado tp = new TreinoPlanejado();
            tp.setDataTreino(HOJE);
            tp.setTipoTreino(TipoTreino.FACIL);
            when(treinoPlanejadoRepository.findVisiveisParaAtletaNoPeriodo(atletaId, tenantId, HOJE, HOJE.plusDays(14)))
                    .thenReturn(List.of(tp));
            when(metricasDiariasRepository.findLatestByAtletaId(atletaId)).thenReturn(Optional.empty());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreino(atletaId, HOJE)).thenReturn(List.of());

            AtletaHomeDto.ProximoTreino proximo = service.getHome(atletaId).proximoTreino();

            assertThat(proximo.statusTreino()).isEqualTo("PENDENTE");
            assertThat(proximo.motivoPulo()).isNull();
        }

        private TreinoRealizado realizado(LocalDate data, FonteDados fonte, Integer rpe, LocalDateTime criadoEm) {
            TreinoRealizado tr = new TreinoRealizado();
            tr.setId(UUID.randomUUID());
            tr.setDataTreino(data);
            tr.setTipoTreino(TipoTreino.FACIL);
            tr.setFonteDados(fonte);
            tr.setDuracaoMin(Duration.ofMinutes(50));
            tr.setPercepcaoEsforco(rpe);
            tr.setCriadoEm(criadoEm);
            return tr;
        }
    }

    @Nested
    @DisplayName("resolverAtletaIdAtual")
    class ResolverAtletaIdAtual {

        @Test
        @DisplayName("delega ao AuthenticatedAtletaResolver")
        void delegaAoResolver() {
            when(atletaResolver.resolverAtletaIdAtual()).thenReturn(atletaId);

            assertThat(service.resolverAtletaIdAtual()).isEqualTo(atletaId);
        }
    }

    @Nested
    @DisplayName("getAderenciaSemanal")
    class GetAderenciaSemanal {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("atleta não existe no tenant → DomainNotFoundException, calculator nunca chamado")
        void atletaNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getAderenciaSemanal(atletaId, 8))
                    .isInstanceOf(DomainNotFoundException.class);
            verifyNoInteractions(adherenceCalculator);
        }

        @Test
        @DisplayName("delega para AdherenceCalculator com o tenantId resolvido e repassa o retorno")
        void delegaParaCalculator() {
            List<AderenciasSemanalDto> esperado = List.of(new AderenciasSemanalDto(LocalDate.of(2026, 6, 15), 2, new java.math.BigDecimal("1"), 50, 0));
            when(adherenceCalculator.getAderenciaSemanal(atletaId, tenantId, 8)).thenReturn(esperado);

            var resultado = service.getAderenciaSemanal(atletaId, 8);

            assertThat(resultado).isSameAs(esperado);
            verify(adherenceCalculator).getAderenciaSemanal(atletaId, tenantId, 8);
        }
    }

    @Nested
    @DisplayName("getAderencia4Semanas")
    class GetAderencia4Semanas {

        @BeforeEach
        void stubAtleta() {
            atletaExisteNoTenant();
        }

        @Test
        @DisplayName("atleta não existe no tenant → DomainNotFoundException, calculator nunca chamado")
        void atletaNaoExiste() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getAderencia4Semanas(atletaId))
                    .isInstanceOf(DomainNotFoundException.class);
            verifyNoInteractions(adherenceCalculator);
        }

        @Test
        @DisplayName("delega para AdherenceCalculator com o tenantId resolvido e repassa o retorno")
        void delegaParaCalculator() {
            Aderencia4SemanasDto esperado = new Aderencia4SemanasDto(new java.math.BigDecimal("2"), 3, 67);
            when(adherenceCalculator.getAderencia4Semanas(atletaId, tenantId)).thenReturn(esperado);

            var resultado = service.getAderencia4Semanas(atletaId);

            assertThat(resultado).isSameAs(esperado);
            verify(adherenceCalculator).getAderencia4Semanas(atletaId, tenantId);
        }
    }

    @Nested
    @DisplayName("getDistanceSummary")
    class GetDistanceSummary {

        // HOJE = 2026-06-17 (quarta); 8 semanas ISO → primeira segunda = 2026-04-27
        private final LocalDate PRIMEIRA_SEGUNDA = LocalDate.of(2026, 4, 27);

        private DistanciaDiaProjection dia(LocalDate data, String km) {
            return new DistanciaDiaProjection() {
                @Override public LocalDate getDataTreino() { return data; }
                @Override public BigDecimal getDistanciaKm() { return new BigDecimal(km); }
            };
        }

        private void kmPorDia(LocalDate inicio, DistanciaDiaProjection... dias) {
            when(treinoRealizadoRepository.somarDistanciaPorDia(atletaId, tenantId, inicio, HOJE)).thenReturn(List.of(dias));
        }

        @Test
        @DisplayName("atleta de outro tenant → DomainNotFoundException, sem consultar treinos")
        void atletaDeOutroTenant() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getDistanceSummary(atletaId, 8))
                    .isInstanceOf(DomainNotFoundException.class);
            org.mockito.Mockito.verifyNoInteractions(treinoRealizadoRepository);
        }

        @ParameterizedTest
        @CsvSource({"0", "-1", "105"})
        @DisplayName("weeks fora de 1..MAX_SEMANAS_ADERENCIA → DomainRuleViolationException, sem consultar")
        void weeksInvalido(int weeks) {
            assertThatThrownBy(() -> service.getDistanceSummary(atletaId, weeks))
                    .isInstanceOf(DomainRuleViolationException.class);
            org.mockito.Mockito.verifyNoInteractions(treinoRealizadoRepository);
        }

        @Test
        @DisplayName("sem treinos → 8 semanas contínuas com 0 e 7 dias zerados")
        void semTreinos() {
            atletaExisteNoTenant();
            kmPorDia(PRIMEIRA_SEGUNDA);

            var resumo = service.getDistanceSummary(atletaId, 8);

            assertThat(resumo.weekly()).hasSize(8);
            assertThat(resumo.weekly().get(0).weekStart()).isEqualTo(PRIMEIRA_SEGUNDA);
            assertThat(resumo.weekly().get(7).weekStart()).isEqualTo(LocalDate.of(2026, 6, 15));
            assertThat(resumo.weekly()).allSatisfy(w -> assertThat(w.distanceKm()).isEqualByComparingTo("0"));
            assertThat(resumo.last7DaysKm()).isEqualByComparingTo("0");
            assertThat(resumo.previous7DaysKm()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("soma por semana ISO: domingo fica na semana anterior, segunda abre a nova")
        void bordaDeSemana() {
            atletaExisteNoTenant();
            kmPorDia(PRIMEIRA_SEGUNDA,
                    dia(LocalDate.of(2026, 6, 8), "10.5"),
                    dia(LocalDate.of(2026, 6, 14), "21.1"), // domingo
                    dia(LocalDate.of(2026, 6, 15), "5.25"), // segunda
                    dia(LocalDate.of(2026, 6, 17), "8"));

            var weekly = service.getDistanceSummary(atletaId, 8).weekly();

            assertThat(weekly.get(6).weekStart()).isEqualTo(LocalDate.of(2026, 6, 8));
            assertThat(weekly.get(6).distanceKm()).isEqualByComparingTo("31.6");
            assertThat(weekly.get(7).distanceKm()).isEqualByComparingTo("13.25");
        }

        @Test
        @DisplayName("últimos 7 dias (hoje inclusive) e os 7 anteriores, por data")
        void seteDias() {
            atletaExisteNoTenant();
            kmPorDia(PRIMEIRA_SEGUNDA,
                    dia(LocalDate.of(2026, 6, 3), "50"),   // fora das duas janelas
                    dia(LocalDate.of(2026, 6, 4), "3.7"),  // primeiro dia da janela anterior
                    dia(LocalDate.of(2026, 6, 10), "1"),   // último dia da janela anterior
                    dia(LocalDate.of(2026, 6, 11), "2"),   // primeiro dia da janela atual
                    dia(LocalDate.of(2026, 6, 17), "3"));

            var resumo = service.getDistanceSummary(atletaId, 8);

            assertThat(resumo.last7DaysKm()).isEqualByComparingTo("5");
            assertThat(resumo.previous7DaysKm()).isEqualByComparingTo("4.7");
        }

        /** Com poucas semanas, a janela semanal começa depois de hoje−13; as de 7 dias não podem truncar. */
        @Test
        @DisplayName("weeks=1: consulta desde hoje−13 e as duas janelas de 7 dias ficam completas")
        void umaSemanaNaoTruncaSeteDias() {
            atletaExisteNoTenant();
            kmPorDia(LocalDate.of(2026, 6, 4),
                    dia(LocalDate.of(2026, 6, 5), "4"),
                    dia(LocalDate.of(2026, 6, 12), "6"),
                    dia(LocalDate.of(2026, 6, 16), "2"));

            var resumo = service.getDistanceSummary(atletaId, 1);

            assertThat(resumo.weekly()).hasSize(1);
            assertThat(resumo.weekly().get(0).distanceKm()).isEqualByComparingTo("2");
            assertThat(resumo.last7DaysKm()).isEqualByComparingTo("8");
            assertThat(resumo.previous7DaysKm()).isEqualByComparingTo("4");
        }
    }

    // ===== helpers =====

    private MetricasDiarias metrica(LocalDate data, Double ctl, Double atl, Double tsb, Integer tss) {
        MetricasDiarias m = new MetricasDiarias();
        m.setData(data);
        m.setCtl(ctl);
        m.setAtl(atl);
        m.setTsb(tsb);
        m.setTss(tss);
        m.setVolumeKm(BigDecimal.TEN);
        return m;
    }

    /** Mesmo serviço, com o {@code ZonaTreinoService} real: o sinal e a classificação leem a mesma âncora (A8). */
    private AtletaProgressServiceImpl servicoComZonasReais() {
        Clock clock = Clock.fixed(Instant.parse("2026-06-17T12:00:00Z"), ZoneOffset.UTC);
        return new AtletaProgressServiceImpl(
                atletaRepository, metricasDiariasRepository, treinoRealizadoRepository,
                treinoPlanejadoRepository, planoMetadadosRepository, new ZonaTreinoService(), atletaResolver,
                checkinProntidaoRepository, Mappers.getMapper(EtapaMapper.class), clock,
                new AtletaHojeResolver(clock), adherenceCalculator);
    }

    private TreinoRealizado treinoCom(EtapaRealizada... etapas) {
        TreinoRealizado treino = new TreinoRealizado();
        treino.setEtapasRealizadas(List.of(etapas));
        return treino;
    }

    private EtapaRealizada etapa(Integer fcMedia, long duracaoSeg) {
        EtapaRealizada e = new EtapaRealizada();
        e.setFcMedia(fcMedia);
        e.setDuracao(Duration.ofSeconds(duracaoSeg));
        return e;
    }

    private TreinoRealizado treinoDist(String km, Duration tempo, LocalDate data) {
        TreinoRealizado t = new TreinoRealizado();
        t.setId(UUID.randomUUID());
        t.setDistanciaKm(new BigDecimal(km));
        t.setDuracaoMin(tempo);
        t.setDataTreino(data);
        return t;
    }

    private TreinoRealizado treinoRpe(int rpe) {
        TreinoRealizado t = new TreinoRealizado();
        t.setDataTreino(HOJE.minusDays(1));
        t.setPercepcaoEsforco(rpe);
        return t;
    }

    private PlanoMetaDados meta(Double tsbProntidao, Double ctl, Double atl) {
        return PlanoMetaDados.builder()
                .tsbProntidaoAtual(tsbProntidao)
                .ctlAtual(ctl)
                .atlAtual(atl)
                .build();
    }
}
