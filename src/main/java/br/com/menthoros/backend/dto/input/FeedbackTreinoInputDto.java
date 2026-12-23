package br.com.menthoros.backend.dto.input;

import br.com.menthoros.backend.enums.Sensacao;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * "Como foi?" pós-treino. RPE é obrigatório (é o mesmo campo de sempre, `percepcaoEsforco`);
 * sensações, comentário e os quatro sinais (dor, fadiga, sono, recuperação) são opcionais. Completude é o carimbo — não a presença de cada campo.
 */
@Schema(description = "Feedback do atleta sobre um treino realizado")
public record FeedbackTreinoInputDto(

        @Schema(description = "Percepção de esforço (1-10)", example = "6", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "percepcaoEsforco é obrigatório")
        @Min(value = 1, message = "percepcaoEsforco deve ser entre 1 e 10")
        @Max(value = 10, message = "percepcaoEsforco deve ser entre 1 e 10")
        Integer percepcaoEsforco,

        @Schema(description = "Sensações do treino; lista fechada", example = "[\"PERNAS_PESADAS\"]")
        Set<Sensacao> sensacoes,

        @Schema(description = "Comentário livre sobre o treino", example = "Últimos 2km foram difíceis")
        @Size(max = 1000, message = "comentario deve ter no máximo 1000 caracteres")
        String comentario,

        @Schema(description = "Nível de dor percebido pelo atleta (1-10, opcional)", example = "3")
        @Min(value = 1, message = "Nível de dor mínimo é 1")
        @Max(value = 10, message = "Nível de dor máximo é 10")
        Integer nivelDor,

        @Schema(description = "Nível de fadiga percebido pelo atleta (1-10, opcional)", example = "4")
        @Min(value = 1, message = "Nível de fadiga mínimo é 1")
        @Max(value = 10, message = "Nível de fadiga máximo é 10")
        Integer nivelFadiga,

        @Schema(description = "Qualidade do sono na noite anterior ao treino (1-10, opcional)", example = "7")
        @Min(value = 1, message = "Qualidade do sono mínima é 1")
        @Max(value = 10, message = "Qualidade do sono máxima é 10")
        Integer qualidadeSonoNoiteAnterior,

        @Schema(description = "Nível de recuperação percebido pelo atleta (1-10, opcional)", example = "6")
        @Min(value = 1, message = "Nível de recuperação mínimo é 1")
        @Max(value = 10, message = "Nível de recuperação máximo é 10")
        Integer nivelRecuperacao
) {}
