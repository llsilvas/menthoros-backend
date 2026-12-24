package br.com.menthoros.backend.dto.output;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Aderência semanal ao plano de treino")
public record AderenciasSemanalDto(

        @Schema(description = "Data de início da semana (segunda-feira ISO)", example = "2026-06-02")
        LocalDate semanaInicio,

        @Schema(description = "Total de treinos planejados na semana", example = "5")
        int totalPlanejado,

        @Schema(description = "Treinos feitos na semana; PARCIAL soma a fração (escala 3, sem arredondar)", example = "1.500")
        BigDecimal totalRealizado,

        @Schema(description = "Percentual de aderência (0–100)", example = "80")
        int percentual,

        @Schema(description = "Treinos com pulo declarado pelo atleta na semana (PERDIDO com puladoEm); contexto, não entra no percentual", example = "1")
        int declaredSkips
) {}
