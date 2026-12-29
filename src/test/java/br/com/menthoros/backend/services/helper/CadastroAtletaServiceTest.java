package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.enums.AtletaStatus;
import br.com.menthoros.backend.enums.DiaSemana;
import br.com.menthoros.backend.enums.Sexo;
import br.com.menthoros.backend.exception.CadastroPendenteException;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("CadastroAtletaService: pendência em uma direção")
class CadastroAtletaServiceTest {

    private static final Instant AGORA = Instant.parse("2026-12-28T12:00:00Z");

    private final PerfilOnboardingAtletaRepository perfis = mock(PerfilOnboardingAtletaRepository.class);
    private final CadastroAtletaService service =
            new CadastroAtletaService(perfis, Clock.fixed(AGORA, ZoneOffset.UTC));

    private static Atleta completo() {
        Assessoria assessoria = new Assessoria();
        assessoria.setId(UUID.randomUUID());
        Atleta atleta = new Atleta();
        atleta.setId(UUID.randomUUID());
        atleta.setAssessoria(assessoria);
        atleta.setAtivo(AtletaStatus.ATIVO);
        atleta.setRequiresOnboarding(true);
        atleta.setObjetivo("10 km");
        atleta.setDiasDisponiveis(List.of(DiaSemana.SEGUNDA, DiaSemana.SABADO));
        atleta.setDiaPreferidoLongo(DiaSemana.SABADO);
        atleta.setDataNascimento(LocalDate.of(1990, 1, 1));
        atleta.setSexo(Sexo.values()[0]);
        atleta.setPesoKg(BigDecimal.valueOf(70));
        atleta.setAlturaCm(BigDecimal.valueOf(175));
        return atleta;
    }

    private void onboardingConcluido(Atleta atleta) {
        PerfilOnboardingAtleta perfil = new PerfilOnboardingAtleta();
        perfil.setStatus("COMPLETO");
        when(perfis.findByAtletaIdAndTenantId(atleta.getId(), atleta.getAssessoria().getId()))
                .thenReturn(Optional.of(perfil));
    }

    @Test
    void faltantesPorSituacao() {
        Atleta vazio = new Atleta();
        vazio.setRequiresOnboarding(true);
        assertThat(CadastroAtletaService.faltantes(vazio, false)).containsExactly("objetivo", "diasDisponiveis",
                "dataNascimento", "sexo", "pesoKg", "alturaCm", "diaPreferidoLongo", "onboarding");

        vazio.setRequiresOnboarding(false);
        assertThat(CadastroAtletaService.faltantes(vazio, false)).hasSize(7).doesNotContain("onboarding");

        vazio.setRegistrationCompletedAt(AGORA);
        assertThat(CadastroAtletaService.faltantes(vazio, false)).isEmpty();
    }

    @Test
    void diaLongoForaDosDiasConta() {
        Atleta atleta = completo();
        atleta.setDiaPreferidoLongo(DiaSemana.DOMINGO);
        assertThat(CadastroAtletaService.faltantes(atleta, true)).containsExactly("diaPreferidoLongo");
    }

    @Test
    void pendenteRecebeRecusaListandoOQueFalta() {
        Atleta atleta = completo();
        atleta.setPesoKg(null);
        assertThatThrownBy(() -> service.exigirCadastroCompleto(atleta))
                .isInstanceOf(CadastroPendenteException.class)
                .hasMessage("Cadastro pendente: falta peso, onboarding ou liberação para treino.");
    }

    @Test
    void atletaAnteriorARegraNaoEhBloqueado() {
        Atleta atleta = new Atleta();
        assertThatCode(() -> service.exigirCadastroCompleto(atleta)).doesNotThrowAnyException();
    }

    @Test
    void encerraComOnboardingConcluidoOuLiberacao() {
        Atleta semNada = completo();
        service.encerrarSePronto(semNada, false);
        assertThat(semNada.getRegistrationCompletedAt()).isNull();

        service.encerrarSePronto(semNada, true);
        assertThat(semNada.getRegistrationCompletedAt()).isEqualTo(AGORA);

        Atleta comOnboarding = completo();
        onboardingConcluido(comOnboarding);
        service.encerrarSePronto(comOnboarding, false);
        assertThat(comOnboarding.getRegistrationCompletedAt()).isEqualTo(AGORA);
    }

    @Test
    void naoEncerraComCampoFaltandoNemInativo() {
        Atleta faltando = completo();
        faltando.setSexo(null);
        service.encerrarSePronto(faltando, true);

        Atleta inativo = completo();
        inativo.setAtivo(AtletaStatus.INATIVO);
        service.encerrarSePronto(inativo, true);

        assertThat(faltando.getRegistrationCompletedAt()).isNull();
        assertThat(inativo.getRegistrationCompletedAt()).isNull();
    }
}
