package br.com.menthoros.backend.services;

import br.com.menthoros.backend.entity.InjuryEvent;
import br.com.menthoros.backend.repository.InjuryEventRepository;
import br.com.menthoros.backend.services.helper.InjuryEventSignal;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * add-injury-clearance-flow, CA13: a observação do coach numa decisão ({@code tb_injury_event.text})
 * e o texto do reporte nunca entram em prompt de LLM; o prompt só lê {@code descricaoLesao} e
 * {@code historicoLesoes} do atleta, como antes. Mesmo escopo de {@link AthleteCommentNeverInPromptArchTest}:
 * quem monta prompt por nome, o pacote {@code services.prompt} e quem depende do Spring AI.
 */
@AnalyzeClasses(packages = "br.com.menthoros.backend", importOptions = ImportOption.DoNotIncludeTests.class)
class CoachInjuryNoteNeverInPromptArchTest {

    private static final DescribedPredicate<JavaClass> USA_SPRING_AI =
            DescribedPredicate.describe("depend on Spring AI", c -> c.getDirectDependenciesFromSelf().stream()
                    .anyMatch(d -> d.getTargetClass().getPackageName().startsWith("org.springframework.ai")));

    @ArchTest
    static final ArchRule promptNaoLeATrilhaDeLesao =
            noClasses().that().haveSimpleNameEndingWith("PromptDataBuilder")
                    .or().haveSimpleNameEndingWith("PromptBuilder")
                    .or().haveSimpleNameEndingWith("PromptReader")
                    .or().resideInAPackage("..services.prompt..")
                    .or(USA_SPRING_AI)
                    .should().dependOnClassesThat().areAssignableTo(InjuryEvent.class)
                    .orShould().dependOnClassesThat().areAssignableTo(InjuryEventRepository.class)
                    .orShould().dependOnClassesThat().areAssignableTo(InjuryEventSignal.class)
                    .because("a observação do coach e o texto do reporte são dado de saúde e texto não confiável (CA13)");
}
