package br.com.menthoros.backend.dto.output;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Proposta de execução parcial a partir de uma atividade importada de hoje")
public record PartialProposalDto(

        @Schema(description = "Id da atividade importada")
        UUID activityId,

        @Schema(description = "Duração feita ÷ prescrita, entre 0,150 e 0,850", example = "0.611")
        BigDecimal fraction,

        @Schema(description = "Duração da atividade em minutos, arredondada", example = "34")
        int doneDurationMin,

        @Schema(description = "Distância da atividade em km; nula sem distância", example = "5.06")
        BigDecimal distanceKm
) {}
