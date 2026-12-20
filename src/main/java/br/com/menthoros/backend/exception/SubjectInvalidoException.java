package br.com.menthoros.backend.exception;

/**
 * O {@code sub} do JWT não é um UUID: token quebrado, não regra de negócio. Mapeada para 400 com mensagem
 * fixa, sem ecoar o valor do {@code sub}.
 */
public class SubjectInvalidoException extends RuntimeException {

    public SubjectInvalidoException() {
        super("Token com identificador de usuário inválido.");
    }
}
