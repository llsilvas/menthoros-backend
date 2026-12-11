package br.com.menthoros.backend.security;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.LogCapture;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Não exposição de segredo em log pela cadeia real (fix-log-secret-exposure).
 *
 * <p>Servidor embarcado, e não {@code MockMvc}: o {@code MockMvc} usa um servlet de teste, com
 * outra categoria de logger, e não passa pelo Tomcat — exatamente os emissores que os testes de
 * filtro isolados não enxergam.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // O limite não é o assunto aqui, e estourá-lo impediria a requisição de chegar ao MVC.
        "app.founding-invite.rate-limit.per-minute=1000",
        "app.garmin.rate-limit.webhook-per-minute=3"
})
@DisplayName("Segredo de caminho e de query fora do log, pela cadeia real")
class LogSecretHygieneServerIT extends AbstractIntegrationTest {

    private static final String PREFIXO_NIVEL = "logging.level";

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<Logger, Level> niveisOriginais = new HashMap<>();
    private final String token = "tok" + UUID.randomUUID().toString().replace("-", "");
    private final String valorDeQuery = "qry" + UUID.randomUUID().toString().replace("-", "");
    private LogCapture logs;

    @BeforeEach
    void setUp() {
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
        niveisOriginais.forEach(Logger::setLevel);
    }

    @Test
    @DisplayName("níveis do perfil cloud: convite, rota inexistente, prefixo codificado, query e rate-limit do webhook")
    void niveisDeCloud() throws Exception {
        // application-cloud.yml: root em warn. O pacote security segue em INFO pelo logback-spring.xml.
        definirNivel(org.slf4j.Logger.ROOT_LOGGER_NAME, Level.WARN);
        String valorWebhook = "whk" + UUID.randomUUID().toString().replace("-", "");

        chama("GET", "/api/public/founding-invites/" + token);
        chama("GET", "/api/public/athlete-invites/" + token);
        chama("GET", "/api/public/founding-invites/" + token + "/extra");
        chama("GET", "/api/public/founding%2Dinvites/" + token);
        chama("GET", "/api/public/founding-invites/" + token + "?k=" + valorDeQuery);
        int ultimoStatus = 0;
        for (int i = 0; i < 5; i++) {
            ultimoStatus = chama("POST", "/api/v1/garmin/webhook/" + valorWebhook);
        }

        assertThat(ultimoStatus).isEqualTo(429);
        assertThat(logs.linhas()).noneMatch(l -> l.contains(token) || l.contains(valorDeQuery) || l.contains(valorWebhook));
        assertThat(logs.linhas()).anyMatch(l -> l.contains("uri=/api/public/founding-invites/***"));
        assertThat(logs.linhas()).anyMatch(l -> l.contains("uri=/api/public/athlete-invites/***"));
        assertThat(logs.linhas()).anyMatch(l -> l.contains("uri=" + StructuredLoggingFilter.URI_NAO_CANONICA));
        assertThat(logs.linhas()).anyMatch(l -> l.contains("Rate-limit excedido: rota=/api/v1/garmin/webhook/***"));
    }

    @Test
    @DisplayName("níveis do perfil dev (raiz em DEBUG): nem o framework emite o token do convite ou a query")
    void niveisDeDev() throws Exception {
        Properties dev = niveisDoPerfilDev();
        // Lê o arquivo, e não uma cópia do valor: é a linha de application-dev.yml que está sob teste.
        assertThat(dev.getProperty("root")).isEqualToIgnoringCase("debug");
        assertThat(dev.getProperty("org.springframework.web")).isEqualToIgnoringCase("info");
        assertThat(dev.getProperty("org.apache.catalina")).isEqualToIgnoringCase("info");
        dev.forEach((logger, nivel) -> definirNivel(logger.toString(), Level.toLevel(nivel.toString())));
        // Bloco <springProfile name="dev"> do logback-spring.xml.
        definirNivel("br.com.menthoros.backend.security", Level.DEBUG);
        definirNivel("br.com.menthoros.backend.multitenancy", Level.DEBUG);

        chama("GET", "/api/public/founding-invites/" + token);
        chama("GET", "/api/public/athlete-invites/" + token);
        chama("GET", "/api/public/founding%2Dinvites/" + token);
        chama("GET", "/api/public/founding-invites/" + token + "?k=" + valorDeQuery);
        chama("GET", "/api/v1/strava/callback?code=" + valorDeQuery + "&state=x");
        chama("POST", "/api/v1/garmin/webhook/" + token);
        chama("GET", "/api/public/athlete-invites/" + token + "/extra");

        assertThat(logs.eventos()).anyMatch(e -> e.getLevel() == Level.DEBUG);
        assertThat(logs.linhas()).noneMatch(l -> l.contains(token) || l.contains(valorDeQuery));
    }

    private int chama(String metodo, String caminhoCru) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + caminhoCru))
                .method(metodo, HttpRequest.BodyPublishers.noBody()).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void definirNivel(String nome, Level nivel) {
        Logger logger = (Logger) LoggerFactory.getLogger(
                "root".equalsIgnoreCase(nome) ? org.slf4j.Logger.ROOT_LOGGER_NAME : nome);
        niveisOriginais.putIfAbsent(logger, logger.getLevel());
        logger.setLevel(nivel);
    }

    /** Mapa logger → nível de application-dev.yml. O YAML achata {@code "[a.b]"} como {@code level[a.b]}. */
    private static Properties niveisDoPerfilDev() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-dev.yml"));
        Properties niveis = new Properties();
        yaml.getObject().forEach((chave, valor) -> {
            if (chave.toString().startsWith(PREFIXO_NIVEL)) {
                niveis.put(chave.toString().substring(PREFIXO_NIVEL.length()).replaceAll("^\\.|[\\[\\]]", ""), valor);
            }
        });
        return niveis;
    }
}
