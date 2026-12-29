package br.com.menthoros.backend.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Superfície de runtime por perfil")
class RuntimeSurfaceConfigTest {

    @Test
    @DisplayName("cloud: documentação desligada salvo API_DOCS_ENABLED e Tomcat com min-spare 2")
    void cloud() {
        Properties cloud = carrega("application-cloud.yml");

        assertThat(cloud)
                .containsEntry("springdoc.api-docs.enabled", "${API_DOCS_ENABLED:false}")
                .containsEntry("springdoc.swagger-ui.enabled", "${API_DOCS_ENABLED:false}")
                .containsEntry("springdoc.show-actuator", false)
                .containsEntry("server.tomcat.threads.min-spare", 2);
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
