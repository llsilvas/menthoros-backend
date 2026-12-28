-- =====================================================================
-- V129: cadastro minimo de atleta (add-athlete-minimum-registration)
--
-- requires_onboarding nasce false para os atletas atuais (so avisados) e
-- passa a ter default true: um insert que nao informe a coluna, como o do
-- backend anterior num rollback, tambem nasce pendente.
--
-- Os rascunhos de onboarding preenchidos pelo treinador e nao concluidos
-- sao apagados (DEC-21): sem a recusa por updatedAt, sobrescreveriam o
-- cadastro na conclusao.
--
-- Rollback: as colunas sao ignoradas pelo backend anterior; os rascunhos
-- apagados nao voltam.
-- =====================================================================

ALTER TABLE tb_atleta ALTER COLUMN objetivo DROP NOT NULL;

ALTER TABLE tb_atleta ADD COLUMN requires_onboarding BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE tb_atleta ALTER COLUMN requires_onboarding SET DEFAULT true;
ALTER TABLE tb_atleta ADD COLUMN registration_completed_at TIMESTAMPTZ;

DELETE FROM tb_perfil_onboarding_atleta WHERE status = 'RASCUNHO' AND preenchido_por_coach;
