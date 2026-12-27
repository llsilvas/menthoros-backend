package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import br.com.menthoros.backend.repository.TreinoPlanejadoRepository;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import br.com.menthoros.backend.services.ActivityTypeCompatibilityMatrix;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CandidateSelectorTest {

    @Mock
    private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Mock
    private ActivityTypeCompatibilityMatrix activityTypeCompatibilityMatrix;
    @Mock
    private TreinoRealizadoRepository treinoRealizadoRepository;

    private CandidateSelector selector;
    private UUID tenantId;
    private Atleta atleta;

    @BeforeEach
    void setUp() {
        selector = new CandidateSelector(treinoPlanejadoRepository, activityTypeCompatibilityMatrix, treinoRealizadoRepository);
        tenantId = UUID.randomUUID();
        Assessoria assessoria = new Assessoria();
        assessoria.setId(tenantId);
        atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        atleta.setAssessoria(assessoria);
    }

    @Nested
    @DisplayName("buscarCandidatos")
    class BuscarCandidatos {

        @Test
        @DisplayName("busca na janela [data-1, data+1] a partir da data do treino realizado (mesma janela do scheduler)")
        void buscaNaJanelaDMenos1MaisMenos1() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(List.of());

            selector.buscarCandidatos(activity, tenantId);

            verify(treinoPlanejadoRepository).findByAtletaIdAndDataBetween(
                    atleta.getId(), LocalDate.of(2026, 7, 15), LocalDate.of(2026, 7, 17));
        }

        @Test
        @DisplayName("filtra por compatibilidade de tipo ANTES de retornar (mesmo pré-filtro do scheduler)")
        void filtraPorCompatibilidade() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            activity.setTipoTreino(TipoTreino.FACIL);
            TreinoPlanejado compativel = planejado(TipoTreino.FACIL);
            TreinoPlanejado incompativel = planejado(TipoTreino.LONGO);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(compativel, incompativel));
            when(activityTypeCompatibilityMatrix.isCompatible(TipoTreino.FACIL, TipoTreino.FACIL)).thenReturn(true);
            when(activityTypeCompatibilityMatrix.isCompatible(TipoTreino.FACIL, TipoTreino.LONGO)).thenReturn(false);

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).containsExactly(compativel);
        }

        @Test
        @DisplayName("filtra candidato de outro tenant (segurança multi-tenant, mesmo comportamento do scheduler)")
        void filtraCandidatoDeOutroTenant() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            TreinoPlanejado candidatoOutroTenant = planejadoDeOutroTenant();
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(candidatoOutroTenant));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).isEmpty();
        }

        @Test
        @DisplayName("D6: dia com parcial confirmado não oferece candidato algum, nem o vizinho")
        void diaConfirmadoNaoConcilia() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            TreinoPlanejado confirmado = planejado(TipoTreino.FACIL);
            confirmado.setDataTreino(LocalDate.of(2026, 7, 16));
            confirmado.setPartialConfirmedAt(java.time.Instant.now());
            TreinoPlanejado vizinho = planejado(TipoTreino.FACIL);
            vizinho.setDataTreino(LocalDate.of(2026, 7, 17));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(confirmado, vizinho));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            assertThat(selector.buscarCandidatos(activity, tenantId)).isEmpty();
        }

        @Test
        @DisplayName("D6: confirmado de tipo incompatível no mesmo dia não bloqueia o vizinho")
        void confirmadoIncompativelNaoBloqueia() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            activity.setTipoTreino(TipoTreino.FACIL);
            TreinoPlanejado confirmado = planejado(TipoTreino.LONGO);
            confirmado.setDataTreino(LocalDate.of(2026, 7, 16));
            confirmado.setPartialConfirmedAt(java.time.Instant.now());
            TreinoPlanejado vizinho = planejado(TipoTreino.FACIL);
            vizinho.setDataTreino(LocalDate.of(2026, 7, 17));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(confirmado, vizinho));
            when(activityTypeCompatibilityMatrix.isCompatible(TipoTreino.FACIL, TipoTreino.LONGO)).thenReturn(false);
            when(activityTypeCompatibilityMatrix.isCompatible(TipoTreino.FACIL, TipoTreino.FACIL)).thenReturn(true);

            assertThat(selector.buscarCandidatos(activity, tenantId)).containsExactly(vizinho);
        }

        @Test
        @DisplayName("sem candidatos na janela retorna lista vazia, sem chamar o matcher de compatibilidade")
        void semCandidatosRetornaListaVazia() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 7, 16));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(List.of());

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).isEmpty();
            verify(activityTypeCompatibilityMatrix, never()).isCompatible(any(), any());
        }
        @Test
        @DisplayName("descarta planejado já vinculado a outro realizado (caso 29/09: o treino da véspera não concorre)")
        void descartaPlanejadoVinculadoAOutroRealizado() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 9, 29));
            TreinoPlanejado vespera = planejado(TipoTreino.CONTINUO);
            TreinoPlanejado hoje = planejado(TipoTreino.REGENERATIVO);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(vespera, hoje));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(treinoRealizadoRepository.findPlanejadoIdsVinculadosAOutroRealizado(anyCollection(), eq(activity.getId())))
                    .thenReturn(Set.of(vespera.getId()));

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).containsExactly(hoje);
        }

        @Test
        @DisplayName("consulta o vínculo uma vez, com os ids da janela e excluindo o próprio realizado")
        void consultaVinculoUmaVezExcluindoOProprioRealizado() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 9, 29));
            TreinoPlanejado a = planejado(TipoTreino.CONTINUO);
            TreinoPlanejado b = planejado(TipoTreino.REGENERATIVO);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(a, b));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(treinoRealizadoRepository.findPlanejadoIdsVinculadosAOutroRealizado(anyCollection(), any()))
                    .thenReturn(Set.of());

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).containsExactly(a, b);
            verify(treinoRealizadoRepository).findPlanejadoIdsVinculadosAOutroRealizado(
                    argThat(ids -> ids.size() == 2 && ids.containsAll(List.of(a.getId(), b.getId()))),
                    eq(activity.getId()));
        }

        @Test
        @DisplayName("único planejado da janela já vinculado a outro realizado resulta em lista vazia")
        void unicoCandidatoOcupadoRetornaVazio() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 9, 29));
            TreinoPlanejado ocupado = planejado(TipoTreino.CONTINUO);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(ocupado));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);
            when(treinoRealizadoRepository.findPlanejadoIdsVinculadosAOutroRealizado(anyCollection(), any()))
                    .thenReturn(Set.of(ocupado.getId()));

            List<TreinoPlanejado> resultado = selector.buscarCandidatos(activity, tenantId);

            assertThat(resultado).isEmpty();
        }

        @Test
        @DisplayName("sem candidatos compatíveis não consulta vínculo")
        void semCandidatosNaoConsultaVinculo() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 9, 29));
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any())).thenReturn(List.of());

            selector.buscarCandidatos(activity, tenantId);

            verify(treinoRealizadoRepository, never()).findPlanejadoIdsVinculadosAOutroRealizado(any(), any());
        }

        @Test
        @DisplayName("1.21/D16: PARCIAL compatível na janela não é candidato; o PENDENTE ao lado continua")
        void descartaParcial() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 12, 22));
            TreinoPlanejado parcial = planejado(TipoTreino.CONTINUO);
            parcial.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
            parcial.setFracaoExecucao(new BigDecimal("0.500"));
            TreinoPlanejado pendente = planejado(TipoTreino.CONTINUO);
            pendente.setStatusTreino(TreinoExecucaoStatus.PENDENTE);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(parcial, pendente));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            assertThat(selector.buscarCandidatos(activity, tenantId)).containsExactly(pendente);
            assertThat(parcial.getStatusTreino()).isEqualTo(TreinoExecucaoStatus.PARCIAL);
            assertThat(parcial.getFracaoExecucao()).isEqualByComparingTo("0.500");
        }

        @Test
        @DisplayName("1.21/N11: PARCIAL único compatível na janela resulta em lista vazia")
        void parcialUnicoRetornaVazio() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 12, 22));
            TreinoPlanejado parcial = planejado(TipoTreino.CONTINUO);
            parcial.setStatusTreino(TreinoExecucaoStatus.PARCIAL);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(parcial));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            assertThat(selector.buscarCandidatos(activity, tenantId)).isEmpty();
        }

        @Test
        @DisplayName("realizado sem id com candidatos rejeita em vez de concluir 'nenhum ocupado'")
        void realizadoSemIdRejeita() {
            TreinoRealizado activity = activity(LocalDate.of(2026, 9, 29));
            activity.setId(null);
            when(treinoPlanejadoRepository.findByAtletaIdAndDataBetween(any(), any(), any()))
                    .thenReturn(List.of(planejado(TipoTreino.CONTINUO)));
            when(activityTypeCompatibilityMatrix.isCompatible(any(), any())).thenReturn(true);

            assertThatThrownBy(() -> selector.buscarCandidatos(activity, tenantId))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("persistido");
            verify(treinoRealizadoRepository, never()).findPlanejadoIdsVinculadosAOutroRealizado(any(), any());
        }
    }

    private TreinoRealizado activity(LocalDate data) {
        TreinoRealizado t = new TreinoRealizado();
        t.setId(UUID.randomUUID());
        t.setAtleta(atleta);
        t.setDataTreino(data);
        return t;
    }

    private TreinoPlanejado planejado(TipoTreino tipo) {
        TreinoPlanejado p = new TreinoPlanejado();
        p.setId(UUID.randomUUID());
        p.setAtleta(atleta);
        p.setTipoTreino(tipo);
        return p;
    }

    private TreinoPlanejado planejadoDeOutroTenant() {
        Assessoria outraAssessoria = new Assessoria();
        outraAssessoria.setId(UUID.randomUUID());
        Atleta outroAtleta = new Atleta();
        outroAtleta.setId(UUID.randomUUID());
        outroAtleta.setAssessoria(outraAssessoria);

        TreinoPlanejado p = new TreinoPlanejado();
        p.setId(UUID.randomUUID());
        p.setAtleta(outroAtleta);
        return p;
    }
}
