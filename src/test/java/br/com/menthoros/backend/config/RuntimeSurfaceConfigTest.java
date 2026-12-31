package br.com.menthoros.backend.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Superfície de runtime por perfil")
class RuntimeSurfaceConfigTest {

    @Test
    @DisplayName("cloud: Tomcat com min-spare 2 e actuator fora da documentação")
    void cloud() {
        assertThat(carrega("application-cloud.yml"))
                .containsEntry("springdoc.show-actuator", false)
                .containsEntry("server.tomcat.threads.min-spare", 2);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "ausente", value = {
            "ausente, false", "'', false", "0, false", "no, false", "off, false", "TRUE, false",
            "false, false", "true, true"})
    @DisplayName("cloud: só API_DOCS_ENABLED=true reabre a documentação")
    void cloudSoReabreComTrue(String variavel, String esperado) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new PropertiesPropertySource("cloud", carrega("application-cloud.yml")));
        env.getPropertySources().addFirst(new MapPropertySource("variavel",
                variavel == null ? Map.of() : Map.of("API_DOCS_ENABLED", variavel)));

        assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo(esperado);
        assertThat(env.getProperty("springdoc.swagger-ui.enabled")).isEqualTo(esperado);
    }

    @ParameterizedTest
    @ValueSource(strings = {"application-dev.yml", "application-local.yml"})
    @DisplayName("dev e local não sobrescrevem o springdoc do perfil base")
    void devELocal(String arquivo) {
        assertThat(carrega(arquivo).stringPropertyNames()).noneMatch(nome -> nome.startsWith("springdoc"));
    }

    private static Properties carrega(String arquivo) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource(arquivo));
        return yaml.getObject();
    }
}
