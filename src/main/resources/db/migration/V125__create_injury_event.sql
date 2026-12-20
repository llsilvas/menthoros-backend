-- =====================================================================
-- V125: Trilha de lesão e pedido de liberação (add-injury-clearance-flow, D1)
--
-- tb_injury_event: append-only. Guarda quem fez, quando, e o pedido do atleta; o estado da lesão
--   continua em tb_atleta (tem_lesao, descricao_lesao, data_ultima_lesao, historico_lesoes).
-- request_status só existe em CLEARANCE_REQUESTED e é a única coluna que muda depois do insert.
-- created_at usa clock_timestamp(), não NOW(): NOW() é o início da transação e mais de um evento é
--   gravado na mesma transação (a ordem do episódio e do índice é por created_at).
-- uk_injury_event_pending: um pedido PENDING por atleta.
--
-- Aditiva: tabela nova, sem backfill. ON DELETE CASCADE: a exclusão do atleta leva a trilha junto.
-- Rollback: a tabela pode ficar (o código anterior não a lê); o DROP não é necessário.
-- =====================================================================

CREATE TABLE IF NOT EXISTS tb_injury_event (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    athlete_id UUID NOT NULL REFERENCES tb_atleta(id) ON DELETE CASCADE,
    kind VARCHAR(30) NOT NULL CHECK (kind IN
        ('REPORTED', 'CLEARANCE_REQUESTED', 'CLEARED', 'CLEARANCE_DECLINED', 'ACKNOWLEDGED')),
    author_role VARCHAR(10) NOT NULL CHECK (author_role IN ('ATHLETE', 'COACH')),
    author_user_id UUID NOT NULL,
    signal VARCHAR(20) CHECK (signal IN ('SEM_DOR', 'LIBERADO_MEDICO')),
    text VARCHAR(500),
    request_status VARCHAR(20) CHECK (request_status IN ('PENDING', 'CONFIRMED', 'DECLINED', 'CANCELLED')),
    resolved_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT ck_injury_event_request_status
        CHECK ((kind = 'CLEARANCE_REQUESTED') = (request_status IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_injury_event_tenant_athlete
    ON tb_injury_event(tenant_id, athlete_id, created_at DESC);

CREATE UNIQUE INDEX IF NOT EXISTS uk_injury_event_pending
    ON tb_injury_event(athlete_id) WHERE request_status = 'PENDING';

DO $$
BEGIN
    RAISE NOTICE 'V125 - trilha de lesao em tb_injury_event';
END$$;
