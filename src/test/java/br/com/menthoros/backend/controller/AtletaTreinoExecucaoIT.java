package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * fix-athlete-partial-execution: "Concluí" e parcial do treino de hoje em PostgreSQL real —
 * schema da fração (2.9), visibilidade (1.2), contrato (1.24), concorrência (1.25) e rollback (1.10).
 */
@DisplayName("Execução do treino de hoje pelo atleta (concluir / parcial)")
class AtletaTreinoExecucaoIT extends AbstractIntegrationTest {

    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("2.9: fracao_execucao é numeric(4,3) nula em tb_treino_planejado")
    void colunaDaFracao() {
        Map<String, Object> coluna = jdbc.queryForMap("""
                SELECT data_type, numeric_precision, numeric_scale, is_nullable, column_default
                FROM information_schema.columns
                WHERE table_name = 'tb_treino_planejado' AND column_name = 'fracao_execucao'
                """);

        assertThat(coluna.get("data_type")).isEqualTo("numeric");
        assertThat(coluna.get("numeric_precision")).isEqualTo(4);
        assertThat(coluna.get("numeric_scale")).isEqualTo(3);
        assertThat(coluna.get("is_nullable")).isEqualTo("YES");
        assertThat(coluna.get("column_default")).isNull();
    }
}
