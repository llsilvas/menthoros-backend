package br.com.menthoros.backend.dto;

import br.com.menthoros.backend.dto.input.AtletaInputDto;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.groups.Default;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("AtletaInputDto: cadastro mínimo exige só nome, e-mail e temLesao")
class AtletaInputDtoCadastroMinimoTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static AtletaInputDto minimo(String email) {
        return new AtletaInputDto("Ana Souza", null, null, null, null, null, null, null, false, null, email, null);
    }

    private List<String> invalidos(AtletaInputDto dto, Class<?>... grupos) {
        return validator.validate(dto, grupos).stream()
                .map(ConstraintViolation::getPropertyPath).map(Object::toString).toList();
    }

    @Test
    void criacaoComNomeEEmailEhValida() {
        assertThat(invalidos(minimo("ana@exemplo.com"), Default.class, AtletaInputDto.OnCreate.class)).isEmpty();
    }

    @Test
    void criacaoExigeEmail() {
        assertThat(invalidos(minimo(null), Default.class, AtletaInputDto.OnCreate.class)).containsExactly("email");
    }

    @Test
    void edicaoNaoExigeEmail() {
        assertThat(invalidos(minimo(null), Default.class)).isEmpty();
    }
}
