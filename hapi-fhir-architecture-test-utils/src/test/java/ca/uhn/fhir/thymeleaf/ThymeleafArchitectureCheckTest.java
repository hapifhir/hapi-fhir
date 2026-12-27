package ca.uhn.fhir.thymeleaf;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(
	packages = { "ca.uhn.fhir" },
	importOptions = {ImportOption.DoNotIncludeTests.class}
)
// Created by Claude Opus 5.5
class ThymeleafArchitectureCheckTest {

	@ArchTest
	static final ArchRule contentIsNeverInsertedAsProcessable = ThymeleafArchRules.CONTENT_IS_NEVER_INSERTED_AS_PROCESSABLE;
}
