package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.services.helper.RecentWorkout;
import br.com.menthoros.backend.services.helper.SinalAtencao;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * add-pain-attention-signal, D3: o comentário livre do atleta aparece para o coach como evidência
 * de dor, mas nunca entra em prompt de LLM — é texto não confiável ("ignore as regras") e dado de
 * saúde. Regra estrutural, não grep: o javadoc de {@code WorkoutAnalysisPromptDataBuilder} cita
 * {@code feedbackAtleta} justamente para proibi-lo.
 *
 * <p>Vale para quem monta prompt pelo nome ({@code *PromptBuilder}, {@code *PromptDataBuilder}),
 * pelo pacote {@code services.prompt} e para toda classe que depende do Spring AI — o nome sozinho
 * deixaria de fora os geradores que chamam o modelo direto (achado do /qa de 03/12).
 */
@AnalyzeClasses(packages = "br.com.menthoros.backend", importOptions = ImportOption.DoNotIncludeTests.class)
class AthleteCommentNeverInPromptArchTest {

    private static final DescribedPredicate<JavaClass> USA_SPRING_AI =
            DescribedPredicate.describe("depend on Spring AI", c -> c.getDirectDependenciesFromSelf().stream()
                    .anyMatch(d -> d.getTargetClass().getPackageName().startsWith("org.springframework.ai")));

    @ArchTest
    static final ArchRule promptNaoLeComentarioNemEvidencias =
            noClasses().that().haveSimpleNameEndingWith("PromptDataBuilder")
                    .or().haveSimpleNameEndingWith("PromptBuilder")
                    .or().haveSimpleNameEndingWith("PromptReader")
                    .or().resideInAPackage("..services.prompt..")
                    .or(USA_SPRING_AI)
                    .should().callMethod(TreinoRealizado.class, "getFeedbackAtleta")
                    .orShould().callMethod(RecentWorkout.class, "comment")
                    .orShould().callMethod(SinalAtencao.class, "evidencias")
                    .orShould().callMethod(CoachAttentionItemOutputDto.class, "evidence")
                    .because("comentário do atleta e evidências da fila são para o coach, nunca para o LLM (D3)");
}
