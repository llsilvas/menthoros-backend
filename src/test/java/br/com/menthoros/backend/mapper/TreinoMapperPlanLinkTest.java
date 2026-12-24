package br.com.menthoros.backend.mapper;

import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.PlanLinkState;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.services.helper.DecouplingCalculatorService;
import br.com.menthoros.backend.services.helper.LapEfficiencySeriesCalculator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code planLink} no contrato compartilhado (fix-athlete-activity-link-visibility, D6): o mapper nunca
 * o preenche, então treinador, importação e prompt do plano (que usam {@code toOutputDto}) não o recebem
 * (A10); e o enum de conciliação não chega ao JSON do atleta (A7).
 */
class TreinoMapperPlanLinkTest {

    private final TreinoMapper mapper = new TreinoMapperImpl(
            new DecouplingCalculatorService(), new LapEfficiencySeriesCalculator());
    private final ObjectMapper json = JsonMapper.builder().findAndAddModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build(); // mesmo default do Spring Boot

    @Test
    @DisplayName("A10: o mapper deixa planLink nulo e o JSON sai sem a chave")
    void mapperNaoPreenchePlanLink() throws Exception {
        TreinoRealizado realizado = new TreinoRealizado();

        TreinoRealizadoOutputDto listagem = mapper.toOutputDto(realizado);

        assertThat(listagem.planLink()).isNull();
        assertThat(mapper.toOutputDtoDetalhado(realizado).planLink()).isNull();
        assertThat(json.writeValueAsString(listagem)).doesNotContain("planLink");
    }

    @Test
    @DisplayName("D6: UNLINKED sai sem data nem tipo; LINKED traz os dois")
    void formaDoPlanLinkNoJson() throws Exception {
        TreinoRealizadoOutputDto base = mapper.toOutputDto(new TreinoRealizado());

        String naoVinculada = json.writeValueAsString(
                base.withPlanLink(new TreinoRealizadoOutputDto.PlanLink(PlanLinkState.UNLINKED, null, null)));
        String vinculada = json.writeValueAsString(base.withPlanLink(new TreinoRealizadoOutputDto.PlanLink(
                PlanLinkState.LINKED, LocalDate.of(2026, 12, 22), TipoTreino.CONTINUO)));

        assertThat(naoVinculada).contains("\"planLink\":{\"state\":\"UNLINKED\"}");
        assertThat(vinculada).contains("\"state\":\"LINKED\"", "\"plannedDate\":\"2026-12-22\"",
                "\"plannedType\":\"CONTINUO\"");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(ReconciliationStatus.class)
    @NullSource
    @DisplayName("A7: nenhum valor de ReconciliationStatus chega ao JSON da atividade")
    void estadoInternoNaoChegaAoJson(ReconciliationStatus status) throws Exception {
        TreinoRealizado realizado = new TreinoRealizado();
        realizado.setReconciliationStatus(status);

        String saida = json.writeValueAsString(mapper.toOutputDto(realizado)
                .withPlanLink(new TreinoRealizadoOutputDto.PlanLink(PlanLinkState.UNLINKED, null, null)));

        assertThat(saida).doesNotContainIgnoringCase("reconciliation");
        for (ReconciliationStatus valor : ReconciliationStatus.values()) {
            assertThat(saida).doesNotContain("\"" + valor.name() + "\"");
        }
    }
}
