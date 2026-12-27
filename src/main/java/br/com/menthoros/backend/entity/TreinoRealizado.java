package br.com.menthoros.backend.entity;

import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.ReconciliationStatus;
import br.com.menthoros.backend.enums.Sensacao;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "tb_treino_realizado",
        indexes = {
                @Index(name = "idx_realizado_atleta_data", columnList = "atleta_id,data_treino"),
                @Index(name = "idx_realizado_data", columnList = "data_treino")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class TreinoRealizado extends TreinoBase{

    @Column(name = "tss_calculado")
    private Integer tssCalculado; // TSS real calculado

    @Column(name = "metodo_calculo_tss")
    private String metodoCalculoTss; // "FC", "PACE", "RPE"

    @Column(name = "fc_media")
    private Integer fcMedia;

    @Column(name = "fc_maxima_treino")
    private Integer fcMax;

    @JdbcTypeCode(SqlTypes.INTERVAL_SECOND)
    @Column(name = "pace_media")
    private Duration paceMedia; // min/km

    @Column(name = "velocidade_media")
    private Double velocidadeMedia; // km/h

    @Column(name = "cadencia_media")
    private Integer cadenciaMedia; // passos por minuto

    @Column(name = "potencia_media")
    private Integer potenciaMedia; // watts

    @Column(name = "percepcao_esforco")
    private Integer percepcaoEsforco; // RPE 1-10

    @Column(name = "intensidade_real")
    private Double intensidadeReal; // IF calculado

    // ===== FEEDBACK DO ATLETA =====

    @Column(name = "feedback_atleta", length = 1000)
    private String feedbackAtleta;

    // EAGER, de propósito (e ao contrário de diasDisponiveis/etapasRealizadas): TreinoRealizado é
    // serializado para DTO em caminhos de ingestão (.fit, Strava, intervals.icu) que não garantem
    // sessão Hibernate aberta — LAZY aqui produz LazyInitializationException fora de transação.
    // `Set`, não `List`: o EntityGraph que carrega esta coleção junto com `etapasRealizadas` (ver
    // TreinoRealizadoRepository) não pode fazer join fetch de duas List/bag na mesma query
    // (MultipleBagFetchException) — e sensação não tem ordem que importe, então Set é o tipo certo,
    // não um contorno.
    @ElementCollection(fetch = FetchType.EAGER)
    @Enumerated(EnumType.STRING)
    @CollectionTable(name = "tb_treino_realizado_sensacao", joinColumns = @JoinColumn(name = "treino_realizado_id"))
    @Column(name = "sensacao")
    private Set<Sensacao> sensacoes;

    /** "Como foi?" completo ⇔ este campo não é nulo — nunca RPE/comentário isolados (D3). */
    @Column(name = "feedback_registrado_em")
    private LocalDateTime feedbackRegistradoEm;

    @Column(name = "qualidade_sono_noite_anterior")
    private Integer qualidadeSonoNoiteAnterior; // 1-10

    @Column(name = "nivel_estresse")
    private Integer nivelEstresse; // 1-10

    // ===== CAMPOS DE CALIBRACAO (V62) =====

    @Column(name = "nivel_dor")
    private Integer nivelDor; // 1-10

    @Column(name = "nivel_fadiga")
    private Integer nivelFadiga; // 1-10

    @Column(name = "nivel_recuperacao")
    private Integer nivelRecuperacao; // 1-10

    @Enumerated(EnumType.STRING)
    @Column(name = "fonte_dados")
    private FonteDados fonteDados;

    @Enumerated(EnumType.STRING)
    private TreinoExecucaoStatus status;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "atleta_id", nullable = false)
    private Atleta atleta;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "treino_planejado_id")
    private TreinoPlanejado treinoPlanejado;

    @ManyToOne(fetch = FetchType.LAZY)
    private PlanoSemanal planoSemanal;

    @OneToMany(mappedBy = "treinoRealizado", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("ordem ASC")
    private List<EtapaRealizada> etapasRealizadas = new ArrayList<>();

    @Column(name = "external_id")
    private String externalId;

    // ===== CAMPOS STRAVA (V13) =====

    @Enumerated(EnumType.STRING)
    @Column(name = "status_sincronizacao", length = 50)
    private StatusSincronizacao statusSincronizacao;

    @Column(name = "sincronizado_em")
    private Instant sincronizadoEm;

    @Column(name = "url_externo", length = 500)
    private String urlExterno;

    @Column(name = "metadados_sincronizacao", columnDefinition = "TEXT")
    private String metadadosSincronizacao;

    @Column(name = "elapsed_time_seg")
    private Integer elapsedTimeSeg;

    @Column(name = "suffer_score")
    private Integer sufferScore;

    @Column(name = "device_name", length = 200)
    private String deviceName;

    /**
     * Trajeto GPS simplificado, JSON de {@code GpsTracePayload} (add-activity-gps-trace, D2).
     * Nulo sem GPS ou em treino anterior à V113. String como em
     * {@link RaceProjectionSnapshot#getProjectionsJson()}: a entidade não desserializa.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "gps_trace", columnDefinition = "jsonb")
    private String gpsTrace;

    /** Corrida na esteira, só com evidência positiva da fonte (add-activity-treadmill-flag, D2). */
    @Column(name = "esteira", nullable = false)
    private boolean esteira;

    @Column(name = "gear_name", length = 200)
    private String gearName;

    // ===== CAMPOS RECONCILIAÇÃO (V17) =====

    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status")
    private ReconciliationStatus reconciliationStatus;

    @Column(name = "treino_planejado_id", insertable = false, updatable = false)
    private UUID treinoPlanejadoId;

    @Column(name = "reconciliation_score", precision = 3, scale = 2)
    private BigDecimal reconciliationScore;

    @Column(name = "reconciliation_reason_code")
    private String reconciliationReasonCode;

    @Column(name = "reconciled_at")
    private Instant reconciledAt;

    @Column(name = "reconciled_by")
    private String reconciledBy;

    // ===== CAMPOS RUNNING DYNAMICS (V53) =====

    @Column(name = "gct_medio_ms")
    private Integer gctMedioMs;

    @Column(name = "gct_equilibrio_pct", precision = 4, scale = 1)
    private BigDecimal gctEquilibrioPct; // % do pé esquerdo (convenção Garmin)

    @Column(name = "passada_media_m", precision = 4, scale = 2)
    private BigDecimal passadaMediaM;

    @Column(name = "oscilacao_vertical_cm", precision = 4, scale = 1)
    private BigDecimal oscilacaoVerticalCm;

    @Column(name = "proporcao_vertical_pct", precision = 4, scale = 1)
    private BigDecimal proporcaoVerticalPct;

    @Column(name = "temperatura_media_c", precision = 4, scale = 1)
    private BigDecimal temperaturaMediaC;

    @JdbcTypeCode(SqlTypes.INTERVAL_SECOND)
    @Column(name = "tempo_movimento")
    private Duration tempoMovimento;

    @Column(name = "calorias")
    private Integer calorias;

    // ===== EXECUÇÃO (V111, coach-ver-treino-realizado) =====

    @Column(name = "velocidade_max_kmh", precision = 5, scale = 2)
    private BigDecimal velocidadeMaxKmh;

    @Column(name = "temperatura_min_c", precision = 4, scale = 1)
    private BigDecimal temperaturaMinC;

    @Column(name = "temperatura_max_c", precision = 4, scale = 1)
    private BigDecimal temperaturaMaxC;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "tempo_em_zonas", columnDefinition = "jsonb")
    private TempoEmZonas tempoEmZonas;

    /**
     * Verifica se treino foi mais difícil que esperado
     */
    public boolean foiMaisDificilQueEsperado() {
        if (treinoPlanejado == null ||
                treinoPlanejado.getPercepcaoEsforcoEsperada() == null ||
                percepcaoEsforco == null) {
            return false;
        }

        return percepcaoEsforco > treinoPlanejado.getPercepcaoEsforcoEsperada() + 1;
    }

    /**
     * Tipo do treino para fins de decisão de planejamento: a prescrição do coach prevalece
     * sobre o {@code tipoTreino} do realizado quando existe vínculo com um planejado.
     *
     * <p>O {@code tipoTreino} de um realizado vindo de integração é inferido por heurística de
     * duração e FC ({@code StravaActivityServiceImpl.inferTipoTreino},
     * {@code IntervalsIcuActivityMapper.inferTipoTreino}) — um longão de menos de 90min com FC
     * acima do limiar é classificado como {@code TEMPO_RUN}. A reconciliação vincula o realizado
     * ao planejado mas não corrige o tipo, de propósito: sobrescrevê-lo apagaria o sinal de
     * divergência que o {@code TipoTreinoConsistenciaValidator} detecta.
     *
     * <p>Use este acessor onde a pergunta é "o atleta cumpriu a sessão do tipo X que foi
     * prescrita?" (progressão, elegibilidade, prompts do planejador). Use {@code getTipoTreino()}
     * onde a pergunta é sobre o que de fato foi executado (TSS, decoupling, inferência de limiar,
     * matching de reconciliação).
     */
    public TipoTreino getTipoTreinoEfetivo() {
        if (treinoPlanejado != null && treinoPlanejado.getTipoTreino() != null) {
            return treinoPlanejado.getTipoTreino();
        }
        return getTipoTreino();
    }

    /**
     * "Treino que conta" (design.md D8, `ingestao-treino-realizado`) — {@code CANCELADO} nunca
     * conta na carga; {@code NULL} conta (estado normal dos caminhos FIT e manual, que não
     * escrevem {@code statusSincronizacao}). Fonte única deste predicado em Java — os produtores
     * fora do TSB que já carregam a entidade inteira (`CoachDashboardServiceImpl`,
     * `TreinoServiceImpl.getResumoSemanal`, `RaceProjectionServiceImpl`, `InjuryRiskEvaluator`)
     * filtram por aqui em vez de duplicar a condição; `TsbService`/`TreinoRealizadoRepository`
     * usam a versão em JPQL (`findQueContamByAtletaIdAndDataTreino`) pelo mesmo motivo que
     * motivou o predicado em primeiro lugar — não trazer os cancelados do banco.
     */
    public boolean contaNaCarga() {
        return statusSincronizacao == null || statusSincronizacao != StatusSincronizacao.CANCELADO;
    }

    /**
     * Calcula diferença entre TSS planejado vs realizado
     */
    public Integer getDiferencaTss() {
        if (treinoPlanejado == null ||
                treinoPlanejado.getTssPlanejado() == null ||
                tssCalculado == null) {
            return null;
        }

        return tssCalculado - treinoPlanejado.getTssPlanejado();
    }

    @PrePersist
    private void prePersist() {
        if (this.getTenantId() == null && this.planoSemanal != null && this.planoSemanal.getAssessoria() != null) {
            this.setTenantId(this.planoSemanal.getAssessoria().getId());
        }
        if (this.getTenantId() == null && this.atleta != null && this.atleta.getAssessoria() != null) {
            this.setTenantId(this.atleta.getAssessoria().getId());
        }
        if(this.getCriadoEm() == null) {
            this.setCriadoEm(LocalDateTime.now());
        }
        this.setAtualizadoEm(LocalDateTime.now());
    }

    @PreUpdate
    private void preUpdate() {
        this.setAtualizadoEm(LocalDateTime.now());
    }


    /** Humano marcou a atividade como fora do plano: nem o "Concluí" nem a proposta de parcial a usam. */
    public boolean isHumanMarkedUnplanned() {
        return reconciliationStatus == br.com.menthoros.backend.enums.ReconciliationStatus.NAO_PLANEJADO
                && !"SYSTEM".equals(reconciledBy);
    }
}
