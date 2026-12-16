package br.com.menthoros.backend.services;

import br.com.menthoros.backend.entity.EtapaTreino;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.repository.TreinoRealizadoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** add-reopened-plan-derived-views, D3 (N7l'): a prescrição em revisão não entra no bloco {@code planned} do prompt. */
@ExtendWith(MockitoExtension.class)
class PlannedWorkoutPromptReaderTest {

    @Mock private TreinoRealizadoRepository treinoRealizadoRepository;

    private PlannedWorkoutPromptReader reader;
    private UUID treinoId;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        reader = new PlannedWorkoutPromptReader(treinoRealizadoRepository);
        treinoId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
    }

    private TreinoPlanejado planejado(boolean emRevisao) {
        TreinoPlanejado planejado = new TreinoPlanejado();
        planejado.setDistanciaKm(new BigDecimal("30.0"));
        planejado.setDuracaoMin(Duration.ofMinutes(61));
        planejado.setPercepcaoEsforcoEsperada(6);
        planejado.setRevisaoPendente(emRevisao);
        EtapaTreino etapa = new EtapaTreino();
        etapa.setOrdem(1);
        etapa.setTipoEtapa("PRINCIPAL");
        etapa.setDuracaoMin(15);
        planejado.setEtapas(List.of(etapa));
        return planejado;
    }

    private void realizadoCom(TreinoPlanejado planejado) {
        TreinoRealizado realizado = new TreinoRealizado();
        realizado.setId(treinoId);
        realizado.setTreinoPlanejado(planejado);
        when(treinoRealizadoRepository.findByIdAndTenantId(treinoId, tenantId)).thenReturn(Optional.of(realizado));
    }

    @Test
    @DisplayName("N7l': planejado em revisão devolve bloco vazio, sem distância, duração, RPE nem etapas")
    void emRevisaoDevolveBlocoVazio() {
        realizadoCom(planejado(true));

        assertThat(reader.ler(treinoId, tenantId)).isEmpty();
    }

    @Test
    @DisplayName("sem marcador o bloco traz tipo, distância, RPE, duração e etapas")
    void semMarcadorDevolveABlocoCompleto() {
        realizadoCom(planejado(false));

        Map<String, Object> planned = reader.ler(treinoId, tenantId);

        assertThat(planned).containsKeys("distance_km", "expected_rpe", "duration_min", "steps");
    }

    @Test
    @DisplayName("treino sem planejado vinculado ou não encontrado devolve bloco vazio")
    void semPlanejadoOuNaoEncontradoDevolveVazio() {
        realizadoCom(null);
        assertThat(reader.ler(treinoId, tenantId)).isEmpty();

        UUID outro = UUID.randomUUID();
        when(treinoRealizadoRepository.findByIdAndTenantId(outro, tenantId)).thenReturn(Optional.empty());
        assertThat(reader.ler(outro, tenantId)).isEmpty();
    }
}
