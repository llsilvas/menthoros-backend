package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record PartialProposalInputDto(
        @Schema(description = "Treino planejado de hoje exibido") @NotNull UUID plannedWorkoutId) {}
