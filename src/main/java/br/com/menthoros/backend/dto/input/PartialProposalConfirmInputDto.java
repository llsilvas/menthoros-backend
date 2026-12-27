package br.com.menthoros.backend.dto.input;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

/** O que o atleta viu ao confirmar; se o servidor calcular outra coisa, a confirmação é recusada. */
public record PartialProposalConfirmInputDto(
        @NotNull UUID plannedWorkoutId,
        @NotNull UUID activityId,
        @NotNull BigDecimal fraction
) {}
