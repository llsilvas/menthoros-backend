package br.com.menthoros.backend.services.helper;

import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.PerfilOnboardingAtleta;
import br.com.menthoros.backend.exception.CadastroPendenteException;
import br.com.menthoros.backend.exception.DomainRuleViolationException;
import br.com.menthoros.backend.repository.PerfilOnboardingAtletaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cadastro pendente (add-athlete-minimum-registration): atleta criado sob a regra só recebe plano
 * depois de completar o cadastro uma vez. A pendência encerra em uma direção e nunca reabre.
 */
@Component
@RequiredArgsConstructor
public class CadastroAtletaService {

    public static final String ONBOARDING = "onboarding";

    private static final Map<String, String> ROTULOS = new LinkedHashMap<>();

    static {
        ROTULOS.put("objetivo", "objetivo");
        ROTULOS.put("diasDisponiveis", "dias disponíveis");
        ROTULOS.put("dataNascimento", "data de nascimento");
        ROTULOS.put("sexo", "sexo");
        ROTULOS.put("pesoKg", "peso");
        ROTULOS.put("alturaCm", "altura");
        ROTULOS.put("diaPreferidoLongo", "dia do treino longo");
        ROTULOS.put(ONBOARDING, "onboarding ou liberação para treino");
    }

    private final PerfilOnboardingAtletaRepository perfilRepository;
    private final Clock clock;

    public static boolean pendente(Atleta atleta) {
        return atleta.isRequiresOnboarding() && atleta.getRegistrationCompletedAt() == null;
    }

    /**
     * O que falta no cadastro. Quem já completou não tem faltante; atleta anterior à regra conta só os
     * sete campos; o pendente conta também o onboarding.
     */
    public static List<String> faltantes(Atleta atleta, boolean onboardingConcluido) {
        if (atleta.getRegistrationCompletedAt() != null) {
            return List.of();
        }
        List<String> faltantes = camposFaltantes(atleta);
        if (pendente(atleta) && !onboardingConcluido) {
            faltantes.add(ONBOARDING);
        }
        return faltantes;
    }

    private static List<String> camposFaltantes(Atleta atleta) {
        List<String> faltantes = new ArrayList<>();
        if (atleta.getObjetivo() == null || atleta.getObjetivo().isBlank()) faltantes.add("objetivo");
        var dias = atleta.getDiasDisponiveis();
        if (dias == null || dias.isEmpty()) faltantes.add("diasDisponiveis");
        if (atleta.getDataNascimento() == null) faltantes.add("dataNascimento");
        if (atleta.getSexo() == null) faltantes.add("sexo");
        if (atleta.getPesoKg() == null) faltantes.add("pesoKg");
        if (atleta.getAlturaCm() == null) faltantes.add("alturaCm");
        if (atleta.getDiaPreferidoLongo() == null || dias == null || !dias.contains(atleta.getDiaPreferidoLongo())) {
            faltantes.add("diaPreferidoLongo");
        }
        return faltantes;
    }

    /** Recusa a geração antes de qualquer chamada ao modelo. */
    public void exigirCadastroCompleto(Atleta atleta) {
        if (!pendente(atleta)) {
            return;
        }
        List<String> rotulos = faltantes(atleta, onboardingConcluido(atleta)).stream().map(ROTULOS::get).toList();
        throw new CadastroPendenteException("Cadastro pendente: falta " + String.join(", ", rotulos) + ".");
    }

    /** A liberação não dispensa os sete campos. */
    public static void exigirCamposParaLiberar(Atleta atleta) {
        List<String> faltantes = camposFaltantes(atleta);
        if (pendente(atleta) && !faltantes.isEmpty()) {
            throw new DomainRuleViolationException("Não é possível liberar: falta "
                    + String.join(", ", faltantes.stream().map(ROTULOS::get).toList()) + ".");
        }
    }

    /**
     * Encerra a pendência quando os sete campos estão preenchidos e houve onboarding concluído ou
     * liberação pelo treinador. O chamador detém a transação e a trava da linha do atleta.
     */
    public void encerrarSePronto(Atleta atleta, boolean liberacao) {
        if (!pendente(atleta) || atleta.getAtivo() == null || !atleta.getAtivo().isActive()
                || !camposFaltantes(atleta).isEmpty()) {
            return;
        }
        if (liberacao || onboardingConcluido(atleta)) {
            atleta.setRegistrationCompletedAt(clock.instant());
        }
    }

    private boolean onboardingConcluido(Atleta atleta) {
        return perfilRepository.findByAtletaIdAndTenantId(atleta.getId(), atleta.getAssessoria().getId())
                .map(PerfilOnboardingAtleta::isCompleto)
                .orElse(false);
    }
}
