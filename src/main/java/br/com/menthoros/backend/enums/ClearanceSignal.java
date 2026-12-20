package br.com.menthoros.backend.enums;

/** Sinal do atleta num pedido de liberação; nunca altera a carga, só entra na fila do treinador. */
public enum ClearanceSignal {
    SEM_DOR,
    LIBERADO_MEDICO
}
