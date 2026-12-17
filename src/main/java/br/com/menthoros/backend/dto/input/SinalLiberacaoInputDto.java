package br.com.menthoros.backend.dto.input;

import br.com.menthoros.backend.enums.ClearanceSignal;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Sinal de melhora do atleta: só o tipo, sem texto. */
@Schema(description = "Sinal de melhora do atleta, sem texto livre")
public record SinalLiberacaoInputDto(
        @Schema(description = "Tipo do sinal", example = "SEM_DOR")
        @NotNull ClearanceSignal tipo) {
}
