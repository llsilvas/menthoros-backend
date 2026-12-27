package br.com.menthoros.backend.dto.input;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record PartialProposalInputDto(@NotNull UUID plannedWorkoutId) {}
