-- =====================================================================
-- V123: Treino em revisão durante a reabertura do plano (add-reopened-plan-workout-freeze, D1)
--
-- revisao_pendente: escrita do treinador em treino de plano reaberto liga; a aprovação desliga.
--   Enquanto ligado, o treino some das superfícies do atleta.
--
-- Aditiva, com default: linhas existentes ficam visíveis como hoje. Sem backfill.
-- Rollback: a coluna pode ficar (o código anterior não a lê).
-- =====================================================================

ALTER TABLE tb_treino_planejado
    ADD COLUMN IF NOT EXISTS revisao_pendente BOOLEAN NOT NULL DEFAULT FALSE;

DO $$
BEGIN
    RAISE NOTICE 'V123 - revisao_pendente em tb_treino_planejado';
END$$;
