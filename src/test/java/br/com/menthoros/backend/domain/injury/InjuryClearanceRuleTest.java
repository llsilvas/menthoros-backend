package br.com.menthoros.backend.domain.injury;

import br.com.menthoros.backend.entity.Atleta;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** add-injury-clearance-flow, task 1.3 (D3): a regra de liberação sem Spring, compartilhada pelos dois caminhos. */
class InjuryClearanceRuleTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 11, 28);

    @Test
    @DisplayName("liberação direta (confirm): desmarca a lesão, grava a data, 'liberada' e limpa a descrição")
    void liberacaoDireta() {
        Atleta atleta = atleta(true, "lombalgia\nforte", null, "2025-03-01 — fascite");

        InjuryClearanceRule.apply(atleta, HOJE);

        assertThat(atleta.getTemLesao()).isFalse();
        assertThat(atleta.getDataUltimaLesao()).isEqualTo(HOJE);
        assertThat(atleta.getDescricaoLesao()).isNull();
        assertThat(atleta.getHistoricoLesoes()).isEqualTo("2025-03-01 — fascite\n2026-11-28 — liberada");
    }

    @Test
    @DisplayName("transição pelo PUT: com a lesão já desmarcada, o mesmo resultado, sem texto no histórico")
    void transicaoPeloPut() {
        Atleta atleta = atleta(false, "texto que o payload trouxe", null, null);

        InjuryClearanceRule.apply(atleta, true, "dor no joelho", HOJE);

        assertThat(atleta.getDataUltimaLesao()).isEqualTo(HOJE);
        assertThat(atleta.getDescricaoLesao()).isNull();
        assertThat(atleta.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada");
    }

    @Test
    @DisplayName("sem lesão antes e depois, com descrição legada: uma linha sem o texto, data intocada")
    void descricaoLegada() {
        LocalDate antiga = LocalDate.of(2026, 1, 10);
        Atleta atleta = atleta(false, "dor antiga", antiga, null);

        InjuryClearanceRule.apply(atleta, false, "dor antiga", HOJE);

        assertThat(atleta.getHistoricoLesoes()).isEqualTo("2026-11-28 — descrição sem lesão ativa");
        assertThat(atleta.getDescricaoLesao()).isNull();
        assertThat(atleta.getDataUltimaLesao()).isEqualTo(antiga);
    }

    @Test
    @DisplayName("sem lesão antes e depois e sem descrição: nada muda")
    void semLesaoSemDescricao() {
        Atleta atleta = atleta(false, null, null, null);

        InjuryClearanceRule.apply(atleta, false, null, HOJE);

        assertThat(atleta.getHistoricoLesoes()).isNull();
        assertThat(atleta.getDataUltimaLesao()).isNull();
    }

    @Test
    @DisplayName("lesão ativa depois da edição: a regra não faz nada")
    void lesaoAtivaNaoMexe() {
        Atleta atleta = atleta(true, "tendinite", null, null);

        InjuryClearanceRule.apply(atleta, false, null, HOJE);

        assertThat(atleta.getDescricaoLesao()).isEqualTo("tendinite");
        assertThat(atleta.getHistoricoLesoes()).isNull();
    }

    @ParameterizedTest(name = "\"{0}\" → {1}")
    @DisplayName("a linha da liberação traz o nome canônico do tipo e nunca o texto do atleta (CA40)")
    @CsvSource(delimiter = '|', value = {
            "fascite plantar no pé direito | 2026-11-28 — liberada (fascite)",
            "Dor de SHIN SPLINT na perna | 2026-11-28 — liberada (canelite)",
            "inflamação no tendão de aquiles | 2026-11-28 — liberada (tendinite)",
            "canelite e fascite | 2026-11-28 — liberada (canelite, fascite)",
            "tendinite e canelite | 2026-11-28 — liberada (canelite, tendinite)",
            "dor no joelho | 2026-11-28 — liberada"
    })
    void tipoNaLinha(String descricao, String linha) {
        Atleta atleta = atleta(false, null, null, null);

        InjuryClearanceRule.apply(atleta, true, descricao.strip(), HOJE);

        assertThat(atleta.getHistoricoLesoes()).isEqualTo(linha.strip());
    }

    @Test
    @DisplayName("liberação sem texto livre na descrição: a linha é só 'liberada' (CA40)")
    void semDescricaoNaLiberacaoDireta() {
        Atleta atleta = atleta(true, null, null, null);

        InjuryClearanceRule.apply(atleta, HOJE);

        assertThat(atleta.getHistoricoLesoes()).isEqualTo("2026-11-28 — liberada");
    }

    private static Atleta atleta(Boolean temLesao, String descricao, LocalDate data, String historico) {
        Atleta a = new Atleta();
        a.setTemLesao(temLesao);
        a.setDescricaoLesao(descricao);
        a.setDataUltimaLesao(data);
        a.setHistoricoLesoes(historico);
        return a;
    }
}
