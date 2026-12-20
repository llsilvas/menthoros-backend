package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** V124 (add-reopened-plan-derived-views, D1): colunas de captura, todas nulas, sem backfill. */
@Transactional
class DerivedReviewFieldsMigrationTest extends AbstractIntegrationTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Test
    @DisplayName("tb_treino_planejado ganha data_origem_revisao e distancia_aprovada_km, nullable")
    void colunasDoTreino() {
        assertThat(coluna("tb_treino_planejado", "data_origem_revisao"))
                .containsExactly("date", "YES");
        assertThat(coluna("tb_treino_planejado", "distancia_aprovada_km"))
                .containsExactly("numeric", "YES");
    }

    @Test
    @DisplayName("tb_plano_semanal ganha dias_origem_revisao varchar(100) nullable")
    void colunaDoPlano() {
        assertThat(coluna("tb_plano_semanal", "dias_origem_revisao"))
                .containsExactly("character varying", "YES");
        Number tamanho = (Number) entityManager.createNativeQuery("""
                SELECT character_maximum_length FROM information_schema.columns
                WHERE table_name = 'tb_plano_semanal' AND column_name = 'dias_origem_revisao'
                """).getSingleResult();
        assertThat(tamanho.intValue()).isEqualTo(100);
    }

    @Test
    @DisplayName("linhas existentes seguem sem valor nas colunas novas")
    void semBackfill() {
        Number comValor = (Number) entityManager.createNativeQuery("""
                SELECT (SELECT count(*) FROM tb_treino_planejado
                        WHERE data_origem_revisao IS NOT NULL OR distancia_aprovada_km IS NOT NULL)
                     + (SELECT count(*) FROM tb_plano_semanal WHERE dias_origem_revisao IS NOT NULL)
                """).getSingleResult();
        assertThat(comValor.longValue()).isZero();
    }

    private List<Object> coluna(String tabela, String nome) {
        Object[] linha = (Object[]) entityManager.createNativeQuery("""
                SELECT data_type, is_nullable FROM information_schema.columns
                WHERE table_name = :t AND column_name = :c
                """).setParameter("t", tabela).setParameter("c", nome).getSingleResult();
        return List.of((Object[]) linha);
    }
}
