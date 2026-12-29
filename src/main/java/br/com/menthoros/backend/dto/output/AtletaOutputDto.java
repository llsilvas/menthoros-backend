package br.com.menthoros.backend.dto.output;

import com.fasterxml.jackson.annotation.JsonInclude;
import br.com.menthoros.backend.domain.billing.AthleteBilling;
import br.com.menthoros.backend.enums.AthleteBillingStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.Sexo;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Schema(description = "Dados de saída de um atleta")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AtletaOutputDto(
        @Schema(description = "Identificador único do atleta", example = "123e4567-e89b-12d3-a456-426614174000")
        UUID id,

        @Schema(description = "Nome completo do atleta", example = "João Silva")
        String nome,

        @Schema(description = "Idade do atleta em anos; ausente sem data de nascimento", example = "30")
        Integer idade,

        @Schema(description = "Peso do atleta em quilogramas", example = "75.5")
        BigDecimal pesoKg,

        @Schema(description = "Altura do atleta em centímetros", example = "175.0")
        BigDecimal alturaCm,

        @Schema(description = "Objetivo do atleta", example = "Completar maratona em menos de 4 horas")
        String objetivo,

        @Schema(description = "Nível de experiência do atleta", example = "INTERMEDIARIO")
        NivelExperiencia nivelExperiencia,

        @Schema(description = "Dias da semana disponíveis para treino")
        Set<DiaSemana> diasDisponiveis,

        @Schema(description = "Dia preferido para treino longo", example = "SABADO")
        DiaSemana diaPreferidoLongo,

        @Schema(description = "Indica se o atleta possui alguma lesão", example = "false")
        boolean temLesao,

        @Schema(description = "Descrição da lesão, caso exista", example = "Tendinite no joelho direito")
        String descricaoLesao,

        @Schema(description = "Lista de provas do atleta")
        List<ProvaOutputDto> provas,

        @Schema(description = "Status de cobrança derivado das mensalidades em aberto (UP_TO_DATE/DUE_SOON/OVERDUE); ausente sem contrato ativo nem mensalidade em aberto. Nunca carrega valor.", example = "DUE_SOON")
        AthleteBillingStatus billingStatus,

        @Schema(description = "Próximo vencimento (menor em aberto, ou o próximo calculado); ausente junto com billingStatus", example = "2026-10-10")
        LocalDate nextDueDate,

        @Schema(description = "E-mail do atleta; ausente em atletas cadastrados antes do campo existir", example = "joao@exemplo.com")
        String email,

        @Schema(description = "Sexo do atleta; ausente quando não cadastrado", example = "MASCULINO")
        Sexo sexo,

        @Schema(description = "Data de nascimento (yyyy-MM-dd); ausente em atletas legados sem o campo preenchido", example = "1990-05-17")
        LocalDate dataNascimento) {

    /** Cobrança é resolvida pelo serviço, não pelo mapper (evita N+1 na listagem). */
    public AtletaOutputDto withBilling(@Nullable AthleteBilling billing) {
        return new AtletaOutputDto(id, nome, idade, pesoKg, alturaCm, objetivo, nivelExperiencia, diasDisponiveis,
                diaPreferidoLongo, temLesao, descricaoLesao, provas,
                billing != null ? billing.status() : null,
                billing != null ? billing.nextDueDate() : null,
                email, sexo, dataNascimento);
    }
}
