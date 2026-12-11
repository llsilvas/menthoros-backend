package br.com.menthoros.backend.security;

import br.com.menthoros.backend.LogCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Segredo que viaja no caminho da requisição não vai ao log nem ao MDC (fix-log-secret-exposure). */
class StructuredLoggingFilterTest {

    private static final String SEGREDO = "segredo-sintetico-9f3a";

    private final StructuredLoggingFilter filter = new StructuredLoggingFilter();
    private LogCapture logs;

    @BeforeEach
    void setUp() {
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
    }

    private void executa(String metodo, String uri, String queryString) throws Exception {
        var request = new MockHttpServletRequest(metodo, uri);
        request.setRequestURI(uri);
        request.setQueryString(queryString);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }

    @Nested
    @DisplayName("doFilterInternal")
    class DoFilterInternal {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "/api/v1/garmin/webhook/",
                "/api/public/founding-invites/",
                "/api/public/athlete-invites/"
        })
        @DisplayName("rota com segredo no caminho: o segmento vira *** nos dois logs e no MDC")
        void mascaraSegmentoSensivel(String prefixo) throws Exception {
            executa("GET", prefixo + SEGREDO, null);

            assertThat(logs.linhas()).noneMatch(l -> l.contains(SEGREDO));
            assertThat(logs.eventos()).hasSize(2).allSatisfy(e -> {
                assertThat(e.getFormattedMessage()).contains("uri=" + prefixo + "***");
                assertThat(e.getMDCPropertyMap().get("request_uri")).isEqualTo(prefixo + "***");
            });
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "/api/public/athlete-invites/aceitar",
                "/api/public/coach-signups",
                "/api/v1/atletas",
                "/api/v1/integracoes/me/garmin"
        })
        @DisplayName("rota sem segredo continua legível, sem alteração")
        void rotaSemSegredoIntacta(String uri) throws Exception {
            executa("POST", uri, null);

            assertThat(logs.eventos()).hasSize(2).allSatisfy(e ->
                    assertThat(e.getFormattedMessage()).endsWith("uri=" + uri));
        }

        @Test
        @DisplayName("query string com parâmetro sensível continua fora do log")
        void queryStringForaDoLog() throws Exception {
            executa("GET", "/api/v1/strava/callback", "code=" + SEGREDO + "&state=x");

            assertThat(logs.linhas()).noneMatch(l -> l.contains(SEGREDO));
        }
    }

    @Nested
    @DisplayName("uriParaLog")
    class UriParaLog {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "/api/public/founding%2Dinvites/" + SEGREDO,
                "/api/public/founding-invites/%73egredo-sintetico-9f3a",
                "/api/public/founding-invites/%2573egredo-sintetico-9f3a",
                "/api/v1/garmin/webhook/x/../" + SEGREDO,
                "/api/public/athlete-invites;v=1/" + SEGREDO,
                "/api/public//athlete-invites/" + SEGREDO,
                "/api/public\\athlete-invites/" + SEGREDO
        })
        @DisplayName("URI não canônica vira marcador fixo, sem trecho algum da URI")
        void uriNaoCanonicaViraMarcador(String uri) {
            assertThat(StructuredLoggingFilter.uriParaLog(uri)).isEqualTo("[uri-nao-canonica]");
        }

        @Test
        @DisplayName("caminho sem a barra inicial é mascarado do mesmo jeito")
        void caminhoSemBarraInicial() {
            assertThat(StructuredLoggingFilter.uriParaLog("api/public/founding-invites/" + SEGREDO + "/extra"))
                    .isEqualTo("/api/public/founding-invites/***");
        }

        @Test
        @DisplayName("tudo depois do prefixo sensível é mascarado, não só o primeiro segmento")
        void mascaraTudoDepoisDoPrefixo() {
            assertThat(StructuredLoggingFilter.uriParaLog("/api/v1/garmin/webhook/" + SEGREDO + "/" + SEGREDO))
                    .isEqualTo("/api/v1/garmin/webhook/***");
        }

        @Test
        @DisplayName("null continua null")
        void nulo() {
            assertThat(StructuredLoggingFilter.uriParaLog(null)).isNull();
        }
    }
}
