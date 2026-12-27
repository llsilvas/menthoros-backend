package br.com.menthoros.backend.dto.input;

import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.Sexo;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

@Schema(description = "Dados de entrada para cadastro ou atualização de atleta. Na atualização, campo ausente preserva o "
        + "valor atual; objetivo, nível, dias e temLesao são obrigatórios só no cadastro")
public record AtletaInputDto(
        @Schema(description = "Nome completo do atleta", example = "João Silva", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Nome é obrigatório")
        @Size(min = 2, max = 100, message = "Nome deve ter entre 2 e 100 caracteres")
        String nome,

        String dataNascimento,

        @Schema(description = "Peso do atleta em quilogramas", example = "75.5", requiredMode = Schema.RequiredMode.REQUIRED)
        @Positive(message = "Peso deve ser positivo")
        @DecimalMax(value = "300.0", message = "Peso máximo é 300kg")
        BigDecimal pesoKg,

        @Schema(description = "Altura do atleta em centímetros", example = "175.0", requiredMode = Schema.RequiredMode.REQUIRED)
        @Positive(message = "Altura deve ser positiva")
        @DecimalMin(value = "100.0", message = "Altura mínima é 100cm")
        @DecimalMax(value = "250.0", message = "Altura máxima é 250cm")
        BigDecimal alturaCm,

        @Schema(description = "Objetivo do atleta com o treinamento", example = "Completar maratona em menos de 4 horas", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Objetivo é obrigatório", groups = OnCreate.class)
        @Pattern(regexp = "(?s).*\\S.*", message = "Objetivo não pode ficar em branco")
        @Size(max = 500, message = "Objetivo deve ter no máximo 500 caracteres")
        String objetivo,

        @Schema(description = "Nível de experiência do atleta em corrida", example = "INTERMEDIARIO", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "Nível de experiência é obrigatório", groups = OnCreate.class)
        NivelExperiencia nivelExperiencia,

        @Schema(description = "Dias da semana disponíveis para treino", example = "[\"SEGUNDA\", \"QUARTA\", \"SEXTA\"]", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotEmpty(message = "Pelo menos um dia disponível deve ser informado", groups = OnCreate.class)
        @Size(min = 1, message = "Pelo menos um dia disponível deve ser informado")
        Set<DiaSemana> diasDisponiveis,

        @Schema(description = "Dia preferido para treino longo", example = "SABADO")
        DiaSemana diaPreferidoLongo,

        @Schema(description = "Indica se o atleta possui alguma lesão", example = "false", requiredMode = Schema.RequiredMode.REQUIRED)
        // Boolean: com o primitivo, payload sem o campo virava false e liberava a lesão
        @NotNull(message = "temLesao é obrigatório", groups = OnCreate.class)
        Boolean temLesao,

        @Schema(description = "Descrição detalhada da lesão, caso exista", example = "Tendinite no joelho direito")
        @Size(max = 1000, message = "Descrição da lesão deve ter no máximo 1000 caracteres")
        String descricaoLesao,

        @Schema(description = "E-mail do atleta; opcional para cadastrar, obrigatório para gerar convite de acesso", example = "joao@exemplo.com")
        @Email(message = "Email inválido")
        @Size(max = 255, message = "Email deve conter no máximo 255 caracteres")
        String email,

        @Schema(description = "Sexo do atleta; opcional", example = "MASCULINO")
        Sexo sexo
) {

    /** Obrigatoriedades que valem só no cadastro. */
    public interface OnCreate {
    }
}
