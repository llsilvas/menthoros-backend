-- =====================================================================
-- V127: Desfecho do bloco do atleta em tb_analise_workout (fix-analysis-block-reason, D1)
--
-- atleta_desfecho: o que aconteceu com o bloco do atleta na última análise concluída —
--   PUBLICADO (bloco gravado), BLOQUEADO (validador ou classificador; motivo em
--   atleta_bloqueado_motivo), VAZIO (bloco ausente ou incompleto), FALHA (gerador falhou ou
--   análise FAILED). Nula em PENDING e nas análises anteriores a esta migration (a leitura cai
--   na derivação antiga).
--
-- Aditiva, sem default e sem backfill. Rollback: reverter o código; a coluna fica inerte.
-- =====================================================================

ALTER TABLE tb_analise_workout
    ADD COLUMN IF NOT EXISTS atleta_desfecho VARCHAR(20) NULL;

ALTER TABLE tb_analise_workout
    ADD CONSTRAINT chk_analise_workout_atleta_desfecho CHECK (
        atleta_desfecho IS NULL OR atleta_desfecho IN ('PUBLICADO', 'BLOQUEADO', 'VAZIO', 'FALHA'));

DO $$
BEGIN
    RAISE NOTICE 'V127 - atleta_desfecho em tb_analise_workout';
END$$;
