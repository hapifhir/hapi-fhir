/*-
 * #%L
 * HAPI FHIR JPA Server
 * %%
 * Copyright (C) 2014 - 2026 Smile CDR, Inc.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package ca.uhn.fhir.jpa.term;

import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyModeEnum;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.TerminologyConstants;
import ca.uhn.fhir.jpa.batch2.jobs.term.custom.CustomTerminologyCsvBuilder;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.api.ValidationModeEnum;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.ElementDefinition;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a stored pre-expansion answers after a terminology import changes the codes of a CodeSystem it
 * uses. Nothing is invalidated by hand here, so each test checks that the import alone brings the
 * ValueSet up to date.
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionCodeSystemImportedR4Test extends BaseTermR4Test
		implements ITermValueSetPreExpansionTestDataBuilder {

	private static final String OTHER_CS_URL = "http://example.com/other_code_system";
	private static final String OTHER_VS_URL = "http://example.com/other_value_set";
	private static final String PROFILE_URL = "http://example.com/StructureDefinition/coded-observation";

	@Autowired
	private TerminologyTestHelper myTerminologyTestHelper;

	private TermValueSetPreExpansionTestHelper myPreExpansionHelper;

	@BeforeEach
	void createPreExpansionHelper() {
		myPreExpansionHelper = new TermValueSetPreExpansionTestHelper(
			newTxTemplate(), myTermValueSetDao, myTermValueSetConceptDao, myValueSetDao);
	}

	@Test
	void validateCode_addImportIntoNotPresentCodeSystemPreExpandedEmpty_acceptsTheAddedCode() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a not-present CodeSystem with no codes, as an implementation guide installs one, and a
		// ValueSet including all of it, pre-expanded to nothing
		CodeSystem stub = new CodeSystem();
		stub.setUrl(CS_URL);
		stub.setVersion("1.0");
		stub.setContent(CodeSystem.CodeSystemContentMode.NOTPRESENT);
		stub.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myCodeSystemDao.create(stub, mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isZero();

		// When code A is imported into it in ADD mode
		importCustomTerminology(ImportTerminologyModeEnum.ADD, "A");

		// Then A validates against the ValueSet
		IValidationSupport.CodeValidationResult outcome = validateCode("A");
		assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
	}

	@Test
	void validateCode_addImportIntoPreExpandedCodeSystem_acceptsTheAddedCodeAndLeavesOtherExpansions() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with code A and a ValueSet including all of it, pre-expanded, and an
		// unrelated ValueSet over another CodeSystem, also pre-expanded
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		givenOtherPreExpandedValueSet();
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(1L);
		assertThat(myPreExpansionHelper.findTermValueSet(OTHER_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);

		// When B is imported into the same version in ADD mode
		importCustomTerminology(ImportTerminologyModeEnum.ADD, "B");

		// Then B validates against the ValueSet, and the unrelated ValueSet keeps its expansion
		IValidationSupport.CodeValidationResult outcome = validateCode("B");
		assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
		assertThat(myPreExpansionHelper.findTermValueSet(OTHER_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
	}

	@Test
	void validateCode_removeImportFromPreExpandedCodeSystem_rejectsTheRemovedCode() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with codes A and B, and a ValueSet including all of it, pre-expanded
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

		// When B is removed from the same version in REMOVE mode
		importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

		// Then B no longer validates against the ValueSet, and A still does
		IValidationSupport.CodeValidationResult removed = validateCode("B");
		assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
		IValidationSupport.CodeValidationResult kept = validateCode("A");
		assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
	}

	@Test
	void validateCode_removeImportWithNoStoredExpansion_rejectsTheRemovedCodeItAcceptedBefore() {
		myStorageSettings.setPreExpandValueSets(false);

		// Given a CodeSystem imported with codes A and B, a ValueSet including all of it with no stored
		// expansion, and B validated once so the answer is cached
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		IValidationSupport.CodeValidationResult before = validateCode("B");
		assertThat(before.isOk()).as(before.getMessage()).isTrue();

		// When B is removed from the same version in REMOVE mode
		importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

		// Then B no longer validates against the ValueSet, and A still does
		IValidationSupport.CodeValidationResult removed = validateCode("B");
		assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
		IValidationSupport.CodeValidationResult kept = validateCode("A");
		assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
	}

	@Test
	void validate_removeImportFromPreExpandedCodeSystem_rejectsTheRemovedCodeForARequiredBinding() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with codes A and B, a ValueSet including all of it, pre-expanded, a profile
		// binding Observation.code to the ValueSet, and an Observation with B validated once
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);
		createProfileWithRequiredBindingTo(VS_URL);
		assertHasNoErrors(validateObservationWithCode("B"));

		// When B is removed from the same version in REMOVE mode
		importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

		// Then an Observation with B fails the binding, and one with A still passes
		assertHasErrors(validateObservationWithCode("B"));
		assertHasNoErrors(validateObservationWithCode("A"));
	}

	@Test
	void validateCode_snapshotImportReplacingPreExpandedVersion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with codes A and B, and a ValueSet including all of it, pre-expanded
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

		// When the same version is imported again in SNAPSHOT mode with codes A and C
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

		// Then C validates against the ValueSet and B no longer does
		IValidationSupport.CodeValidationResult added = validateCode("C");
		assertThat(added.isOk()).as(added.getMessage()).isTrue();
		IValidationSupport.CodeValidationResult dropped = validateCode("B");
		assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
	}

	@Test
	void validateCode_snapshotImportWithNoStoredExpansion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
		myStorageSettings.setPreExpandValueSets(false);

		// Given a CodeSystem imported with codes A and B, a ValueSet including all of it with no stored
		// expansion, and B and C validated once so both answers are cached
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		IValidationSupport.CodeValidationResult beforeB = validateCode("B");
		assertThat(beforeB.isOk()).as(beforeB.getMessage()).isTrue();
		IValidationSupport.CodeValidationResult beforeC = validateCode("C");
		assertThat(beforeC.isOk()).as(beforeC.getMessage()).isFalse();

		// When the same version is imported again in SNAPSHOT mode with codes A and C
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

		// Then C validates against the ValueSet and B no longer does
		IValidationSupport.CodeValidationResult added = validateCode("C");
		assertThat(added.isOk()).as(added.getMessage()).isTrue();
		IValidationSupport.CodeValidationResult dropped = validateCode("B");
		assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
	}

	@Test
	void validateCode_snapshotImportOfNewCurrentVersion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given version 1.0 of a CodeSystem imported with codes A and B, and a ValueSet including all of it,
		// pre-expanded against 1.0
		importCustomTerminology("1.0", ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

		// When version 2.0 is imported in SNAPSHOT mode with codes A and C, and becomes current
		importCustomTerminology("2.0", ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

		// Then the ValueSet is NOT_EXPANDED with no stored codes, and expands from 2.0
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		assertThat(myPreExpansionHelper.expandedCodes(VS_URL)).containsExactly("A", "C");

		// and C validates against the ValueSet and B no longer does
		IValidationSupport.CodeValidationResult added = validateCode("C");
		assertThat(added.isOk()).as(added.getMessage()).isTrue();
		IValidationSupport.CodeValidationResult dropped = validateCode("B");
		assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
	}

	/**
	 * An ADD import commits its concepts before its later steps run, so it must not need its final step to
	 * bring the ValueSet up to date.
	 */
	@Test
	void validateCode_addImportFailingAfterItsConceptsAreStored_acceptsTheAddedCode() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with code A, and a ValueSet including all of it, pre-expanded
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(1L);

		// When an ADD import stores B, then fails on a hierarchy file it cannot read
		importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum.ADD, "B");

		// Then B, which the failed import stored, validates against the ValueSet
		IValidationSupport.CodeValidationResult outcome = validateCode("B");
		assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
	}

	@Test
	void validateCode_removeImportFailingAfterItsConceptsAreRemoved_rejectsTheRemovedCode() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem imported with codes A and B, and a ValueSet including all of it, pre-expanded
		importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

		// When a REMOVE import removes B, then fails on a hierarchy file it cannot read
		importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum.REMOVE, "B");

		// Then B, which the failed import removed, no longer validates against the ValueSet, and A still does
		IValidationSupport.CodeValidationResult removed = validateCode("B");
		assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
		IValidationSupport.CodeValidationResult kept = validateCode("A");
		assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
	}

	/**
	 * Control for {@link #validateCode_snapshotImportOfNewCurrentVersion_acceptsTheNewCodeAndRejectsTheDroppedOne}: a
	 * version imported without being made current does not change what the ValueSet expands to.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_newCodeSystemVersionImportedNotCurrent_stillExpandsFromTheCurrentVersion() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet pre-expanded from version 1 of an imported CodeSystem, with code A
		importCustomTerminology("1", ImportTerminologyModeEnum.SNAPSHOT, "A");
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");

		// When version 2, with only code B, is imported without being made current
		importCustomTerminologyWithoutMakingItCurrent("2", ImportTerminologyModeEnum.SNAPSHOT, "B");

		// Then the ValueSet still expands from version 1, to A
		assertThat(myPreExpansionHelper.expandedCodes(VS_URL)).containsExactly("A");
	}

	/** Fails the job in its hierarchy step, after its concepts step has committed. */
	private void importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum theMode, String theCode) {
		CustomTerminologyCsvBuilder concepts = new CustomTerminologyCsvBuilder();
		concepts.addConcept(theCode).withDisplay("Code " + theCode);
		ZipCollectionBuilder files = new ZipCollectionBuilder(false);
		try {
			files.addFileText(concepts.getConceptsCsv(), TerminologyConstants.CUSTOM_CONCEPTS_FILE);
			files.addFileText("NOT_A_HIERARCHY_COLUMN\n" + theCode + "\n", TerminologyConstants.CUSTOM_HIERARCHY_FILE);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		String jobId = myTerminologyTestHelper.startImportCustomJobAndWaitForFailure(CS_URL, "1.0", files, theMode);
		// Stop it retrying the failed step, which would never reach the final step either
		myJobCoordinator.cancelInstance(jobId);
	}

	private void givenOtherPreExpandedValueSet() {
		myCodeSystemDao.create(newCodeSystemWithConcepts(OTHER_CS_URL, "X"), mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(OTHER_VS_URL, OTHER_CS_URL), mySrd);
	}

	/**
	 * Runs the terminology import job for version {@code 1.0} of
	 * {@code CS_URL}, makes that version current, and waits for the job and the pre-expansions it leaves behind.
	 */
	private void importCustomTerminology(ImportTerminologyModeEnum theMode, String... theCodes) {
		importCustomTerminology("1.0", theMode, theCodes);
	}

	private void importCustomTerminology(String theVersion, ImportTerminologyModeEnum theMode, String... theCodes) {
		myTerminologyTestHelper.startImportCustomJobAndWaitForCompletion(
			CS_URL, theVersion, newCustomTerminologyFiles(theCodes), theMode);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	private void createProfileWithRequiredBindingTo(String theValueSetUrl) {
		StructureDefinition profile = new StructureDefinition();
		profile.setUrl(PROFILE_URL);
		profile.setName("CodedObservation");
		profile.setStatus(Enumerations.PublicationStatus.ACTIVE);
		profile.setFhirVersion(Enumerations.FHIRVersion._4_0_1);
		profile.setKind(StructureDefinition.StructureDefinitionKind.RESOURCE);
		profile.setAbstract(false);
		profile.setType("Observation");
		profile.setBaseDefinition("http://hl7.org/fhir/StructureDefinition/Observation");
		profile.setDerivation(StructureDefinition.TypeDerivationRule.CONSTRAINT);
		ElementDefinition root = profile.getDifferential().addElement();
		root.setId("Observation");
		root.setPath("Observation");
		ElementDefinition code = profile.getDifferential().addElement();
		code.setId("Observation.code");
		code.setPath("Observation.code");
		code.getBinding().setStrength(Enumerations.BindingStrength.REQUIRED).setValueSet(theValueSetUrl);
		myStructureDefinitionDao.create(profile, mySrd);
	}

	private OperationOutcome validateObservationWithCode(String theCode) {
		Observation observation = new Observation();
		observation.getMeta().addProfile(PROFILE_URL);
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.getCode().addCoding().setSystem(CS_URL).setCode(theCode).setDisplay("Code " + theCode);
		try {
			MethodOutcome outcome =
				myObservationDao.validate(observation, null, null, null, ValidationModeEnum.CREATE, null, mySrd);
			return (OperationOutcome) outcome.getOperationOutcome();
		} catch (PreconditionFailedException e) {
			return (OperationOutcome) e.getOperationOutcome();
		}
	}

	private IValidationSupport.CodeValidationResult validateCode(String theCode) {
		return myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType(theCode), new CodeType(CS_URL), null, null, null, mySrd);
	}

	// Created by Claude Opus 5.5
	private void importCustomTerminologyWithoutMakingItCurrent(
			String theVersion, ImportTerminologyModeEnum theMode, String... theCodes) {
		myTerminologyTestHelper.startImportCustomJobAndWaitForCompletion(
			CS_URL, theVersion, newCustomTerminologyFiles(theCodes), theMode, true);
		myBatch2JobHelper.awaitNoJobsRunning();
	}
}
