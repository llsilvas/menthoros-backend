package br.com.menthoros.backend.dto.output;

import com.fasterxml.jackson.annotation.JsonInclude;
import br.com.menthoros.backend.entity.TempoEmZonas;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.PlanLinkState;
import br.com.menthoros.backend.enums.Sensacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;


@Schema(description = "Dados de saída de um treino realizado")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TreinoRealizadoOutputDto(
        @Schema(description = "Identificador único do treino realizado", example = "123e4567-e89b-12d3-a456-426614174004")
        UUID id,

        @Schema(description = "Data do treino", example = "2024-01-15")
        LocalDate dataTreino,

        @Schema(description = "Dia da semana", example = "SEGUNDA")
        DiaSemana diaSemana,

        @Schema(description = "Tipo do treino", example = "TREINO_LONGO")
        TipoTreino tipoTreino,

        @Schema(description = "Descrição detalhada do treino", example = "10km com progressão nos últimos 3km")
        String descricao,

        @Schema(description = "Zona alvo do treino", example = "z2-z3")
        String zonaAlvo,

        @Schema(description = "Duração do treino (formato: HH:MM:SS ou MM:SS)", example = "01:05:30")
        String duracaoMin,

        @Schema(description = "Distância em quilômetros", example = "10.8")
        Double distanciaKm,

        @Schema(description = "Ritmo alvo planejado", example = "5:30 min/km")
        String ritmoAlvo,

        @Schema(description = "Ritmo médio realizado", example = "5:45 min/km")
        String paceMedia,

        @Schema(description = "Elevação acumulada (ganho) em metros", example = "150")
        Integer elevacaoGanhoMetros,

        @Schema(description = "Elevação perdida (descida) em metros", example = "140")
        Integer elevacaoPerdaMetros,

        @Schema(description = "Observações gerais sobre o treino", example = "Condições climáticas favoráveis")
        String observacao,

        // ===== MÉTRICAS FISIOLÓGICAS =====

        @Schema(description = "Frequência cardíaca média (bpm)", example = "152")
        Integer fcMedia,

        @Schema(description = "Frequência cardíaca máxima (bpm)", example = "178")
        Integer fcMax,

        @Schema(description = "Cadência média em passos por minuto", example = "170")
        Integer cadenciaMedia,

        @Schema(description = "Potência média em watts", example = "245")
        Integer potenciaMedia,

        @Schema(description = "Velocidade média em km/h", example = "12.5")
        Double velocidadeMedia,

        @Schema(description = "Percepção de esforço (1-10)", example = "8")
        Integer percepcaoEsforco,

        @Schema(description = "TSS calculado do treino", example = "85")
        Integer tssCalculado,

        @Schema(description = "Método usado para calcular TSS", example = "FC")
        String metodoCalculoTss,

        @Schema(description = "Intensidade real (IF)", example = "0.85")
        Double intensidadeReal,

        @Schema(description = "Running dynamics da sessão (GCT, equilíbrio, passada, oscilação, proporção "
                        + "vertical, temperatura, tempo em movimento, calorias)")
        RunningDynamicsOutputDto runningDynamics,

        @Schema(description = "Decoupling aeróbico Pa:HR (% de queda de eficiência da 1ª p/ 2ª metade); "
                        + "null quando não aplicável (esforço não contínuo ou dados insuficientes). "
                        + "Campo legado — o envelope 'decoupling' traz o mesmo valor com proveniência",
                example = "4.2")
        Double decouplingPercentual,

        @Schema(description = "Envelope do decoupling com Pw:HR, proveniência e motivos de null por métrica")
        DecouplingResultadoDto decoupling,

        @Schema(description = "Série de eficiência por volta — presente apenas no endpoint de detalhe do treino")
        LapEfficiencySeriesDto serieEficiencia,

        // ===== FEEDBACK DO ATLETA =====

        @Schema(description = "Comentário sobre o treino", example = "Treino intenso, últimos 2km foram difíceis")
        String feedbackAtleta,

        @Schema(description = "Qualidade do sono na noite anterior (1-10)", example = "7")
        Integer qualidadeSonoNoiteAnterior,

        @Schema(description = "Nível de estresse antes do treino (1-10)", example = "5")
        Integer nivelEstresse,

        // ===== CAMPOS DE CALIBRACAO (V62) =====

        @Schema(description = "Nível de dor percebido pelo atleta (1-10)", example = "3")
        Integer nivelDor,

        @Schema(description = "Nível de fadiga percebido pelo atleta (1-10)", example = "4")
        Integer nivelFadiga,

        @Schema(description = "Nível de recuperação percebido pelo atleta (1-10)", example = "6")
        Integer nivelRecuperacao,

        // ===== METADADOS =====

        @Schema(description = "Fonte dos dados", example = "GARMIN")
        FonteDados fonteDados,

        @Schema(description = "Modelo do dispositivo informado pela fonte; ausente quando desconhecido", example = "Forerunner 970")
        String deviceName,

        @Schema(description = "Se o treino tem trajeto GPS disponível em GET /me/realizados/{id}/trajeto", example = "true")
        boolean temTrajeto,

        @Schema(description = "Se o treino foi na esteira, só com evidência positiva da fonte (.fit subSport TREADMILL ou intervals.icu Treadmill)", example = "false")
        boolean esteira,

        @Schema(description = "Status do treino", example = "CONCLUIDO")
        TreinoExecucaoStatus status,

        @Schema(description = "ID externo (referência em sistema de terceiros)", example = "garmin-12345678")
        String externalId,

        // ===== ETAPAS REALIZADAS =====

        @Schema(description = "Etapas detalhadas do treino realizado")
        List<EtapaRealizadaOutputDto> etapasRealizadas,

        // ===== ANÁLISE ESTRUTURAL =====

        @Schema(description = "Sugestão de reclassificação do tipo de treino gerada por análise estrutural das etapas (opcional, apenas quando houver divergência detectada)")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        SugestaoReclassificacaoDto sugestaoReclassificacao,

        // ===== FEEDBACK PÓS-TREINO (D3, athlete-training-loop) =====

        @Schema(description = "Sensações do treino, lista fechada", example = "[\"PERNAS_PESADAS\"]")
        List<Sensacao> sensacoes,

        @Schema(description = "Quando o feedback foi registrado; ausente = 'Como foi?' ainda não respondido")
        LocalDateTime feedbackRegistradoEm,

        // ===== EXECUÇÃO (coach-ver-treino-realizado, D3) =====

        @Schema(description = "Velocidade máxima da sessão em km/h", example = "12.19")
        Double velocidadeMaxKmh,

        @Schema(description = "Temperatura mínima da sessão em °C", example = "19.0")
        Double temperaturaMinC,

        @Schema(description = "Temperatura máxima da sessão em °C", example = "27.0")
        Double temperaturaMaxC,

        @Schema(description = "Tempo total decorrido em segundos, incluindo pausas", example = "6032")
        Integer elapsedTimeSeg,

        @Schema(description = "Tempo em cada zona de FC, com os limites vigentes no import; ausente quando "
                        + "não há amostras de FC ou o atleta não tem zonas confiáveis")
        TempoEmZonas tempoEmZonas,

        @Schema(description = "Vínculo da atividade com o treino planejado, só na lista do atleta "
                        + "(GET /api/v1/atletas/me/treinos); ausente quando não há o que mostrar e em todas as outras respostas")
        PlanLink planLink
) {

    /**
     * Vínculo da atividade com o planejado, na leitura do atleta (fix-athlete-activity-link-visibility, D6).
     * {@code UNLINKED} não traz data nem tipo; o estado interno de conciliação nunca entra aqui (A7).
     */
    @Schema(description = "Vínculo da atividade com o treino planejado")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PlanLink(
            @Schema(description = "LINKED: vinculada a um planejado visível; UNLINKED: não vinculada em dia com treino planejado", example = "LINKED")
            PlanLinkState state,
            @Schema(description = "Data do treino planejado (só em LINKED)", example = "2026-12-22")
            LocalDate plannedDate,
            @Schema(description = "Tipo do treino planejado (só em LINKED)", example = "CONTINUO")
            TipoTreino plannedType
    ) {}

    /** Antes de {@code planLink} (fix-athlete-activity-link-visibility, D6) — o mapper e os testes posicionais seguem sem o campo. */
    public TreinoRealizadoOutputDto(UUID id,
                                    LocalDate dataTreino,
                                    DiaSemana diaSemana,
                                    TipoTreino tipoTreino,
                                    String descricao,
                                    String zonaAlvo,
                                    String duracaoMin,
                                    Double distanciaKm,
                                    String ritmoAlvo,
                                    String paceMedia,
                                    Integer elevacaoGanhoMetros,
                                    Integer elevacaoPerdaMetros,
                                    String observacao,
                                    Integer fcMedia,
                                    Integer fcMax,
                                    Integer cadenciaMedia,
                                    Integer potenciaMedia,
                                    Double velocidadeMedia,
                                    Integer percepcaoEsforco,
                                    Integer tssCalculado,
                                    String metodoCalculoTss,
                                    Double intensidadeReal,
                                    RunningDynamicsOutputDto runningDynamics,
                                    Double decouplingPercentual,
                                    DecouplingResultadoDto decoupling,
                                    LapEfficiencySeriesDto serieEficiencia,
                                    String feedbackAtleta,
                                    Integer qualidadeSonoNoiteAnterior,
                                    Integer nivelEstresse,
                                    Integer nivelDor,
                                    Integer nivelFadiga,
                                    Integer nivelRecuperacao,
                                    FonteDados fonteDados,
                                    String deviceName,
                                    boolean temTrajeto,
                                    boolean esteira,
                                    TreinoExecucaoStatus status,
                                    String externalId,
                                    List<EtapaRealizadaOutputDto> etapasRealizadas,
                                    SugestaoReclassificacaoDto sugestaoReclassificacao,
                                    List<Sensacao> sensacoes,
                                    LocalDateTime feedbackRegistradoEm,
                                    Double velocidadeMaxKmh,
                                    Double temperaturaMinC,
                                    Double temperaturaMaxC,
                                    Integer elapsedTimeSeg,
                                    TempoEmZonas tempoEmZonas) {
        this(id, dataTreino, diaSemana, tipoTreino, descricao, zonaAlvo, duracaoMin, distanciaKm, ritmoAlvo, paceMedia, elevacaoGanhoMetros, elevacaoPerdaMetros, observacao, fcMedia, fcMax, cadenciaMedia, potenciaMedia, velocidadeMedia, percepcaoEsforco, tssCalculado, metodoCalculoTss, intensidadeReal, runningDynamics, decouplingPercentual, decoupling, serieEficiencia, feedbackAtleta, qualidadeSonoNoiteAnterior, nivelEstresse, nivelDor, nivelFadiga, nivelRecuperacao, fonteDados, deviceName, temTrajeto, esteira, status, externalId, etapasRealizadas, sugestaoReclassificacao, sensacoes, feedbackRegistradoEm, velocidadeMaxKmh, temperaturaMinC, temperaturaMaxC, elapsedTimeSeg, tempoEmZonas, null);
    }

    /** Cópia com o vínculo; só a lista do atleta preenche (D6). */
    public TreinoRealizadoOutputDto withPlanLink(PlanLink planLink) {
        return new TreinoRealizadoOutputDto(id, dataTreino, diaSemana, tipoTreino, descricao, zonaAlvo, duracaoMin, distanciaKm, ritmoAlvo, paceMedia, elevacaoGanhoMetros, elevacaoPerdaMetros, observacao, fcMedia, fcMax, cadenciaMedia, potenciaMedia, velocidadeMedia, percepcaoEsforco, tssCalculado, metodoCalculoTss, intensidadeReal, runningDynamics, decouplingPercentual, decoupling, serieEficiencia, feedbackAtleta, qualidadeSonoNoiteAnterior, nivelEstresse, nivelDor, nivelFadiga, nivelRecuperacao, fonteDados, deviceName, temTrajeto, esteira, status, externalId, etapasRealizadas, sugestaoReclassificacao, sensacoes, feedbackRegistradoEm, velocidadeMaxKmh, temperaturaMinC, temperaturaMaxC, elapsedTimeSeg, tempoEmZonas, planLink);
    }


    /** Antes de {@code esteira} (add-activity-treadmill-flag, D5) — mantém os testes que constroem o record posicionalmente. */
    public TreinoRealizadoOutputDto(UUID id,
                                    LocalDate dataTreino,
                                    DiaSemana diaSemana,
                                    TipoTreino tipoTreino,
                                    String descricao,
                                    String zonaAlvo,
                                    String duracaoMin,
                                    Double distanciaKm,
                                    String ritmoAlvo,
                                    String paceMedia,
                                    Integer elevacaoGanhoMetros,
                                    Integer elevacaoPerdaMetros,
                                    String observacao,
                                    Integer fcMedia,
                                    Integer fcMax,
                                    Integer cadenciaMedia,
                                    Integer potenciaMedia,
                                    Double velocidadeMedia,
                                    Integer percepcaoEsforco,
                                    Integer tssCalculado,
                                    String metodoCalculoTss,
                                    Double intensidadeReal,
                                    RunningDynamicsOutputDto runningDynamics,
                                    Double decouplingPercentual,
                                    DecouplingResultadoDto decoupling,
                                    LapEfficiencySeriesDto serieEficiencia,
                                    String feedbackAtleta,
                                    Integer qualidadeSonoNoiteAnterior,
                                    Integer nivelEstresse,
                                    Integer nivelDor,
                                    Integer nivelFadiga,
                                    Integer nivelRecuperacao,
                                    FonteDados fonteDados,
                                    String deviceName,
                                    boolean temTrajeto,
                                    TreinoExecucaoStatus status,
                                    String externalId,
                                    List<EtapaRealizadaOutputDto> etapasRealizadas,
                                    SugestaoReclassificacaoDto sugestaoReclassificacao,
                                    List<Sensacao> sensacoes,
                                    LocalDateTime feedbackRegistradoEm,
                                    Double velocidadeMaxKmh,
                                    Double temperaturaMinC,
                                    Double temperaturaMaxC,
                                    Integer elapsedTimeSeg,
                                    TempoEmZonas tempoEmZonas) {
        this(id, dataTreino, diaSemana, tipoTreino, descricao, zonaAlvo, duracaoMin, distanciaKm, ritmoAlvo,
                paceMedia, elevacaoGanhoMetros, elevacaoPerdaMetros, observacao, fcMedia, fcMax, cadenciaMedia,
                potenciaMedia, velocidadeMedia, percepcaoEsforco, tssCalculado, metodoCalculoTss, intensidadeReal,
                runningDynamics, decouplingPercentual, decoupling, serieEficiencia, feedbackAtleta,
                qualidadeSonoNoiteAnterior, nivelEstresse, nivelDor, nivelFadiga, nivelRecuperacao, fonteDados,
                deviceName, temTrajeto, false, status, externalId, etapasRealizadas, sugestaoReclassificacao, sensacoes,
                feedbackRegistradoEm, velocidadeMaxKmh, temperaturaMinC, temperaturaMaxC, elapsedTimeSeg, tempoEmZonas);
    }

    /** Antes de {@code temTrajeto} (add-activity-gps-trace) — mantém os testes que constroem o record posicionalmente. */
    public TreinoRealizadoOutputDto(UUID id, LocalDate dataTreino, DiaSemana diaSemana, TipoTreino tipoTreino,
                                    String descricao, String zonaAlvo, String duracaoMin, Double distanciaKm,
                                    String ritmoAlvo, String paceMedia, Integer elevacaoGanhoMetros,
                                    Integer elevacaoPerdaMetros, String observacao, Integer fcMedia, Integer fcMax,
                                    Integer cadenciaMedia, Integer potenciaMedia, Double velocidadeMedia,
                                    Integer percepcaoEsforco, Integer tssCalculado, String metodoCalculoTss,
                                    Double intensidadeReal, RunningDynamicsOutputDto runningDynamics,
                                    Double decouplingPercentual, DecouplingResultadoDto decoupling,
                                    LapEfficiencySeriesDto serieEficiencia, String feedbackAtleta,
                                    Integer qualidadeSonoNoiteAnterior, Integer nivelEstresse, Integer nivelDor,
                                    Integer nivelFadiga, Integer nivelRecuperacao, FonteDados fonteDados,
                                    String deviceName, TreinoExecucaoStatus status, String externalId,
                                    List<EtapaRealizadaOutputDto> etapasRealizadas,
                                    SugestaoReclassificacaoDto sugestaoReclassificacao, List<Sensacao> sensacoes,
                                    LocalDateTime feedbackRegistradoEm, Double velocidadeMaxKmh,
                                    Double temperaturaMinC, Double temperaturaMaxC, Integer elapsedTimeSeg,
                                    TempoEmZonas tempoEmZonas) {
        this(id, dataTreino, diaSemana, tipoTreino, descricao, zonaAlvo, duracaoMin, distanciaKm, ritmoAlvo,
                paceMedia, elevacaoGanhoMetros, elevacaoPerdaMetros, observacao, fcMedia, fcMax, cadenciaMedia,
                potenciaMedia, velocidadeMedia, percepcaoEsforco, tssCalculado, metodoCalculoTss, intensidadeReal,
                runningDynamics, decouplingPercentual, decoupling, serieEficiencia, feedbackAtleta,
                qualidadeSonoNoiteAnterior, nivelEstresse, nivelDor, nivelFadiga, nivelRecuperacao, fonteDados,
                deviceName, false, false, status, externalId, etapasRealizadas, sugestaoReclassificacao, sensacoes,
                feedbackRegistradoEm, velocidadeMaxKmh, temperaturaMinC, temperaturaMaxC, elapsedTimeSeg,
                tempoEmZonas);
    }
}
