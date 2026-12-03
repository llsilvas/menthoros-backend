package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.Sensacao;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import br.com.menthoros.backend.enums.TreinoExecucaoStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code findWithSensacoesForPainWindow} contra o schema real: carrega {@code sensacoes}, isola o
 * tenant, exclui {@code CANCELADO} e mantém o {@code NULL} (add-pain-attention-signal, task 3.1).
 */
@Transactional
class TreinoRealizadoRepositoryPainWindowIT extends AbstractIntegrationTest {

    @Autowired
    private TreinoRealizadoRepository treinoRealizadoRepository;
    @Autowired
    private AssessoriaRepository assessoriaRepository;
    @Autowired
    private AtletaRepository atletaRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private final LocalDate hoje = LocalDate.of(2026, 11, 11);

    @Test
    @DisplayName("traz a janela com sensações carregadas, conta o NULL e exclui o CANCELADO")
    void janelaComSensacoes() {
        Atleta atleta = seedAtleta();
        TreinoRealizado comDor = novoRealizado(atleta, hoje.minusDays(1), Set.of(Sensacao.DOR, Sensacao.CALOR));
        TreinoRealizado cancelado = novoRealizado(atleta, hoje.minusDays(2), Set.of(Sensacao.DOR));
        cancelado.setStatusSincronizacao(StatusSincronizacao.CANCELADO);
        TreinoRealizado sincronizado = novoRealizado(atleta, hoje.minusDays(3), Set.of());
        sincronizado.setStatusSincronizacao(StatusSincronizacao.SINCRONIZADO);
        TreinoRealizado foraDaJanela = novoRealizado(atleta, hoje.minusDays(7), Set.of(Sensacao.DOR));
        List.of(comDor, cancelado, sincronizado, foraDaJanela).forEach(treinoRealizadoRepository::save);
        entityManager.flush();
        entityManager.clear();

        List<TreinoRealizado> resultado = treinoRealizadoRepository.findWithSensacoesForPainWindow(
                atleta.getAssessoria().getId(), atleta.getId(), hoje.minusDays(6), hoje);

        assertThat(resultado).extracting(TreinoRealizado::getDataTreino)
                .containsExactlyInAnyOrder(hoje.minusDays(1), hoje.minusDays(3));
        TreinoRealizado carregado = resultado.stream()
                .filter(t -> t.getDataTreino().equals(hoje.minusDays(1))).findFirst().orElseThrow();
        assertThat(Hibernate.isInitialized(carregado.getSensacoes())).isTrue();
        assertThat(carregado.getSensacoes()).containsExactlyInAnyOrder(Sensacao.DOR, Sensacao.CALOR);
    }

    @Test
    @DisplayName("treino do atleta em outro tenant não aparece")
    void outroTenant() {
        Atleta atleta = seedAtleta();
        treinoRealizadoRepository.save(novoRealizado(atleta, hoje.minusDays(1), Set.of(Sensacao.DOR)));
        entityManager.flush();
        entityManager.clear();

        List<TreinoRealizado> resultado = treinoRealizadoRepository.findWithSensacoesForPainWindow(
                UUID.randomUUID(), atleta.getId(), hoje.minusDays(6), hoje);

        assertThat(resultado).isEmpty();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private Atleta seedAtleta() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Dor Test");
        assessoria.setDominio("dor-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Dor");
        atleta.setEmail("dor-" + UUID.randomUUID() + "@test.com");
        atleta.setObjetivo("Correr 21km");
        atleta.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private TreinoRealizado novoRealizado(Atleta atleta, LocalDate data, Set<Sensacao> sensacoes) {
        TreinoRealizado tr = new TreinoRealizado();
        tr.setAtleta(atleta);
        tr.setTenantId(atleta.getAssessoria().getId());
        tr.setDataTreino(data);
        tr.setDiaSemana(DiaSemana.SABADO);
        tr.setTipoTreino(TipoTreino.CONTINUO);
        tr.setDuracaoMin(Duration.ofMinutes(40));
        tr.setDistanciaKm(BigDecimal.valueOf(8));
        tr.setFonteDados(FonteDados.MANUAL);
        tr.setStatus(TreinoExecucaoStatus.REALIZADO);
        tr.setSensacoes(new HashSet<>(sensacoes));
        return tr;
    }
}
