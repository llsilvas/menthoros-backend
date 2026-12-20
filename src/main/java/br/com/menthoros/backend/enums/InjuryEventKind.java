package br.com.menthoros.backend.enums;

/** Tipo do evento da trilha de lesão ({@code tb_injury_event.kind}). */
public enum InjuryEventKind {
    REPORTED,
    CLEARANCE_REQUESTED,
    CLEARED,
    CLEARANCE_DECLINED,
    ACKNOWLEDGED
}
