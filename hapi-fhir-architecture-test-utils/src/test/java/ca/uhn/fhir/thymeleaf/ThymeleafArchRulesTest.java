package ca.uhn.fhir.thymeleaf;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;
import org.thymeleaf.model.IModel;
import org.thymeleaf.processor.element.IElementTagStructureHandler;

import static org.assertj.core.api.Assertions.assertThat;

// Created by Claude Opus 5.5
class ThymeleafArchRulesTest {

	@Test
	void testContentIsNeverInsertedAsProcessable_whenFlagIsTrueOrAVariable_reportsEveryCall() {
		JavaClasses classes = new ClassFileImporter().importClasses(ProcessorPassingTrueOrAVariable.class);

		EvaluationResult result = ThymeleafArchRules.CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE.evaluate(classes);

		assertThat(result.getFailureReport().getDetails())
				.hasSize(5)
				.anySatisfy(detail -> assertThat(detail).contains(".replaceWithText(").contains("calls replaceWith"))
				.anySatisfy(detail -> assertThat(detail).contains(".replaceWithModel(").contains("calls replaceWith"))
				.anySatisfy(detail -> assertThat(detail).contains(".setBodyText(").contains("calls setBody"))
				.anySatisfy(detail -> assertThat(detail).contains(".setBodyModel(").contains("calls setBody"))
				.anySatisfy(detail ->
						assertThat(detail).contains(".insertAfter(").contains("calls insertImmediatelyAfter"));
	}

	@Test
	void testContentIsNeverInsertedAsProcessable_whenFlagIsLiteralFalse_reportsNothing() {
		JavaClasses classes = new ClassFileImporter().importClasses(ProcessorPassingFalse.class);

		EvaluationResult result = ThymeleafArchRules.CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE.evaluate(classes);

		assertThat(result.hasViolation()).isFalse();
	}

	private static class ProcessorPassingTrueOrAVariable {
		void replaceWithText(IElementTagStructureHandler theHandler) {
			theHandler.replaceWith("text", true);
		}

		void replaceWithModel(IElementTagStructureHandler theHandler, IModel theModel) {
			theHandler.replaceWith(theModel, true);
		}

		void setBodyText(IElementTagStructureHandler theHandler, boolean theProcessable) {
			theHandler.setBody("text", theProcessable);
		}

		void setBodyModel(IElementTagStructureHandler theHandler, IModel theModel) {
			theHandler.setBody(theModel, true);
		}

		void insertAfter(IElementTagStructureHandler theHandler, IModel theModel) {
			theHandler.insertImmediatelyAfter(theModel, true);
		}
	}

	private static class ProcessorPassingFalse {
		void insertEverything(IElementTagStructureHandler theHandler, IModel theModel) {
			theHandler.replaceWith("text", false);
			theHandler.replaceWith(theModel, false);
			theHandler.setBody("text", false);
			theHandler.setBody(theModel, false);
			theHandler.insertImmediatelyAfter(theModel, false);
		}
	}
}
