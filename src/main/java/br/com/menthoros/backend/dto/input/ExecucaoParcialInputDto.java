package br.com.menthoros.backend.dto.input;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

/**
 * Corpo do parcial do treino de hoje (fix-athlete-partial-execution, D17). Só um dos campos se
 * aplica ao planejado: etapas quando ele tem etapas, duração quando não tem; o outro é ignorado.
 * Prescrito zero e sem etapas aceita corpo vazio.
 */
@Schema(description = "Execução parcial do treino de hoje, declarada pelo atleta")
public record ExecucaoParcialInputDto(

        @Schema(description = "Quantas etapas foram concluídas (contagem, não índices); obrigatório quando o treino tem etapas", example = "2")
        @Min(0) Integer etapasConcluidas,

        @Schema(description = "Minutos feitos; obrigatório quando o treino não tem etapas e tem duração prescrita", example = "30")
        @Min(0) Integer duracaoFeitaMin
) {}
