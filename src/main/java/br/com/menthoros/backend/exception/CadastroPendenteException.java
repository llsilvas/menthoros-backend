package br.com.menthoros.backend.exception;

/** Geração recusada por cadastro pendente. A mensagem lista o que falta e pode ser mostrada ao treinador. */
public class CadastroPendenteException extends DomainRuleViolationException {
    public CadastroPendenteException(String message) {
        super(message);
    }
}
