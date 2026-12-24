package br.com.menthoros.backend.enums;

/**
 * Desfecho do bloco do atleta numa análise pós-treino (fix-analysis-block-reason, D1). É da
 * análise, não da execução do treino.
 */
public enum AtletaDesfecho {
    /** Bloco gravado e legível pelo atleta. */
    PUBLICADO,
    /** Retido pelo validador ou pelo classificador; o motivo fica em {@code atleta_bloqueado_motivo}. */
    BLOQUEADO,
    /** O modelo respondeu nada, ou um bloco incompleto. */
    VAZIO,
    /** O gerador do bloco falhou, ou a análise inteira terminou {@code FAILED}. */
    FALHA,
    /**
     * Derivado na leitura do treinador (D3.1): treino com RPE, fora da janela e sem análise.
     * Nunca gravado — o CHECK da V127 o recusa.
     */
    FORA_DA_JANELA
}
