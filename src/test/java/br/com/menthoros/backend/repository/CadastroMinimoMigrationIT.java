package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V129 (add-athlete-minimum-registration). Roda num banco próprio: o efeito sobre dados
 * existentes só se observa inserindo antes da migration.
 */
@DisplayName("V129: cadastro mínimo sobre dados existentes")
class CadastroMinimoMigrationIT extends AbstractIntegrationTest {

    @Autowired
    private JdbcConnectionDetails conexao;

    @Autowired
    private JdbcTemplate jdbcPadrao;

    @Test
    @DisplayName("atletas atuais não ficam pendentes, novos sim, e só o rascunho do treinador some")
    void migraDadosExistentes() {
        String banco = "v129_" + UUID.randomUUID().toString().replace("-", "");
        jdbcPadrao.execute("CREATE DATABASE " + banco);
        String url = conexao.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + banco + "$1");
        var dataSource = new DriverManagerDataSource(url, conexao.getUsername(), conexao.getPassword());
        var jdbc = new JdbcTemplate(dataSource);

        Flyway.configure().dataSource(dataSource).target("128").load().migrate();
        jdbc.execute("ALTER TABLE tb_atleta ALTER COLUMN objetivo SET NOT NULL");
        UUID antigo = UUID.randomUUID();
        jdbc.update("INSERT INTO tb_atleta (id, nome, objetivo, nivel_experiencia, tenant_id) "
                + "VALUES (?, 'Antigo', '10 km', 'INICIANTE', ?)", antigo, assessoria(jdbc));
        UUID rascunhoCoach = rascunho(jdbc, "RASCUNHO", true);
        UUID rascunhoAtleta = rascunho(jdbc, "RASCUNHO", false);
        UUID completoCoach = rascunho(jdbc, "COMPLETO", true);

        Flyway.configure().dataSource(dataSource).target("129").load().migrate();

        UUID novo = UUID.randomUUID();
        jdbc.update("INSERT INTO tb_atleta (id, nome, nivel_experiencia, tenant_id) "
                + "VALUES (?, 'Novo', 'INICIANTE', ?)", novo, assessoria(jdbc));

        assertThat(pendencia(jdbc, antigo)).isFalse();
        assertThat(pendencia(jdbc, novo)).isTrue();
        assertThat(jdbc.queryForList("SELECT id FROM tb_perfil_onboarding_atleta", UUID.class))
                .contains(rascunhoAtleta, completoCoach)
                .doesNotContain(rascunhoCoach);
    }

    private static UUID assessoria(JdbcTemplate jdbc) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO tb_assessoria (id, nome, dominio) VALUES (?, 'A', ?)", id, id.toString());
        return id;
    }

    private static Boolean pendencia(JdbcTemplate jdbc, UUID atletaId) {
        return jdbc.queryForObject("SELECT requires_onboarding FROM tb_atleta WHERE id = ?", Boolean.class, atletaId);
    }

    private static UUID rascunho(JdbcTemplate jdbc, String status, boolean peloCoach) {
        UUID tenant = assessoria(jdbc);
        UUID atleta = UUID.randomUUID();
        jdbc.update("INSERT INTO tb_atleta (id, nome, objetivo, nivel_experiencia, tenant_id) "
                + "VALUES (?, 'Atleta', '5 km', 'INICIANTE', ?)", atleta, tenant);
        UUID perfil = UUID.randomUUID();
        jdbc.update("INSERT INTO tb_perfil_onboarding_atleta (id, atleta_id, tenant_id, status, preenchido_por_coach) "
                + "VALUES (?, ?, ?, ?, ?)", perfil, atleta, tenant, status, peloCoach);
        return perfil;
    }
}
