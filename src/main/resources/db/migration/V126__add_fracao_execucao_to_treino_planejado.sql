-- =====================================================================
-- V126: Fração executada do treino planejado em PARCIAL (fix-athlete-partial-execution, D10)
--
-- fracao_execucao: declarada pelo atleta ao concluir parte do treino (etapas concluídas ÷ etapas,
--   ou duração feita ÷ prescrita). Nula fora de PARCIAL e quando o prescrito é zero.
--
-- Aditiva, sem default e sem backfill. Rollback: a coluna pode ficar (o código anterior não a lê).
-- =====================================================================

ALTER TABLE tb_treino_planejado
    ADD COLUMN IF NOT EXISTS fracao_execucao NUMERIC(4,3) NULL;

DO $$
BEGIN
    RAISE NOTICE 'V126 - fracao_execucao em tb_treino_planejado';
END$$;
