package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/** Reporte de lesão do atleta. {@code descricao} é obrigatória só sem lesão ativa (a regra é do serviço). */
@Schema(description = "Reporte de lesão do atleta")
public record ReporteLesaoInputDto(
        @Schema(description = "O que o atleta sente; obrigatória sem lesão ativa, opcional com lesão ativa",
                example = "dor no joelho direito")
        @Size(max = 500) String descricao) {
}
