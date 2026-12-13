package br.com.menthoros.backend.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * fix-athlete-visibility-predicate (A6): a regra "plano visível ao atleta" mora só em
 * {@link PlanoSemanalRepository#VISIVEL_AO_ATLETA}. Teste estrutural sobre {@code src/main}: falha se
 * um service de superfície do atleta voltar a decidir por {@code PlanoReviewStatus}, se uma das consultas
 * do atleta deixar de usar a constante, ou se a regra for duplicada em outro arquivo.
 */
class VisibilidadeAtletaPredicadoUnicoTest {

    private static final Path MAIN = Path.of("src/main/java/br/com/menthoros/backend");

    @Nested
    @DisplayName("services de superfície do atleta")
    class Services {

        @ParameterizedTest
        @ValueSource(strings = {
                "services/impl/AtletaTreinoHojeServiceImpl.java",
                "services/impl/AtletaProgressServiceImpl.java",
                "services/impl/TreinoServiceImpl.java"})
        @DisplayName("não decidem visibilidade por PlanoReviewStatus")
        void naoUsamPlanoReviewStatus(String arquivo) throws IOException {
            assertThat(ler(arquivo)).doesNotContain("PlanoReviewStatus");
        }
    }

    @Nested
    @DisplayName("consultas do atleta")
    class Consultas {

        @ParameterizedTest
        @CsvSource({
                "repository/PlanoSemanalRepository.java, findVisiveisParaAtletaOrderBySemanaInicioDesc",
                "repository/TreinoPlanejadoRepository.java, findVisiveisParaAtletaNoPeriodo",
                "repository/TreinoPlanejadoRepository.java, existsVisivelParaAtleta",
                "repository/TreinoPlanejadoRepository.java, findFirstForManualMatch"})
        @DisplayName("concatenam a constante VISIVEL_AO_ATLETA no @Query")
        void usamAConstante(String arquivo, String metodo) throws IOException {
            assertThat(queryDe(ler(arquivo), metodo)).contains("VISIVEL_AO_ATLETA");
        }

        @ParameterizedTest
        @CsvSource({
                "findVisiveisParaAtletaNoPeriodo",
                "existsVisivelParaAtleta",
                "findFirstForManualMatch"})
        @DisplayName("consultas de treino do atleta também concatenam TREINO_VISIVEL_AO_ATLETA (D4)")
        void usamAConstanteDeTreino(String metodo) throws IOException {
            assertThat(queryDe(ler("repository/TreinoPlanejadoRepository.java"), metodo))
                    .contains("TREINO_VISIVEL_AO_ATLETA");
        }

        @Test
        @DisplayName("a regra existe uma única vez em src/main")
        void regraNaoDuplicada() throws IOException {
            try (Stream<Path> arquivos = Files.walk(MAIN)) {
                long ocorrencias = arquivos.filter(p -> p.toString().endsWith(".java"))
                        .mapToLong(p -> contar(lerPath(p), "motivoReabertura IS NOT NULL"))
                        .sum();
                assertThat(ocorrencias).isEqualTo(1);
            }
        }
    }

    // ---- helpers ----

    /** Texto do último {@code @Query} antes da declaração do método. */
    private static String queryDe(String fonte, String metodo) {
        int declaracao = fonte.indexOf(" " + metodo + "(");
        assertThat(declaracao).as("método %s não encontrado", metodo).isPositive();
        int query = fonte.lastIndexOf("@Query(", declaracao);
        assertThat(query).as("@Query de %s não encontrado", metodo).isNotNegative();
        String trecho = fonte.substring(query, declaracao);
        // Um ';' no meio é a declaração de outro método: o @Query achado não é deste.
        assertThat(trecho).as("@Query de %s não encontrado", metodo).doesNotContain(";");
        return trecho;
    }

    private static long contar(String texto, String trecho) {
        long n = 0;
        for (int i = texto.indexOf(trecho); i >= 0; i = texto.indexOf(trecho, i + 1)) {
            n++;
        }
        return n;
    }

    private static String ler(String relativo) throws IOException {
        return Files.readString(MAIN.resolve(relativo));
    }

    private static String lerPath(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new IllegalStateException("Falha ao ler " + path, e);
        }
    }
}
