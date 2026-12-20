package br.com.menthoros.backend.dto.output;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** O que o servidor gravou no reporte: com lesão ativa volta a descrição antiga, não a do payload. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Estado da lesão gravado pelo servidor depois do reporte")
public record ReporteLesaoOutputDto(
        @Schema(description = "Atleta com lesão ativa") boolean temLesao,
        @Schema(description = "Descrição da lesão ativa; ausente sem lesão", example = "dor no joelho direito")
        String descricaoLesao) {
}
