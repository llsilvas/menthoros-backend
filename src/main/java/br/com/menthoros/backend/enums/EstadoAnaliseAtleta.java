package br.com.menthoros.backend.enums;

/**
 * Estado público da análise quando não há análise para mostrar ao atleta (fix-analysis-block-reason,
 * D2.1; Q3). "Em análise" continua sendo {@code status = PENDING}, sem estado.
 */
public enum EstadoAnaliseAtleta {
    /** Sem RPE, dentro da janela: o relato ("Como foi?") dispara a análise. */
    AGUARDANDO_RELATO,
    /** Bloqueado, vazio, falha, ou fora da janela: nunca diz qual, para não vazar motivo interno. */
    SEM_ANALISE
}
