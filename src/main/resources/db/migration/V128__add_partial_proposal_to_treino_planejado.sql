-- Proposta de parcial a partir de atividade importada (add-imported-activity-partial-proposal, D4).
ALTER TABLE tb_treino_planejado
    ADD COLUMN partial_proposal_shown_at TIMESTAMPTZ,
    ADD COLUMN partial_proposal_dismissed_at TIMESTAMPTZ,
    ADD COLUMN partial_confirmed_at TIMESTAMPTZ;
