package br.com.menthoros.backend.dto.output;

import br.com.menthoros.backend.enums.AthleteBillingStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Resumo de um atleta no roster do coach.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Atleta no roster do coach, com métricas e status")
public record CoachAtletaResumoDto(

        @Schema(description = "ID do atleta")
        UUID atletaId,

        @Schema(description = "Nome do atleta", example = "Ana Silva")
        String nome,

        @Schema(description = "CTL atual (fitness); null quando sem métricas", example = "52.3")
        Double ctl,

        @Schema(description = "ATL atual (fadiga); null quando sem métricas", example = "44.0")
        Double atl,

        @Schema(description = "TSB atual (forma); null quando sem métricas", example = "8.3")
        Double tsb,

        @Schema(description = "Fase de periodização atual; null quando sem plano", example = "BUILD")
        String fase,

        @Schema(description = "Status de atenção do coach: active, warning, danger, paused", example = "warning")
        String status,

        @Schema(description = "Data do último treino realizado; null se nenhum", example = "2026-06-15")
        LocalDate lastActivity,

        @Schema(description = "Volume realizado na semana atual (km)", example = "32.5")
        BigDecimal weeklyVolume,

        @Schema(description = "Percentual de aderência ao plano nas últimas 4 semanas (0–100); null quando sem plano", example = "78")
        Integer aderenciaPercentual,

        @Schema(description = "Faixa de forma (FaixaTsb) resolvida pelo backend a partir do TSB; null quando tsb ausente. Distinto de `status` (atenção do coach)", example = "FORMA_IDEAL")
        String statusForma,

        @Schema(description = "Status de cobrança derivado das mensalidades em aberto (UP_TO_DATE/DUE_SOON/OVERDUE); ausente sem contrato ativo nem mensalidade em aberto. Nunca carrega valor.", example = "OVERDUE")
        AthleteBillingStatus billingStatus,

        @Schema(description = "Próximo vencimento (menor em aberto, ou o próximo calculado); ausente junto com billingStatus", example = "2026-10-10")
        LocalDate nextDueDate,

        @Schema(description = "Há SugestaoCoach PENDING não-expirada para este atleta", example = "true")
        boolean hasPendingSuggestion,

        @Schema(description = "Itens que faltam no cadastro (objetivo, diasDisponiveis, dataNascimento, sexo, pesoKg, alturaCm, diaPreferidoLongo, onboarding); vazio quando completo")
        List<String> pendingFields,

        @Schema(description = "true quando o atleta não pode receber plano até completar o cadastro")
        boolean registrationBlocked
) {}
