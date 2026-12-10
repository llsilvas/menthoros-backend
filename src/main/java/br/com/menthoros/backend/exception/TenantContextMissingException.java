package br.com.menthoros.backend.exception;

/**
 * A requisição chegou a um ponto que exige tenant sem que o {@code TenantContext} estivesse
 * populado. Subclasse de {@link IllegalStateException} para que o handler global reserve o rótulo de
 * segurança de tenant a esta causa, e não a toda {@code IllegalStateException}.
 */
public class TenantContextMissingException extends IllegalStateException {
    public TenantContextMissingException(String message) {
        super(message);
    }
}
