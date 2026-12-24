package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.AdesaoDiariaDto;
import br.com.menthoros.backend.dto.output.AdesaoSemanalDto;
import br.com.menthoros.backend.dto.output.DiaAdesaoDto;
import br.com.menthoros.backend.dto.output.SemanaAdesaoDiariaDto;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.WeekFields;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetricasAdesaoServiceTest {

    @Mock
    private AtletaRepository atletaRepository;
    @Mock
    private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock
    private TreinoRealizadoRepository treinoRealizadoRepository;

    private MetricasAdesaoService service;

    private UUID atletaId;
    private UUID tenantId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        service = new MetricasAdesaoService(
                atletaRepository, treinoPlanejadoRepository, treinoRealizadoRepository);
        atletaId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        atleta = Atleta.builder().id(atletaId).nome("João").build();
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("getAdesaoSemanal")
    class GetAdesaoSemanal {

        @Test
        @DisplayName("calcula percentual da semana atual, médias das últimas 4 e dias com treino")
        void calculaAdesaoSemanal() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(10);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(5);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of(
                            treinoRealizado(LocalDate.of(2026, 5, 4)),   // segunda
                            treinoRealizado(LocalDate.of(2026, 5, 6)),   // quarta
                            treinoRealizado(LocalDate.of(2026, 5, 6)))); // quarta (repetida → 2 dias distintos)

            AdesaoSemanalDto dto = service.getAdesaoSemanal(atletaId.toString());

            assertEquals(atletaId.toString(), dto.atletaId());
            assertEquals("João", dto.nomeAtleta());
            assertEquals(50.0, dto.semanaAtual().percentualRealizacao());   // 5/10
            assertEquals(2, dto.semanaAtual().diasComTreino());              // 2 dias distintos
            assertEquals(4, dto.ultimas4Semanas().size());
            assertEquals(50.0, dto.mediaUltimas4Semanas());
        }

        @Test
        @DisplayName("retorna 0% quando não há treinos planejados")
        void semPlanejados() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(0);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(0);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            AdesaoSemanalDto dto = service.getAdesaoSemanal(atletaId.toString());

            assertEquals(0.0, dto.semanaAtual().percentualRealizacao());
            assertEquals(0, dto.semanaAtual().diasComTreino());
            assertEquals(0.0, dto.mediaUltimas4Semanas());
        }

        @Test
        @DisplayName("limita o percentual a 100% quando há mais realizados que planejados")
        void limitaPercentualEm100() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(10);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(15);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            AdesaoSemanalDto dto = service.getAdesaoSemanal(atletaId.toString());

            assertEquals(100.0, dto.semanaAtual().percentualRealizacao());   // 15/10 → limitado a 100
            assertEquals(100.0, dto.mediaUltimas4Semanas());
        }

        @Test
        @DisplayName("rótulo da semana é consistente com o início (domingo) da janela exibida")
        void rotuloSemanaConsistente() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(0);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(0);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            AdesaoSemanalDto dto = service.getAdesaoSemanal(atletaId.toString());

            String label = dto.semanaAtual().semana();              // "YYYY-Www"
            LocalDate inicio = LocalDate.parse(dto.semanaAtual().dataInicio());
            assertEquals(DayOfWeek.SUNDAY, inicio.getDayOfWeek());
            int semanaLabel = Integer.parseInt(label.substring(label.indexOf("-W") + 2));
            int semanaEsperada = inicio.get(WeekFields.of(Locale.ENGLISH).weekOfWeekBasedYear());
            assertEquals(semanaEsperada, semanaLabel);
        }

        @Test
        @DisplayName("lança ResourceNotFoundException quando o atleta não existe no tenant")
        void atletaInexistente() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class, () -> service.getAdesaoSemanal(atletaId.toString()));
        }
    }

    @Nested
    @DisplayName("getAdesaoSemana")
    class GetAdesaoSemana {

        @Test
        @DisplayName("calcula a semana que contem a data de referencia, nao a semana corrente (athlete-onboarding-baseline)")
        void calculaSemanaDaDataReferencia() {
            LocalDate dataPassada = LocalDate.of(2026, 5, 4); // segunda de uma semana passada
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(10);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(7);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoRealizado(dataPassada)));

            var semana = service.getAdesaoSemana(atletaId.toString(), dataPassada);

            assertEquals(70.0, semana.percentualRealizacao()); // 7/10
            LocalDate inicio = LocalDate.parse(semana.dataInicio());
            assertEquals(DayOfWeek.SUNDAY, inicio.getDayOfWeek());
            assertTrue(!inicio.isAfter(dataPassada) && !inicio.plusDays(6).isBefore(dataPassada));
        }

        @Test
        @DisplayName("2.10 — semana com um PARCIAL continua com contagem inteira de realizados (D13, fora do decimal)")
        void semanaComParcialContagemInteira() {
            LocalDate dataPassada = LocalDate.of(2026, 5, 4);
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            // 2 planejados (um deles PARCIAL, sem realizado — D11) e 1 realizado contado pela consulta
            when(treinoPlanejadoRepository.countPlannedTrainings(eq(atletaId), any(), any())).thenReturn(2);
            when(treinoRealizadoRepository.countRealizedTrainings(eq(atletaId), any(), any())).thenReturn(1);
            when(treinoRealizadoRepository.findRealizedTrainingsByWeek(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoRealizado(dataPassada)));

            var semana = service.getAdesaoSemana(atletaId.toString(), dataPassada);

            assertEquals(Integer.valueOf(1), semana.treinosRealizados());
            assertEquals(50.0, semana.percentualRealizacao());
        }

        @Test
        @DisplayName("lança ResourceNotFoundException quando o atleta não existe no tenant")
        void atletaInexistente() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class,
                    () -> service.getAdesaoSemana(atletaId.toString(), LocalDate.of(2026, 5, 4)));
        }
    }

    @Nested
    @DisplayName("getAdesaoDiaria")
    class GetAdesaoDiaria {

        @Test
        @DisplayName("agrupa em 5 semanas de 7 dias e calcula 100% no dia com treino planejado e realizado")
        void agrupaPorSemanaEDia() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            LocalDate hoje = LocalDate.now();
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoPlanejado(hoje)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoRealizado(hoje)));

            AdesaoDiariaDto dto = service.getAdesaoDiaria(atletaId.toString());

            assertEquals(5, dto.semanas().size());
            dto.semanas().forEach(s -> assertEquals(7, s.dias().size()));

            DiaAdesaoDto diaHoje = encontrarDia(dto, hoje);
            assertNotNull(diaHoje);
            assertEquals(1, diaHoje.treinosPlanejados());
            assertEquals(new BigDecimal("1.000"), diaHoje.treinosRealizados());
            assertEquals(100.0, diaHoje.percentual());
        }

        @Test
        @DisplayName("retorna 0% em todos os dias quando não há treinos")
        void semTreinos() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            AdesaoDiariaDto dto = service.getAdesaoDiaria(atletaId.toString());

            assertEquals(5, dto.semanas().size());
            boolean todosZero = dto.semanas().stream()
                    .flatMap(s -> s.dias().stream())
                    .allMatch(d -> d.percentual() == 0.0);
            assertTrue(todosZero);
        }

        @Test
        @DisplayName("limita o percentual diário a 100% quando há mais realizados que planejados")
        void limitaPercentualDiarioEm100() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            LocalDate hoje = LocalDate.now();
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoPlanejado(hoje)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoRealizado(hoje), treinoRealizado(hoje))); // 2 realizados / 1 planejado

            AdesaoDiariaDto dto = service.getAdesaoDiaria(atletaId.toString());

            DiaAdesaoDto diaHoje = encontrarDia(dto, hoje);
            assertNotNull(diaHoje);
            assertEquals(new BigDecimal("2.000"), diaHoje.treinosRealizados());
            assertEquals(100.0, diaHoje.percentual());   // 200% → limitado a 100
        }

        @Test
        @DisplayName("mapeia o rótulo do dia da semana corretamente (domingo)")
        void mapeiaDiaSemana() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of());

            AdesaoDiariaDto dto = service.getAdesaoDiaria(atletaId.toString());

            // Semana inicia no domingo (WeekFields ENGLISH) → primeiro dia rotulado "DOM"
            SemanaAdesaoDiariaDto primeira = dto.semanas().get(0);
            DiaAdesaoDto primeiroDia = primeira.dias().get(0);
            LocalDate dataPrimeiroDia = LocalDate.parse(primeiroDia.data());
            assertEquals(DayOfWeek.SUNDAY, dataPrimeiroDia.getDayOfWeek());
            assertEquals("DOM", primeiroDia.diaSemana());
        }

        @Test
        @DisplayName("lança ResourceNotFoundException quando o atleta não existe no tenant")
        void atletaInexistente() {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class, () -> service.getAdesaoDiaria(atletaId.toString()));
        }

        @Test
        @DisplayName("1.15 — único planejado do dia em PARCIAL com fração nula vale 0,5 (50%) e a coluna continua nula")
        void parcialSemFracaoValeMeio() {
            LocalDate hoje = LocalDate.now();
            TreinoPlanejado parcial = treinoParcial(hoje, null);
            stubDiaria(List.of(parcial), List.of());

            DiaAdesaoDto dia = encontrarDia(service.getAdesaoDiaria(atletaId.toString()), hoje);

            assertEquals(new BigDecimal("0.500"), dia.treinosRealizados());
            assertEquals(50.0, dia.percentual());
            assertNull(parcial.getFracaoExecucao());
        }

        @Test
        @DisplayName("1.19 — PARCIAL 0,5 + avulso manual no mesmo dia continua 0,5 (o avulso não completa o parcial)")
        void parcialComAvulsoNoMesmoDia() {
            LocalDate hoje = LocalDate.now();
            stubDiaria(List.of(treinoParcial(hoje, new BigDecimal("0.500"))), List.of(treinoRealizado(hoje)));

            DiaAdesaoDto dia = encontrarDia(service.getAdesaoDiaria(atletaId.toString()), hoje);

            assertEquals(new BigDecimal("0.500"), dia.treinosRealizados());
            assertEquals(50.0, dia.percentual());
        }

        @Test
        @DisplayName("1.27 — PARCIAL 0,5 + planejado com vinculado + avulso → 1.5 de 2 (75%)")
        void doisPlanejadosUmParcialComAvulso() {
            LocalDate hoje = LocalDate.now();
            stubDiaria(List.of(treinoParcial(hoje, new BigDecimal("0.500")), treinoPlanejado(hoje)),
                    List.of(treinoRealizado(hoje), treinoRealizado(hoje)));

            DiaAdesaoDto dia = encontrarDia(service.getAdesaoDiaria(atletaId.toString()), hoje);

            assertEquals(new BigDecimal("1.500"), dia.treinosRealizados());
            assertEquals(75.0, dia.percentual());
        }

        @Test
        @DisplayName("1.27 — sem o avulso, o mesmo dia vale o mesmo 1.5 de 2 (75%)")
        void doisPlanejadosUmParcialSemAvulso() {
            LocalDate hoje = LocalDate.now();
            stubDiaria(List.of(treinoParcial(hoje, new BigDecimal("0.500")), treinoPlanejado(hoje)),
                    List.of(treinoRealizado(hoje)));

            DiaAdesaoDto dia = encontrarDia(service.getAdesaoDiaria(atletaId.toString()), hoje);

            assertEquals(new BigDecimal("1.500"), dia.treinosRealizados());
            assertEquals(75.0, dia.percentual());
        }

        @Test
        @DisplayName("percentual geral da semana soma a fração do PARCIAL")
        void percentualGeralComParcial() {
            LocalDate hoje = LocalDate.now();
            stubDiaria(List.of(treinoParcial(hoje, new BigDecimal("0.500")), treinoPlanejado(hoje)),
                    List.of(treinoRealizado(hoje)));

            AdesaoDiariaDto dto = service.getAdesaoDiaria(atletaId.toString());

            SemanaAdesaoDiariaDto semanaHoje = dto.semanas().get(dto.semanas().size() - 1);
            assertEquals(75.0, semanaHoje.percentualGeral());
        }

        private void stubDiaria(List<TreinoPlanejado> planejados, List<TreinoRealizado> realizados) {
            when(atletaRepository.findByIdAndTenantId(atletaId, tenantId)).thenReturn(Optional.of(atleta));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(planejados);
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(realizados);
        }
    }

    @Nested
    @DisplayName("getAdesaoDiariaAssessoria")
    class GetAdesaoDiariaAssessoria {

        @Test
        @DisplayName("calcula a média de adesão dos atletas do tenant na semana com dados")
        void calculaMediaDoTenant() {
            LocalDate hoje = LocalDate.now();
            when(atletaRepository.findAtivosByTenantIdOrderByNome(tenantId)).thenReturn(List.of(atleta));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoPlanejado(hoje)));
            when(treinoRealizadoRepository.findByAtletaIdAndDataTreinoBetween(eq(atletaId), any(), any()))
                    .thenReturn(List.of(treinoRealizado(hoje)));

            AdesaoDiariaDto dto = service.getAdesaoDiariaAssessoria();

            assertEquals(tenantId.toString(), dto.atletaId());
            assertEquals("Assessoria", dto.nomeAtleta());
            assertEquals(5, dto.semanas().size());

            // A semana que contém hoje tem 100% (único dia ativo, planejado=realizado).
            SemanaAdesaoDiariaDto semanaHoje = dto.semanas().stream()
                    .filter(s -> s.dias().stream().anyMatch(d -> d.data().equals(hoje.toString())))
                    .findFirst().orElseThrow();
            assertEquals(100.0, semanaHoje.percentualGeral());

            // Uma semana sem dados não dilui: percentual geral 0 (sem dias ativos).
            SemanaAdesaoDiariaDto semanaAntiga = dto.semanas().get(0);
            assertEquals(0.0, semanaAntiga.percentualGeral());
        }

        @Test
        @DisplayName("retorna estrutura vazia quando o tenant não tem atletas")
        void tenantSemAtletas() {
            when(atletaRepository.findAtivosByTenantIdOrderByNome(tenantId)).thenReturn(List.of());

            AdesaoDiariaDto dto = service.getAdesaoDiariaAssessoria();

            assertEquals(tenantId.toString(), dto.atletaId());
            assertEquals("Assessoria", dto.nomeAtleta());
            assertTrue(dto.semanas().isEmpty());
        }

        @Test
        @DisplayName("lança exceção quando não há tenant no contexto")
        void semTenant() {
            TenantContext.clear();

            assertThrows(RuntimeException.class, () -> service.getAdesaoDiariaAssessoria());
        }
    }

    // --- helpers ---

    private DiaAdesaoDto encontrarDia(AdesaoDiariaDto dto, LocalDate data) {
        return dto.semanas().stream()
                .flatMap(s -> s.dias().stream())
                .filter(d -> d.data().equals(data.toString()))
                .findFirst()
                .orElse(null);
    }

    private TreinoPlanejado treinoPlanejado(LocalDate data) {
        TreinoPlanejado tp = new TreinoPlanejado();
        tp.setDataTreino(data);
        return tp;
    }

    private TreinoPlanejado treinoParcial(LocalDate data, BigDecimal fracao) {
        TreinoPlanejado tp = treinoPlanejado(data);
        tp.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
        tp.setFracaoExecucao(fracao);
        return tp;
    }

    private TreinoRealizado treinoRealizado(LocalDate data) {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setDataTreino(data);
        return tr;
    }
}
