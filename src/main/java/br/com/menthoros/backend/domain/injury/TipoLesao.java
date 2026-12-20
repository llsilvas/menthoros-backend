package br.com.menthoros.backend.domain.injury;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Tipos de lesão que o sistema reconhece por palavra (add-injury-clearance-flow, CA40). Fonte única: a regra de
 * liberação grava o {@link #nome()} no histórico e o {@code AlertasPromptFormatter} escolhe a precaução do prompt
 * pelo mesmo casamento, então as duas não divergem. A ordem das constantes é a ordem canônica.
 *
 * <p>O casamento ignora caixa e acento. O nome canônico, nunca o texto do atleta, é o que vai para o histórico.</p>
 */
public enum TipoLesao {

    CANELITE("canelite", "shin splint"),
    FASCITE("fascite", "plantar"),
    TENDINITE("tendinite", "tendao");

    private final List<String> palavras;

    TipoLesao(String... palavras) {
        this.palavras = List.of(palavras);
    }

    /** Nome canônico em minúsculas, o que entra na linha do histórico. */
    public String nome() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Tipos que casam com o texto, na ordem canônica; vazio para texto nulo, em branco ou sem casamento. */
    public static List<TipoLesao> reconhecidos(String texto) {
        if (texto == null || texto.isBlank()) {
            return List.of();
        }
        String normalizado = Normalizer.normalize(texto, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(t -> t.palavras.stream().anyMatch(normalizado::contains))
                .toList();
    }
}
