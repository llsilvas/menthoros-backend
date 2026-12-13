package br.com.menthoros.backend.security;

import br.com.menthoros.backend.LogCapture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.ServletException;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class PublicEndpointRateLimitFilterTest {

    private static final String PATH = "/api/v1/waitlist";

    private final PublicEndpointRateLimitFilter filter = new PublicEndpointRateLimitFilter(3, 3, 2, 2, 4);

    @Test
    void permiteAteOLimiteEBloqueiaAcima() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(post("1.1.1.1", null).getStatus()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(post("1.1.1.1", null).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void contaPeloRemoteAddr_naoEscapaRotacionandoXForwardedFor() throws Exception {
        // Mesmo remoteAddr, X-Forwarded-For rotacionado a cada chamada: não pode escapar do contador.
        for (int i = 0; i < 3; i++) {
            assertThat(post("9.9.9.9", "spoof-" + i).getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(post("9.9.9.9", "outro-spoof").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void ipsDistintosTemContadoresSeparados() throws Exception {
        for (int i = 0; i < 3; i++) {
            post("2.2.2.2", null);
        }
        assertThat(post("3.3.3.3", null).getStatus()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    private MockHttpServletResponse post(String remoteAddr, String xForwardedFor)
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", PATH);
        request.setRemoteAddr(remoteAddr);
        if (xForwardedFor != null) {
            request.addHeader("X-Forwarded-For", xForwardedFor);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void protegeTambemOAutoCadastro() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(postEm("/api/public/coach-signups", "2.2.2.2").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(postEm("/api/public/coach-signups", "2.2.2.2").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void contadoresDasDuasRotasSaoIndependentes() throws Exception {
        // Esgotar a waitlist não pode fechar o cadastro para o mesmo IP: são recursos distintos.
        for (int i = 0; i < 4; i++) {
            postEm("/api/v1/waitlist", "3.3.3.3");
        }
        assertThat(postEm("/api/public/coach-signups", "3.3.3.3").getStatus())
                .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void rotaNaoProtegidaPassaDireto() throws Exception {
        assertThat(postEm("/api/v1/atletas", "4.4.4.4").getStatus())
                .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void limitaOGetDeConsultaDoConvite_queCasaPorPrefixo() throws Exception {
        for (int i = 0; i < 2; i++) {
            assertThat(getEm("/api/public/founding-invites/token-" + i, "5.5.5.5").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(getEm("/api/public/founding-invites/token-x", "5.5.5.5").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void getEmOutraRotaPublicaPassaDireto() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(getEm("/api/public/coach-signups", "6.6.6.6").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
    }

    @Test
    void postNoPrefixoDoConviteNaoUsaAPoliticaDoGet() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(postEm("/api/public/founding-invites/token", "7.7.7.7").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
    }

    @Test
    void limitaOCallbackDoGarmin_porGet() throws Exception {
        for (int i = 0; i < 2; i++) {
            assertThat(getEm("/api/v1/integracoes/garmin/callback", "8.8.8.8").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(getEm("/api/v1/integracoes/garmin/callback", "8.8.8.8").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    void limitaOWebhookDoGarmin_queCasaPorPrefixo_comTetoPropriodoPost() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThat(postEm("/api/v1/garmin/webhook/segredo-" + i, "10.1.1.1").getStatus())
                    .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        }
        assertThat(postEm("/api/v1/garmin/webhook/outro", "10.1.1.1").getStatus())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "POST, /api/v1/garmin/webhook/, 4",
            "GET, /api/public/founding-invites/, 2",
            "GET, /api/public/athlete-invites/, 2"
    })
    @DisplayName("rate-limit excedido: a linha de log traz o prefixo da rota e nunca o segmento sensível")
    void logDoLimiteExcedidoNaoTrazOSegredo(String metodo, String prefixo, int limite) throws Exception {
        String segredo = "segredo-sintetico-7c1e";
        try (LogCapture logs = new LogCapture()) {
            for (int i = 0; i <= limite; i++) {
                MockHttpServletRequest request = new MockHttpServletRequest(metodo, prefixo + segredo);
                request.setRemoteAddr("11.1.1.1");
                filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
            }

            assertThat(logs.linhas()).noneMatch(l -> l.contains(segredo));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("Rate-limit excedido: rota=" + prefixo + "***"));
        }
    }

    @Test
    @DisplayName("rate-limit excedido em rota sem segredo: a rota sai legível")
    void logDoLimiteExcedidoMantemRotaSemSegredo() throws Exception {
        try (LogCapture logs = new LogCapture()) {
            for (int i = 0; i < 4; i++) {
                post("12.1.1.1", null);
            }

            assertThat(logs.linhas()).anyMatch(l -> l.contains("Rate-limit excedido: rota=" + PATH + ","));
        }
    }

    private MockHttpServletResponse getEm(String path, String ip) throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private MockHttpServletResponse postEm(String path, String ip) throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
