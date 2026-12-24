package br.com.menthoros.backend.repository;

import br.com.menthoros.backend.AbstractIntegrationTest;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PlanoMetaDados;
import br.com.menthoros.backend.entity.PlanoSemanal;
import br.com.menthoros.backend.entity.TreinoPlanejado;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.NivelExperiencia;
import br.com.menthoros.backend.enums.PlanoAssessoria;
import br.com.menthoros.backend.enums.PlanoReviewStatus;
import br.com.menthoros.backend.enums.PlanoStatus;
import br.com.menthoros.backend.enums.StatusSincronizacao;
import br.com.menthoros.backend.enums.TipoTreino;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Seleção de planos para o reenvio ao conectar um canal (fix-push-resend-disconnected, 1.12). */
@Transactional
class PlanoSemanalRepositoryReenvioCanalIT extends AbstractIntegrationTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 12, 20);

    @Autowired private PlanoSemanalRepository planoSemanalRepository;
    @Autowired private TreinoPlanejadoRepository treinoPlanejadoRepository;
    @Autowired private AssessoriaRepository assessoriaRepository;
    @Autowired private AtletaRepository atletaRepository;
    @Autowired private PlanoMetadadosRepository planoMetadadosRepository;

    @Test
    @DisplayName("só o plano aprovado, vigente, do atleta e do tenant, com treino exportável pendente, é selecionado")
    void selecionaApenasOPlanoElegivel() {
        Atleta atleta = seedAtleta();
        UUID tenantId = atleta.getAssessoria().getId();

        PlanoSemanal elegivel = seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE, StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);
        // semanaFim == hoje já entrou acima; os demais cada um com um motivo de exclusão.
        seedPlano(atleta, PlanoReviewStatus.AGUARDANDO_REVISAO, HOJE.plusDays(7), StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);
        seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE.minusDays(1).minusDays(7), StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);
        seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE.plusDays(14), StatusSincronizacao.SINCRONIZADO, TipoTreino.FACIL);
        seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE.plusDays(21), StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.DESCANSO);
        seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE.plusDays(28), StatusSincronizacao.AGUARDANDO_RETRY, TipoTreino.FACIL);
        Atleta outroAtleta = seedAtleta();
        seedPlano(outroAtleta, PlanoReviewStatus.APROVADO, HOJE, StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);

        List<UUID> ids = planoSemanalRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(
                tenantId, atleta.getId(), HOJE);

        assertThat(ids).containsExactly(elegivel.getId());
    }

    @Test
    @DisplayName("plano com DESCANSO e um treino exportável pendente é selecionado")
    void descansoMaisExportavelPendente() {
        Atleta atleta = seedAtleta();
        PlanoSemanal plano = seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE.plusDays(3),
                StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.DESCANSO);
        seedTreino(plano, atleta, StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);

        assertThat(planoSemanalRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(
                atleta.getAssessoria().getId(), atleta.getId(), HOJE)).containsExactly(plano.getId());
    }

    @Test
    @DisplayName("tenant diferente do atleta não seleciona nada")
    void outroTenantNaoSeleciona() {
        Atleta atleta = seedAtleta();
        seedPlano(atleta, PlanoReviewStatus.APROVADO, HOJE, StatusSincronizacao.NAO_SINCRONIZADO, TipoTreino.FACIL);

        assertThat(planoSemanalRepository.findIdsAprovadosVigentesComTreinoNaoSincronizado(
                UUID.randomUUID(), atleta.getId(), HOJE)).isEmpty();
    }

    private Atleta seedAtleta() {
        Assessoria assessoria = new Assessoria();
        assessoria.setNome("Assessoria Reenvio Canal");
        assessoria.setDominio("reenvio-canal-" + UUID.randomUUID());
        assessoria.setPlano(PlanoAssessoria.BASIC);
        assessoria = assessoriaRepository.save(assessoria);

        Atleta atleta = new Atleta();
        atleta.setNome("Atleta Reenvio");
        atleta.setEmail("reenvio-" + UUID.randomUUID() + "@test.com");
        atleta.setObjetivo("Correr 10km");
        atleta.setNivelExperiencia(NivelExperiencia.INTERMEDIARIO);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setAssessoria(assessoria);
        return atletaRepository.save(atleta);
    }

    private PlanoSemanal seedPlano(Atleta atleta, PlanoReviewStatus review, LocalDate semanaFim,
                                   StatusSincronizacao statusTreino, TipoTreino tipo) {
        PlanoMetaDados meta = new PlanoMetaDados();
        meta.setAtleta(atleta);
        meta.setAssessoria(atleta.getAssessoria());
        meta.setDiaPreferidoLongo(DiaSemana.SABADO);
        meta = planoMetadadosRepository.save(meta);

        PlanoSemanal plano = new PlanoSemanal();
        plano.setAtleta(atleta);
        plano.setAssessoria(atleta.getAssessoria());
        plano.setPlanoMetaDados(meta);
        plano.setSemanaInicio(semanaFim.minusDays(6));
        plano.setSemanaFim(semanaFim);
        plano.setVolumePlanejadoKm(BigDecimal.valueOf(30));
        plano.setStatus(PlanoStatus.EM_ANDAMENTO);
        plano.setReviewStatus(review);
        plano.setObjetivoSemanal("Semana de teste");
        plano = planoSemanalRepository.save(plano);
        seedTreino(plano, atleta, statusTreino, tipo);
        return plano;
    }

    private void seedTreino(PlanoSemanal plano, Atleta atleta, StatusSincronizacao status, TipoTreino tipo) {
        TreinoPlanejado t = new TreinoPlanejado();
        t.setPlanoSemanal(plano);
        t.setAtleta(atleta);
        t.setTenantId(atleta.getAssessoria().getId());
        t.setDataTreino(plano.getSemanaFim());
        t.setDiaSemana(DiaSemana.SABADO);
        t.setTipoTreino(tipo);
        t.setDuracaoMin(Duration.ofMinutes(30));
        t.setStatusSincronizacao(status);
        t.setTentativasSincronizacao(0);
        treinoPlanejadoRepository.save(t);
    }
}
