package br.com.menthoros.backend.dto.output;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

public record DiaAdesaoDto(
    String data,
    String diaSemana,
    Integer treinosPlanejados,
    @Schema(description = "Treinos feitos no dia; PARCIAL vale a fração (escala 3, sem arredondar)", example = "1.500")
    BigDecimal treinosRealizados,
    Double percentual
) {}
