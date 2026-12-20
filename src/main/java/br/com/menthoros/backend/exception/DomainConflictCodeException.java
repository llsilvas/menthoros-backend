package br.com.menthoros.backend.exception;

/**
 * Conflito de domínio (HTTP 409) com um {@code code} estável no corpo, para o front decidir pela {@code code}
 * e nunca pela {@code message}. Distinto de {@link DomainConflictException}, que não carrega {@code code} e
 * segue como está.
 */
public class DomainConflictCodeException extends RuntimeException {

    private final String code;

    public DomainConflictCodeException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
