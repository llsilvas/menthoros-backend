-- =====================================================================
-- V124: Captura do aprovado durante a reabertura (add-reopened-plan-derived-views, D1)
--
-- tb_treino_planejado.data_origem_revisao / distancia_aprovada_km: data e distância aprovadas do
--   treino, capturadas antes da primeira escrita oculta; a aprovação zera.
-- tb_plano_semanal.dias_origem_revisao: CSV de datas ISO (até 7) dos dias de origem, fora do alcance
--   da remoção de treino pela prova; a aprovação zera.
--
-- Aditiva, todas nulas: linhas existentes ficam como estão. Sem backfill.
-- Rollback: as colunas podem ficar (o código anterior não as lê).
-- =====================================================================

ALTER TABLE tb_treino_planejado
    ADD COLUMN IF NOT EXISTS data_origem_revisao DATE,
    ADD COLUMN IF NOT EXISTS distancia_aprovada_km NUMERIC(10, 3);

ALTER TABLE tb_plano_semanal
    ADD COLUMN IF NOT EXISTS dias_origem_revisao VARCHAR(100);

DO $$
BEGIN
    RAISE NOTICE 'V124 - captura do aprovado em tb_treino_planejado e tb_plano_semanal';
END$$;
