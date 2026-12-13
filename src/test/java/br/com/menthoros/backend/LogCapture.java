package br.com.menthoros.backend;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Captura todo log emitido durante um teste, de qualquer logger, pelo logger raiz.
 *
 * <p>Existe para os testes de não exposição: {@link #linhas()} devolve mensagem formatada, MDC e a
 * cadeia de throwables de cada evento — os três lugares por onde um segredo chega ao log.</p>
 */
public final class LogCapture implements AutoCloseable {

    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    public LogCapture() {
        appender.start();
        root.addAppender(appender);
    }

    public List<ILoggingEvent> eventos() {
        return List.copyOf(appender.list);
    }

    public List<String> linhas() {
        return eventos().stream().map(LogCapture::texto).toList();
    }

    private static String texto(ILoggingEvent e) {
        StringBuilder sb = new StringBuilder()
                .append(e.getLevel()).append(' ').append(e.getLoggerName()).append(' ')
                .append(e.getFormattedMessage()).append(' ').append(e.getMDCPropertyMap());
        for (IThrowableProxy t = e.getThrowableProxy(); t != null; t = t.getCause()) {
            sb.append(' ').append(t.getClassName()).append(": ").append(t.getMessage());
        }
        return sb.toString();
    }

    @Override
    public void close() {
        root.detachAppender(appender);
    }
}
