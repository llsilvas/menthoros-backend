package br.com.menthoros.backend.exception;

import br.com.menthoros.backend.LogCapture;
import br.com.menthoros.backend.exception.handler.GlobalExceptionHandler;
import br.com.menthoros.backend.multitenancy.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** O que o handler global escreve em log: rota mascarada e rótulo que descreve a causa real. */
class GlobalExceptionHandlerLogTest {

    private static final String TOKEN = "token-sintetico-2a6f";
    private static final String CORPO_403 = "Acesso não autorizado: contexto de tenant ausente";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private LogCapture logs;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        logs = new LogCapture();
    }

    @AfterEach
    void tearDown() {
        logs.close();
    }

    @Nested
    @DisplayName("handleNoResourceFound")
    class HandleNoResourceFound {

        @Test
        @DisplayName("rota sensível inexistente: o log traz o prefixo e não o token")
        void naoLogaOToken() {
            handler.handleNoResourceFound(
                    new NoResourceFoundException(HttpMethod.GET, "api/public/founding-invites/" + TOKEN + "/extra"));

            assertThat(logs.linhas()).noneMatch(l -> l.contains(TOKEN));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("Recurso não encontrado: /api/public/founding-invites/***"));
        }

        @Test
        @DisplayName("prefixo codificado: o log traz só o marcador")
        void prefixoCodificadoViraMarcador() {
            handler.handleNoResourceFound(
                    new NoResourceFoundException(HttpMethod.GET, "api/public/founding%2Dinvites/" + TOKEN + "/extra"));

            assertThat(logs.linhas()).noneMatch(l -> l.contains(TOKEN));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("Recurso não encontrado: [uri-nao-canonica]"));
        }

        @Test
        @DisplayName("rota comum inexistente continua legível")
        void rotaComumLegivel() {
            handler.handleNoResourceFound(new NoResourceFoundException(HttpMethod.GET, "api/v1/nao-existe"));

            assertThat(logs.linhas()).anyMatch(l -> l.contains("Recurso não encontrado: api/v1/nao-existe"));
        }
    }

    @Nested
    @DisplayName("handleIllegalState")
    class HandleIllegalState {

        @Test
        @DisplayName("IllegalStateException que não é de tenant: rótulo neutro com classe e mensagem; resposta inalterada")
        void rotuloNeutro() {
            var resposta = handler.handleIllegalState(new IllegalStateException("estado de teste"));

            assertThat(logs.linhas()).noneMatch(l -> l.contains("Contexto de tenant"));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("IllegalStateException") && l.contains("estado de teste"));
            assertThat(resposta.getStatusCode().value()).isEqualTo(403);
            assertThat(resposta.getBody()).containsEntry("error", CORPO_403);
        }
    }

    @Nested
    @DisplayName("handleTenantContextMissing")
    class HandleTenantContextMissing {

        @Test
        @DisplayName("TenantContext vazio: o rótulo de segurança de tenant continua sendo emitido; resposta inalterada")
        void rotuloDeTenant() {
            Throwable erro = catchThrowable(TenantContext::getRequiredTenantId);

            assertThat(erro).isInstanceOf(TenantContextMissingException.class)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Tenant não configurado para a requisição atual");

            var resposta = handler.handleTenantContextMissing((TenantContextMissingException) erro);

            assertThat(logs.linhas()).anyMatch(l -> l.contains("SECURITY: Contexto de tenant ausente ou inválido"));
            assertThat(resposta.getStatusCode().value()).isEqualTo(403);
            assertThat(resposta.getBody()).containsEntry("error", CORPO_403);
        }
    }
}
