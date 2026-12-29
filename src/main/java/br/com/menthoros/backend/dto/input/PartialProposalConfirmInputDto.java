package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

/** O que o atleta viu ao confirmar; se o servidor calcular outra coisa, a confirmação é recusada. */
public record PartialProposalConfirmInputDto(
        @Schema(description = "Treino planejado de hoje exibido") @NotNull UUID plannedWorkoutId,
        @Schema(description = "Atividade da proposta exibida") @NotNull UUID activityId,
        @Schema(description = "Fração exibida", example = "0.611") @NotNull BigDecimal fraction
) {}
