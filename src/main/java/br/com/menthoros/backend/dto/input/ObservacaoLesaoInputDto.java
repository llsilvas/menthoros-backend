package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/** Observação opcional do treinador na liberação ou na recusa; gravada só no evento. */
@Schema(description = "Observação opcional do treinador; fica só no evento da trilha")
public record ObservacaoLesaoInputDto(
        @Schema(description = "Texto da observação", example = "retorno gradual")
        @Size(max = 500) String observacao) {
}
