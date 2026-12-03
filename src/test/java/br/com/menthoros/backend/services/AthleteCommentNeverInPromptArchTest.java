package br.com.menthoros.backend.services;

import br.com.menthoros.backend.dto.output.CoachAttentionItemOutputDto;
import br.com.menthoros.backend.entity.TreinoRealizado;
import br.com.menthoros.backend.services.helper.SinalAtencao;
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
 */
@AnalyzeClasses(packages = "br.com.menthoros.backend", importOptions = ImportOption.DoNotIncludeTests.class)
class AthleteCommentNeverInPromptArchTest {

    @ArchTest
    static final ArchRule promptNaoLeComentarioNemEvidencias =
            noClasses().that().haveSimpleNameEndingWith("PromptDataBuilder")
                    .or().haveSimpleNameEndingWith("PromptBuilder")
                    .should().callMethod(TreinoRealizado.class, "getFeedbackAtleta")
                    .orShould().callMethod(SinalAtencao.class, "evidencias")
                    .orShould().callMethod(CoachAttentionItemOutputDto.class, "evidence")
                    .because("comentário do atleta e evidências da fila são para o coach, nunca para o LLM (D3)");
}
