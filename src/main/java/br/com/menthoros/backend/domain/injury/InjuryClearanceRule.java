package br.com.menthoros.backend.domain.injury;

import br.com.menthoros.backend.entity.Atleta;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Regra de liberação da lesão, sem Spring (add-injury-clearance-flow, D3). Os dois caminhos chamam a mesma
 * regra: o {@code PUT} do cadastro, na transição {@code true → false}, e a confirmação do pedido de liberação.
 *
 * <p>Atleta sem lesão nunca guarda descrição. Na liberação a data de hoje vira {@code dataUltimaLesao}, o
 * que abre a janela de {@code RETURN_TO_TRAINING} no {@code InjuryPolicyResolver}. O histórico guarda só
 * {@code <data> — liberada} e, quando a descrição casa, o(s) tipo(s) em {@link TipoLesao}: o texto livre do atleta fica em {@code tb_injury_event}, que o
 * {@code deleteAtleta} anonimiza, e nunca chega ao prompt por aqui.</p>
 */
public final class InjuryClearanceRule {

    static final String LIBERADA = "liberada";
    static final String DESCRICAO_SEM_LESAO_ATIVA = "descrição sem lesão ativa";

    private InjuryClearanceRule() {
    }

    /**
     * Liberação direta (confirmação do pedido): o atleta ainda tem a lesão ativa e a regra a desmarca.
     * Idempotent: NÃO — acrescenta uma linha ao histórico a cada chamada; o chamador só a invoca na transição.
     */
    public static void apply(Atleta atleta, LocalDate hoje) {
        boolean tinhaLesao = Boolean.TRUE.equals(atleta.getTemLesao());
        String descricaoAnterior = atleta.getDescricaoLesao();
        atleta.setTemLesao(false);
        apply(atleta, tinhaLesao, descricaoAnterior, hoje);
    }

    /**
     * Caminho do {@code PUT}: o estado anterior foi capturado antes do mapper copiar o payload, e
     * {@code atleta.temLesao} já é o valor novo. Com lesão ativa depois da edição, não faz nada.
     * {@code descricaoAnterior} é a descrição de antes da edição: só o tipo reconhecido dela vai para o histórico.
     */
    public static void apply(Atleta atleta, boolean tinhaLesao, String descricaoAnterior, LocalDate hoje) {
        if (Boolean.TRUE.equals(atleta.getTemLesao())) {
            return;
        }
        if (tinhaLesao) {
            atleta.setDataUltimaLesao(hoje);
            acrescentarAoHistorico(atleta, hoje + " — " + LIBERADA + sufixoDeTipos(descricaoAnterior));
        } else if (temTexto(descricaoAnterior)) {
            acrescentarAoHistorico(atleta, hoje + " — " + DESCRICAO_SEM_LESAO_ATIVA);
        }
        atleta.setDescricaoLesao(null);
    }

    private static String sufixoDeTipos(String descricao) {
        List<TipoLesao> tipos = TipoLesao.reconhecidos(descricao);
        return tipos.isEmpty() ? ""
                : tipos.stream().map(TipoLesao::nome).collect(Collectors.joining(", ", " (", ")"));
    }

    private static boolean temTexto(String s) {
        return s != null && !s.isBlank();
    }

    private static void acrescentarAoHistorico(Atleta atleta, String linha) {
        String historico = atleta.getHistoricoLesoes();
        atleta.setHistoricoLesoes(historico == null || historico.isBlank() ? linha : historico + "\n" + linha);
    }
}
