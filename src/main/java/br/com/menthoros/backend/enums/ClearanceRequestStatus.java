package br.com.menthoros.backend.enums;

/** Estado do pedido de liberação; só existe em {@code CLEARANCE_REQUESTED}. */
public enum ClearanceRequestStatus {
    PENDING,
    CONFIRMED,
    DECLINED,
    CANCELLED
}
