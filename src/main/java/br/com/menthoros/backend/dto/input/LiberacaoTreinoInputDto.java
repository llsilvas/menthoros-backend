package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "Liberação de atleta pendente para treino, feita pelo treinador")
public record LiberacaoTreinoInputDto(
        @Schema(description = "O atleta tem alguma lesão?", example = "false", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "temLesao é obrigatório")
        Boolean temLesao,

        @Schema(description = "Obrigatória quando temLesao é true", example = "Tendinite no joelho direito")
        @Size(max = 1000, message = "Descrição da lesão deve ter no máximo 1000 caracteres")
        String descricaoLesao
) {

    @AssertTrue(message = "Descreva a lesão")
    @Schema(hidden = true)
    public boolean isDescricaoInformadaQuandoHaLesao() {
        return !Boolean.TRUE.equals(temLesao) || (descricaoLesao != null && !descricaoLesao.isBlank());
    }
}
