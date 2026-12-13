package br.com.menthoros.backend.security;

import br.com.menthoros.backend.multitenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * Filtro que adiciona contexto estruturado para logs distribuídos.
 *
 * O que faz:
 * - Gera um requestId único para rastreamento da request
 * - Extrai tenantId do TenantContext e adiciona ao MDC
 * - Loga método HTTP + URI com contexto completo
 * - Rastreia tempo de execução
 *
 * Porquê usar MDC (Mapped Diagnostic Context)?
 * - Logs podem ser correlacionados em sistemas distribuídos
 * - Ferramentas de logging (ELK, Datadog, etc) capturam MDC automaticamente
 * - Permite buscar por requestId em toda a stack trace
 * - Centraliza context sem passar por cada método
 *
 * Exemplo de log estruturado:
 * ```
 * 2026-05-14T10:30:15.123Z INFO StructuredLoggingFilter
 * request_method=GET uri=/api/v1/atletas request_id=a1b2c3d4-e5f6-7890 tenant_id=xxxx duration_ms=45
 * ```
 *
 * Integração com Log Aggregation:
 * - Filebeat / Logstash podem extrair requestId, tenantId, duration automaticamente
 * - Dashboards podem agrupar por tenant, por tempo de resposta, etc
 * - Alertas podem ser configurados por tenant específico
 */
@Slf4j
@Component
public class StructuredLoggingFilter extends OncePerRequestFilter {

    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String MDC_REQUEST_ID = "request_id";
    private static final String MDC_TENANT_ID = "tenant_id";
    private static final String MDC_METHOD = "request_method";
    private static final String MDC_URI = "request_uri";
    private static final String MDC_DURATION = "duration_ms";
    /**
     * Rotas em que tudo depois do prefixo é segredo (segredo de webhook, token de convite). Lista
     * fechada: rota nova com segredo no caminho precisa entrar aqui, ou nasce sem máscara.
     */
    private static final List<String> PREFIXOS_COM_SEGREDO = List.of(
            "/api/v1/garmin/webhook/",
            "/api/public/founding-invites/",
            "/api/public/athlete-invites/");
    /** Sub-rota literal sob um prefixo sensível: não é token, e mascará-la esconderia a rota. */
    private static final String ACEITE_CONVITE_ATLETA = "/api/public/athlete-invites/aceitar";
    static final String URI_NAO_CANONICA = "[uri-nao-canonica]";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // Gera ou recupera requestId
        String requestId = request.getHeader(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }

        long startTime = System.currentTimeMillis();
        String uri = uriParaLog(request.getRequestURI());

        try {
            // Popula MDC para contexto distribuído
            MDC.put(MDC_REQUEST_ID, requestId);
            MDC.put(MDC_METHOD, request.getMethod());
            MDC.put(MDC_URI, uri);

            // Tenta adicionar tenantId ao MDC
            addTenantToMDC();

            // Loga início da request
            log.info(
                    "request_started | method={} | uri={}",
                    request.getMethod(),
                    uri
            );

            // Continua processamento
            filterChain.doFilter(request, response);

        } finally {
            // Calcula duração total
            long duration = System.currentTimeMillis() - startTime;
            MDC.put(MDC_DURATION, String.valueOf(duration));

            // Loga fim com status
            log.info(
                    "request_completed | status={} | duration_ms={} | method={} | uri={}",
                    response.getStatus(),
                    duration,
                    request.getMethod(),
                    uri
            );

            // Limpa MDC para evitar vazamento entre threads
            MDC.clear();
        }
    }

    /**
     * Por onde o código da aplicação passa toda URI de requisição antes de logá-la (o framework
     * loga por conta própria — ver {@code application-dev.yml}). O segredo do webhook do Garmin e
     * o token dos convites viajam no caminho: sem mascarar, iriam para o MDC e para o log a cada
     * requisição. O prefixo fica, para a rota continuar diagnosticável.
     *
     * <p>URI não canônica vira um marcador fixo, sem decodificar: o casamento por prefixo não
     * enxerga {@code founding%2Dinvites}, e a requisição chega ao controller mesmo assim.</p>
     */
    public static String uriParaLog(String uri) {
        if (uri == null) {
            return null;
        }
        // shortcut: rota legítima com '%' no caminho perde a URI no log; normalizar se isso aparecer.
        if (uri.contains("%") || uri.contains("..") || uri.contains(";") || uri.contains("\\") || uri.contains("//")) {
            return URI_NAO_CANONICA;
        }
        // NoResourceFoundException.getResourcePath() vem sem a barra inicial.
        String caminho = uri.startsWith("/") ? uri : "/" + uri;
        if (ACEITE_CONVITE_ATLETA.equals(caminho)) {
            return uri;
        }
        for (String prefixo : PREFIXOS_COM_SEGREDO) {
            if (caminho.startsWith(prefixo)) {
                return prefixo + "***";
            }
        }
        return uri;
    }

    /**
     * Tenta adicionar tenantId do TenantContext ao MDC.
     * Se não houver tenant, apenas loga DEBUG (não é erro).
     */
    private void addTenantToMDC() {
        try {
            if (TenantContext.hasTenant()) {
                String tenantId = TenantContext.getTenantId().toString();
                MDC.put(MDC_TENANT_ID, tenantId);
                log.debug("Tenant {} configurado no MDC", tenantId);
            }
        } catch (Exception e) {
            // TenantContext não está disponível ou não configurado
            // Isso é normal para endpoints públicos
            log.debug("TenantContext não disponível (provavelmente endpoint público)");
        }
    }
}
