package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V127 — {@code tb_analise_workout.atleta_desfecho} (fix-analysis-block-reason, D1): CHECK com os
 * quatro desfechos gravados e nulo permitido (PENDING e análise anterior à migration).
 *
 * <p>Nível SQL de propósito: o que está sob teste é a coluna e o CHECK, não o mapeamento.</p>
 */
@DisplayName("V127 tb_analise_workout.atleta_desfecho: aceita os quatro desfechos e nulo")
class AnaliseWorkoutDesfechoMigrationIT extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    private int inserirAnalise(String desfecho) {
        return jdbc.update("""
                INSERT INTO tb_analise_workout (treino_realizado_id, tenant_id, status, atleta_desfecho)
                VALUES (?, ?, 'COMPLETED', ?)
                """, UUID.randomUUID(), UUID.randomUUID(), desfecho);
    }

    @ParameterizedTest(name = "aceita {0}")
    @ValueSource(strings = {"PUBLICADO", "BLOQUEADO", "VAZIO", "FALHA"})
    void aceitaDesfechoGravado(String desfecho) {
        assertThat(inserirAnalise(desfecho)).isEqualTo(1);
    }

    @Test
    @DisplayName("desfecho nulo continua permitido — PENDING e análises anteriores")
    void aceitaNulo() {
        assertThat(inserirAnalise(null)).isEqualTo(1);
    }

    @ParameterizedTest(name = "rejeita {0}")
    @ValueSource(strings = {"FORA_DA_JANELA", "publicado", "OUTRO"})
    void rejeitaValorForaDaLista(String desfecho) {
        assertThatThrownBy(() -> inserirAnalise(desfecho))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
