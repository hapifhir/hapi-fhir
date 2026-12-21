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

import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyModeEnum;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import org.hl7.fhir.r4.model.CodeSystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.STEP_ID_LOAD_ALL_CONCEPT_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Storing a CodeSystem resets the ValueSets that use it to {@code NOT_EXPANDED}, both expanded and failed ones, and
 * starts no pre-expansion. Until they are pre-expanded again, they are expanded from the current codes on each
 * request.
 * <p>
 * A CodeSystem stored while a ValueSet that includes it is pre-expanded must not leave the ValueSet expanded
 * without the CodeSystem's codes.
 * {@link #preExpansion_codeSystemStoredBeforeTheJobWroteAnyOfItsCodes_discardsTheJobsExpansion} and
 * {@link #preExpansion_codeSystemStoredAfterTheJobWroteSomeOfItsCodes_discardsTheJobsExpansion} hold the job after
 * it has written its concepts and before it activates them, then store the CodeSystem. The job's result is
 * discarded, so the ValueSet stays {@code NOT_EXPANDED} and is expanded from the current codes on request.
 *
 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8948">Issue #8948</a>
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionCodeSystemStoredR4Test extends BaseTermR4Test
		implements ITermValueSetPreExpansionTestDataBuilder {

	private static final String STORED_CS_URL = "http://cs-stored-during-preexpansion";
	private static final String OTHER_CS_URL = "http://cs-other-during-preexpansion";
	private static final String INCLUDING_VS_URL = "http://vs-codesystem-stored-during-preexpansion";

	@Autowired
	private TerminologyTestHelper myTerminologyTestHelper;

	private TermValueSetPreExpansionTestHelper myPreExpansionHelper;

	@BeforeEach
	void createPreExpansionHelper() {
		myPreExpansionHelper = new TermValueSetPreExpansionTestHelper(
			newTxTemplate(), myTermValueSetDao, myTermValueSetConceptDao, myValueSetDao);
	}

	@Test
	void preExpansion_onCodeSystemContentUpdate_resetsTheExpansionAndStartsNoPreExpansion() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet pre-expanded against a CodeSystem with code A
		CodeSystem cs = givenValueSetPreExpandedWithCodeA();
		int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

		// When the CodeSystem is updated to have only code B
		cs.getConcept().clear();
		cs.addConcept().setCode("B").setDisplay("Code B");
		myCodeSystemDao.update(cs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is NOT_EXPANDED with no timestamp or stored codes, no pre-expansion is started, and it
		// expands to B
		TermValueSet termValueSet = myPreExpansionHelper.findTermValueSet(VS_URL);
		assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, termValueSet.getExpansionStatus());
		assertThat(termValueSet.getExpansionTimestamp()).isNull();
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(preExpansionJobCount);
		assertThat(myPreExpansionHelper.expandedCodes(VS_URL)).containsExactly("B");
	}

	/**
	 * The ValueSet is not stored again: creating the CodeSystem its pre-expansion could not find is enough to reset
	 * it.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet including all of a CodeSystem the server does not have yet, so its pre-expansion fails
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		String expansionError = assertFailedWithError();
		int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

		// When the CodeSystem is created with A
		myCodeSystemDao.create(newCodeSystemWithConcepts(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is NOT_EXPANDED keeping its error, no pre-expansion is started, and it expands to A
		assertResetToNotExpanded(expansionError, preExpansionJobCount);
		assertThat(myPreExpansionHelper.expandedCodes(VS_URL)).containsExactly("A");
	}

	/**
	 * Control for {@link #preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded}: a
	 * CodeSystem the ValueSet does not use leaves it failed.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_otherCodeSystemCreatedAfterExpansionFailed_leavesTheValueSetFailed() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet whose pre-expansion failed because its CodeSystem is missing
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

		// When a CodeSystem with another URL is created
		myCodeSystemDao.create(newCodeSystemWithConcepts("http://other-code-system", "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then no pre-expansion is started, and the ValueSet stays failed
		assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(preExpansionJobCount);
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
	}

	/**
	 * Marking a ValueSet as failed leaves the codes of its earlier expansion stored, so a failed ValueSet can still
	 * have stored codes of the CodeSystem it uses. Storing the CodeSystem again must drop them, keeping the failure
	 * reason.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_codeSystemStoredAfterExpansionFailedKeepingEarlierCodes_resetsTheValueSetAndDropsTheCodes() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet pre-expanded with A, then marked as failed, which keeps A stored
		CodeSystem codeSystem = newCodeSystemWithConcepts(CS_URL, "A");
		codeSystem.setId("cs-failed-keeping-codes");
		myCodeSystemDao.update(codeSystem, mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		myTermValueSetStorageSvc.markValueSetAsFailedToExpand(VS_URL, null, "the failure");
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");
		int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

		// When the CodeSystem is stored again with A and B
		codeSystem.addConcept().setCode("B").setDisplay("Code B");
		myCodeSystemDao.update(codeSystem, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is NOT_EXPANDED keeping its error but not the earlier codes, and no pre-expansion is
		// started
		assertResetToNotExpanded("the failure", preExpansionJobCount);
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
	}

	/**
	 * As {@link #preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded}, but through the
	 * terminology import job.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_codeSystemImportedAfterExpansionFailed_resetsTheValueSetToNotExpanded() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet including all of a CodeSystem the server does not have yet, so its pre-expansion fails
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		String expansionError = assertFailedWithError();
		int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

		// When the CodeSystem is imported with A
		myTerminologyTestHelper.startImportCustomJobAndWaitForCompletion(
			CS_URL, "1", newCustomTerminologyFiles("A"), ImportTerminologyModeEnum.SNAPSHOT);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is NOT_EXPANDED keeping its error, no pre-expansion is started, and it expands to A
		assertResetToNotExpanded(expansionError, preExpansionJobCount);
		assertThat(myPreExpansionHelper.expandedCodes(VS_URL)).containsExactly("A");
	}

	/**
	 * The job has written none of the stored CodeSystem's codes when the CodeSystem is stored.
	 */
	@Test
	void preExpansion_codeSystemStoredBeforeTheJobWroteAnyOfItsCodes_discardsTheJobsExpansion()
			throws InterruptedException {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet including a not-present placeholder of one CodeSystem, and another with code B
		CodeSystem storedCodeSystem = newCodeSystemWithConcepts(STORED_CS_URL);
		storedCodeSystem.setId("cs-stored-during-preexpansion");
		storedCodeSystem.setContent(CodeSystem.CodeSystemContentMode.NOTPRESENT);
		myCodeSystemDao.update(storedCodeSystem, mySrd);
		CodeSystem otherCodeSystem = newCodeSystemWithConcepts(OTHER_CS_URL, "B");
		otherCodeSystem.setId("cs-other-during-preexpansion");
		myCodeSystemDao.update(otherCodeSystem, mySrd);

		HoldPreExpansionStepInterceptor hold = new HoldPreExpansionStepInterceptor(STEP_ID_LOAD_ALL_CONCEPT_IDS);
		registerInterceptor(hold);
		try {
			// and its pre-expansion held after writing B
			myValueSetDao.create(
				newValueSetIncludingWholeCodeSystems(INCLUDING_VS_URL, STORED_CS_URL, OTHER_CS_URL), mySrd);
			hold.awaitPickedUp(myBatch2JobHelper);

			// When the placeholder is stored with A
			storedCodeSystem.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
			storedCodeSystem.addConcept().setCode("A").setDisplay("Code A");
			myCodeSystemDao.update(storedCodeSystem, mySrd);

			// and the held job finishes
			hold.release();
			assertTrue(hold.awaitDone(30, TimeUnit.SECONDS));
		} finally {
			hold.release();
			unregisterInterceptor(hold);
		}
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the job's expansion, which lacks A, is not stored, and the ValueSet expands to A and B
		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL)).isEmpty();
		assertThat(myPreExpansionHelper.expandedCodes(INCLUDING_VS_URL)).containsExactly("A", "B");
	}

	/**
	 * The job has written some of the stored CodeSystem's codes when the CodeSystem is stored.
	 */
	@Test
	void preExpansion_codeSystemStoredAfterTheJobWroteSomeOfItsCodes_discardsTheJobsExpansion()
			throws InterruptedException {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet including a CodeSystem with code A
		CodeSystem storedCodeSystem = newCodeSystemWithConcepts(STORED_CS_URL, "A");
		storedCodeSystem.setId("cs-stored-during-preexpansion");
		myCodeSystemDao.update(storedCodeSystem, mySrd);

		HoldPreExpansionStepInterceptor hold = new HoldPreExpansionStepInterceptor(STEP_ID_LOAD_ALL_CONCEPT_IDS);
		registerInterceptor(hold);
		try {
			// and its pre-expansion held after writing A
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(INCLUDING_VS_URL, STORED_CS_URL), mySrd);
			hold.awaitPickedUp(myBatch2JobHelper);

			// When the CodeSystem is stored with A and C
			storedCodeSystem.addConcept().setCode("C").setDisplay("Code C");
			myCodeSystemDao.update(storedCodeSystem, mySrd);

			// and the held job finishes
			hold.release();
			assertTrue(hold.awaitDone(30, TimeUnit.SECONDS));
		} finally {
			hold.release();
			unregisterInterceptor(hold);
		}
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the job's expansion, which lacks C, is not stored, and the ValueSet expands to A and C
		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL)).isEmpty();
		assertThat(myPreExpansionHelper.expandedCodes(INCLUDING_VS_URL)).containsExactly("A", "C");
	}

	private String assertFailedWithError() {
		TermValueSet termValueSet = myPreExpansionHelper.findTermValueSet(VS_URL);
		assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
		assertThat(termValueSet.getExpansionError()).isNotBlank();
		return termValueSet.getExpansionError();
	}

	private void assertResetToNotExpanded(String theExpansionError, int thePreExpansionJobCount) {
		TermValueSet termValueSet = myPreExpansionHelper.findTermValueSet(VS_URL);
		assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, termValueSet.getExpansionStatus());
		assertThat(termValueSet.getExpansionError()).isEqualTo(theExpansionError);
		assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(thePreExpansionJobCount);
	}

	private CodeSystem givenValueSetPreExpandedWithCodeA() {
		CodeSystem cs = newCodeSystemWithConcepts(CS_URL, "A");
		cs.setId("cs-with-code-a");
		myCodeSystemDao.update(cs, mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		TermValueSet termValueSet = myPreExpansionHelper.findTermValueSet(VS_URL);
		assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
		assertThat(termValueSet.getExpansionTimestamp()).isNotNull();
		assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");
		return cs;
	}
}
