package br.com.menthoros.backend.dto.output;

import br.com.menthoros.backend.enums.ConfiancaInferencia;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.FonteLimiarInferencia;
import br.com.menthoros.backend.enums.MotivoAtencao;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.Sensacao;
import br.com.menthoros.backend.enums.Severidade;
import br.com.menthoros.backend.enums.AthleteBillingStatus;
import br.com.menthoros.backend.enums.DispositivoMarca;
import br.com.menthoros.backend.enums.StatusSugestao;
import br.com.menthoros.backend.enums.TipoSugestao;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Perfil consolidado de um atleta para o coach (endpoint único agregador)")
public record AtletaPerfilCoachOutputDto(

        @Schema(description = "ID do atleta")
        UUID atletaId,

        @Schema(description = "Nome completo do atleta", example = "Ana Silva")
        String nomeAtleta,

        @Schema(description = "Objetivo declarado pelo atleta", example = "Correr maratona em menos de 4 horas")
        String objetivo,

        @Schema(description = "Prova futura mais próxima, alvo ou não; null se não há prova futura")
        ProvaOutputDto proximaProva,

        @Schema(description = "Provas futuras não canceladas, em ordem de data; lista vazia se não há")
        List<ProvaOutputDto> provas,

        @Schema(description = "Nível de experiência; null se não configurado", example = "INTERMEDIARIO")
        String nivelExperiencia,

        @Schema(description = "Idade do atleta; null se não configurada", example = "32")
        Integer idade,

        @Schema(description = "Série PMC dos últimos 90 dias")
        List<PmcPontoDto> pmc,

        @Schema(description = "Aderência semanal das últimas 8 semanas; lista vazia se sem dados de treino")
        List<AderenciasSemanalDto> aderenciaSemanal,

        @Schema(description = "Aderência da semana atual + 3 anteriores — mesma função que alimenta roster.aderenciaPercentual")
        Aderencia4SemanasDto aderencia4Semanas,

        @Schema(description = "Plano mais recente do atleta com semanaFim >= hoje; null se não existe")
        PlanoVigenteDto planoVigente,

        @Schema(description = "Sinais de atenção recentes do atleta (top 3)")
        List<SinalRecenteDto> sinaisRecentes,

        @Schema(description = "Sugestões de IA recentes do atleta (top 3)")
        List<SugestaoRecenteDto> sugestoesRecentes,

        @Schema(description = "Recordes pessoais do atleta")
        List<RecordeDto> recordes,

        @Schema(description = "Momento de geração deste perfil")
        Instant geradoEm,

        @Schema(description = "Campos que não carregaram por erro interno; null quando todos ok")
        List<String> avisos,

        @Schema(description = "Limiares fisiológicos inferidos por dados recentes; null quando limiares estão atualizados ou sem dados suficientes")
        LimiareisInferidosDto limiareisInferidos,

        @Schema(description = "Status de cobrança derivado das mensalidades em aberto (UP_TO_DATE/DUE_SOON/OVERDUE); ausente sem contrato ativo nem mensalidade em aberto. Nunca carrega valor.", example = "DUE_SOON")
        AthleteBillingStatus billingStatus,

        @Schema(description = "Próximo vencimento (menor em aberto, ou o próximo calculado); ausente junto com billingStatus", example = "2026-10-10")
        LocalDate nextDueDate,

        @Schema(description = "Treinos realizados dos últimos 7 dias, mais recente primeiro — inclui feedback pós-treino (RPE/sensações/comentário) quando registrado")
        List<RealizadoRecenteDto> realizadosRecentes,

        @Schema(description = "Melhor tempo contínuo por distância de referência (400m-10k), janela rolante de 42 dias — diferente de 'recordes' (PR de treino inteiro); pode faltar distância ou vir vazio se o atleta não tem integração intervals.icu ativa")
        List<MelhorEsforcoDto> melhoresEsforcos,

        @Schema(description = "Se o atleta tem integração intervals.icu ativa — distingue 'sem PRs ainda' (true, marcas vazias) de 'nunca conectou' (false)")
        boolean melhoresEsforcosIntegracaoConectada,

        @Schema(description = "Km realizados por semana (mesmas 8 semanas de aderenciaSemanal, contínuas) e nos últimos 7 dias vs. os 7 anteriores; ausente quando a consulta falha (ver avisos)")
        DistanceSummaryDto distanceSummary,

        @Schema(description = "Relógio informado no onboarding (marca informada, não confirmada); ausente sem perfil de onboarding, sem marca, ou quando a consulta falha (ver avisos)")
        RelogioDto relogio,

        @Schema(description = "Canal de envio de treinos ao relógio (intervals.icu ou Garmin), ativo ou revogado; ausente quando o atleta nunca conectou ou a consulta falha (ver avisos)")
        ConexaoCanalDto conexaoCanal
) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Conexão de canal mais recente do atleta")
    public record ConexaoCanalDto(

            @Schema(description = "Plataforma do canal", example = "GARMIN")
            FonteDados plataforma,

            @Schema(description = "Conexão ativa; false = revogada ou desconectada")
            boolean ativo,

            @Schema(description = "Atleta autorizou o envio de treinos ao relógio")
            boolean workoutImport,

            @Schema(description = "Atleta autorizou a leitura das atividades")
            boolean activityExport,

            @Schema(description = "Último erro de autenticação/sincronização, legível")
            String lastSyncError,

            @Schema(description = "Última atividade recebida pelo canal; ausente se nenhuma chegou ainda")
            Instant ultimaSincronizacao
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Relógio do atleta conforme o onboarding")
    public record RelogioDto(

            @Schema(description = "Marca do relógio", example = "APPLE")
            DispositivoMarca marca,

            @Schema(description = "Modelo em texto livre; ausente quando não informado", example = "Watch Ultra 2")
            String modelo
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Plano semanal mais recente com semanaFim >= hoje")
    public record PlanoVigenteDto(

            @Schema(description = "ID do plano")
            UUID planoId,

            @Schema(description = "Data de início da semana do plano")
            LocalDate semanaInicio,

            @Schema(description = "Data de fim da semana do plano")
            LocalDate semanaFim,

            @Schema(description = "Status de revisão do plano")
            PlanoReviewStatus reviewStatus,

            @Schema(description = "Treinos planejados da semana; lista vazia quando reviewStatus != APROVADO")
            List<TreinoPlanejadoResumoDto> treinos
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Treino realizado recente, com feedback do atleta quando registrado (athlete-training-loop, D3)")
    public record RealizadoRecenteDto(

            @Schema(description = "ID do treino realizado")
            UUID id,

            @Schema(description = "Data do treino")
            LocalDate dataTreino,

            @Schema(description = "Tipo do treino", example = "INTERVALADO")
            String tipoTreino,

            @Schema(description = "Origem do registro", example = "INTERVALS_ICU")
            FonteDados fonteDados,

            @Schema(description = "Modelo do dispositivo; ausente quando desconhecido", example = "Forerunner 970")
            String deviceName,

            @Schema(description = "Duração em minutos inteiros; ausente quando não disponível", example = "50")
            Integer duracaoMin,

            @Schema(description = "Distância em km; ausente quando não disponível", example = "12.5")
            Double distanciaKm,

            @Schema(description = "Percepção de esforço (1-10); ausente até o atleta registrar", example = "6")
            Integer percepcaoEsforco,

            @Schema(description = "TSS calculado do treino; ausente quando não disponível", example = "85")
            Integer tssCalculado,

            @Schema(description = "Sensações do treino; ausente quando não registradas")
            List<Sensacao> sensacoes,

            @Schema(description = "Comentário do atleta sobre o treino")
            String feedbackAtleta,

            @Schema(description = "Quando o feedback foi registrado; ausente = ainda não respondido")
            LocalDateTime feedbackRegistradoEm
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Resumo compacto de um treino planejado")
    public record TreinoPlanejadoResumoDto(

            @Schema(description = "ID do treino planejado")
            UUID id,

            @Schema(description = "Dia da semana", example = "SEGUNDA")
            String diaSemana,

            @Schema(description = "Tipo de treino", example = "CORRIDA_LEVE")
            String tipoTreino,

            @Schema(description = "Distância planejada em km; ausente quando o treino não prescreve distância",
                    example = "10.5")
            Double distanciaKm,

            @Schema(description = "Status de execução: PENDENTE, CONCLUIDO, REALIZADO, PERDIDO, PARCIAL, LIVRE",
                    example = "PENDENTE")
            String statusExecucao,

            @Schema(description = "Duração planejada em formato ISO-8601", example = "PT60M")
            String duracaoMin,

            @Schema(description = "Zona alvo do treino", example = "Z2")
            String zonaAlvo,

            @Schema(description = "Percepção de esforço esperada (1–10)", example = "6")
            Integer percepcaoEsforcoEsperada,

            @Schema(description = "TSS planejado/estimado do treino; ausente quando não calculado", example = "65")
            Integer tssPlanejado,

            @Schema(description = "Etapas do treino (aquecimento, esforço, recuperação, desaquecimento)")
            List<EtapaTreinoDto> etapas,

            @Schema(description = "Status de sincronização com canal externo (intervals.icu)", example = "SINCRONIZADO")
            String statusSincronizacao,

            @Schema(description = "Atleta tem conexão intervals.icu ativa")
            Boolean atletaConectadoIntervalsIcu,

            @Schema(description = "Atleta tem canal de treinos conectado (Garmin ou intervals.icu)")
            Boolean channelConnected,

            @Schema(description = "Motivo do erro ou do envio parcial, só em ERRO_VALIDACAO e SINCRONIZADO_PARCIAL; "
                    + "ausente nos demais status", example = "Etapa sem duração definida")
            String syncError,

            @Schema(description = "Envio ao canal em andamento (o reenvio responderia 409); o front desabilita o botão")
            Boolean syncInProgress,

            @Schema(description = "ID do treino realizado vinculado; ausente quando não há vínculo")
            UUID treinoRealizadoId,

            @Schema(description = "Ritmo alvo planejado", example = "5:30")
            String ritmoAlvo,

            @Schema(description = "Quando o treinador editou o treino depois da aprovação do plano; ausente se nunca editado",
                    example = "2026-11-04T15:00:00Z")
            Instant editedAfterApprovalAt,

            @Schema(description = "O treinador pode editar este treino agora: em revisão, sempre; em plano aprovado, só "
                    + "pendente, de hoje ou futuro no fuso do atleta, e o de hoje só sem relógio. O PATCH segue sendo a autoridade")
            Boolean editable,

            @Schema(description = "Por que o treino não é editável (NOT_PENDING, PROVA_VINCULADA, PAST_DAY, TODAY_ON_WATCH); "
                    + "fora de plano aprovado só o treino da prova é recusado", example = "TODAY_ON_WATCH")
            String editRejection
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Limiares fisiológicos inferidos por dados recentes dos últimos 30 dias")
    public record LimiareisInferidosDto(

            @Schema(description = "FC limiar estimado em bpm", example = "163")
            Integer fcLimiarEstimado,

            @Schema(description = "Pace limiar estimado formatado (mm:ss/km)", example = "4:45/km")
            String paceLimiarEstimadoFormatado,

            @Schema(description = "Confiança da inferência de FC")
            ConfiancaInferencia confiancaInferenciaFc,

            @Schema(description = "Confiança da inferência de pace")
            ConfiancaInferencia confiancaInferenciaPace,

            @Schema(description = "Fonte do paceLimiarEstimado: PROVA_REGISTRADA (derivado de uma prova real "
                    + "recente e válida) ou MEDIA_TREINOS (mediana do quintil mais rápido dos treinos); "
                    + "null se paceLimiarEstimado nunca foi calculado por esta lógica")
            FonteLimiarInferencia fonteLimiarEstimado,

            @Schema(description = "Data em que a inferência foi executada")
            LocalDate dataInferenciaLimiar
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Sinal de atenção recente para este atleta")
    public record SinalRecenteDto(

            @Schema(description = "Motivo da atenção", example = "FADIGA")
            MotivoAtencao motivo,

            @Schema(description = "Severidade do sinal", example = "ALTA")
            Severidade severidade,

            @Schema(description = "Momento de geração do sinal")
            Instant geradoEm,

            @Schema(description = "Ação sugerida ao treinador")
            String acaoSugerida,

            @Schema(description = "ID da sugestão associada; null se não há sugestão vinculada")
            UUID sugestaoId
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Sugestão de IA recente para este atleta")
    public record SugestaoRecenteDto(

            @Schema(description = "ID da sugestão")
            UUID id,

            @Schema(description = "Tipo da sugestão", example = "RECOVERY")
            TipoSugestao tipo,

            @Schema(description = "Status no ciclo de revisão", example = "PENDING")
            StatusSugestao status,

            @Schema(description = "Momento de criação da sugestão")
            Instant criadoEm
    ) {}
}
