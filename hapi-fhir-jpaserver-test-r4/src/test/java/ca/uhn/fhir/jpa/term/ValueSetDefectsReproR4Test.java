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

import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.ValueSetExpansionOptions;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import ca.uhn.fhir.jpa.term.TermValueSetPreExpansionLifecycleR4Test.HoldStepInterceptor;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import ca.uhn.fhir.jpa.util.MemoryCacheService;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.STEP_ID_GENERATE_REPORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.awaitility.Awaitility.await;

/**
 * Reproductions of defects in how ValueSets built from other ValueSets are expanded and validated. Each test asserts
 * the correct behaviour, so each fails on a master that has the defect.
 */
// Created by Claude Sonnet 5.5
class ValueSetDefectsReproR4Test extends BaseTermR4Test {

	private static final String CS = "http://example.org/fhir/CodeSystem/cs";
	private static final String EXCLUDED = "http://example.org/fhir/ValueSet/excluded";
	private static final String INNER = "http://example.org/fhir/ValueSet/inner";
	private static final String OUTER = "http://example.org/fhir/ValueSet/outer";
	private static final String BLOCKED = "http://example.org/fhir/ValueSet/blocked";

	/**
	 * N1: with pre-expansion off, an excluded ValueSet is expanded in memory, and its codes are added, not removed.
	 */
	@Test
	void n1_excludedValueSetWithoutStoredExpansion_preExpansionOff_removesItsCodes() {
		myStorageSettings.setPreExpandValueSets(false);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(newValueSet("excluded", EXCLUDED, Enumerations.PublicationStatus.DRAFT).setCompose(compose(CS, "A")), mySrd);
		myValueSetDao.update(newOuterExcluding(EXCLUDED, Enumerations.PublicationStatus.ACTIVE), mySrd);

		assertSoftly(softly -> {
			softly.assertThat(expandedCodes(OUTER)).as("$expand").containsExactly("B", "C");
			softly.assertThat(validate(OUTER, "A").isOk()).as("$validate-code A").isFalse();
		});
	}

	/**
	 * N1: with pre-expansion on, the excluded ValueSet is {@code draft}, so it is never pre-expanded.
	 */
	@Test
	void n1_excludedValueSetWithoutStoredExpansion_preExpansionOn_removesItsCodes() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(newValueSet("excluded", EXCLUDED, Enumerations.PublicationStatus.DRAFT).setCompose(compose(CS, "A")), mySrd);
		myValueSetDao.update(newOuterExcluding(EXCLUDED, Enumerations.PublicationStatus.ACTIVE), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		assertSoftly(softly -> {
			softly.assertThat(storedExpansionCodes(OUTER)).as("stored expansion").containsExactly("B", "C");
			softly.assertThat(expandedCodes(OUTER)).as("$expand").containsExactly("B", "C");
			softly.assertThat(validate(OUTER, "A").isOk()).as("$validate-code A").isFalse();
		});
	}

	/**
	 * N2: a pre-expanded excluded ValueSet is read only up to the capacity the including expansion has left.
	 * The including ValueSet is {@code draft} so that it is expanded on request.
	 */
	@Test
	void n2_excludedValueSetWithStoredExpansion_pageOfOne_removesAllItsCodes() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(newValueSet("excluded", EXCLUDED, Enumerations.PublicationStatus.ACTIVE).setCompose(compose(CS, "A", "B")), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(storedExpansionCodes(EXCLUDED)).containsExactly("A", "B");
		myValueSetDao.update(newOuterExcluding(EXCLUDED, Enumerations.PublicationStatus.DRAFT), mySrd);

		assertSoftly(softly -> {
			softly.assertThat(expandedCodes(OUTER)).as("full $expand").containsExactly("C");
			softly.assertThat(codes(myValueSetDao.expandByIdentifier(OUTER, ValueSetExpansionOptions.forOffsetAndCount(0, 1))))
				.as("$expand?count=1")
				.containsExactly("C");
		});
	}

	/**
	 * N3: the pre-expansion job of a ValueSet that includes a {@code draft} ValueSet ignores that ValueSet's excludes.
	 */
	@Test
	void n3_preExpansionOfValueSetIncludingNotPreExpandedValueSet_appliesTheIncludedValueSetsExcludes() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		ValueSet inner = newValueSet("inner", INNER, Enumerations.PublicationStatus.DRAFT);
		inner.getCompose().addInclude().setSystem(CS);
		inner.getCompose().addExclude().setSystem(CS).addConcept().setCode("B");
		myValueSetDao.update(inner, mySrd);
		ValueSet outer = newValueSet("outer", OUTER, Enumerations.PublicationStatus.ACTIVE);
		outer.getCompose().addInclude().addValueSet(INNER);
		myValueSetDao.update(outer, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		assertSoftly(softly -> {
			softly.assertThat(expandedCodes(INNER)).as("$expand of the included ValueSet").containsExactly("A", "C");
			softly.assertThat(storedExpansionCodes(OUTER)).as("stored expansion").containsExactly("A", "C");
			softly.assertThat(expandedCodes(OUTER)).as("$expand").containsExactly("A", "C");
			softly.assertThat(validate(OUTER, "B").isOk()).as("$validate-code B").isFalse();
		});
	}

	/**
	 * N4: validation against a ValueSet whose included ValueSet cannot be found says "not in the ValueSet" and is
	 * sure of it, where {@code $expand} fails.
	 */
	@Test
	void n4_validateCode_includedValueSetNotFound_isNotDeterminable() {
		myStorageSettings.setPreExpandValueSets(false);
		createCodeSystem("A", "B", "C");
		ValueSet blocked = newValueSet("blocked", BLOCKED, Enumerations.PublicationStatus.ACTIVE);
		blocked.getCompose().addInclude().addValueSet("http://example.org/fhir/ValueSet/does-not-exist");
		myValueSetDao.update(blocked, mySrd);

		assertThatThrownBy(() -> myValueSetDao.expandByIdentifier(BLOCKED, null))
			.as("$expand fails")
			.hasMessageContaining("Unknown ValueSet");
		IValidationSupport.CodeValidationResult result = validate(BLOCKED, "A");
		assertSoftly(softly -> {
			softly.assertThat(result.isOk()).as("is ok").isFalse();
			softly.assertThat(result.isCodeDeterminable()).as("the answer is determinable: %s", result.getMessage()).isFalse();
		});
	}

	/**
	 * N5: while a pre-expansion job has written the new codes and not yet swapped them in, a node that cached the
	 * status {@code EXPANDED} finds a code in both rows of the ValueSet.
	 */
	@Test
	void n5_validateCode_duringReExpansion_answersFromTheExpandedRow() throws InterruptedException {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(newValueSet("outer", OUTER, Enumerations.PublicationStatus.ACTIVE).setCompose(compose(CS)), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(storedExpansionCodes(OUTER)).containsExactly("A", "B", "C");
		assertThat(validate(OUTER, "A").isOk()).as("warms the cache of the row's status").isTrue();

		HoldStepInterceptor hold = new HoldStepInterceptor(STEP_ID_GENERATE_REPORT);
		registerInterceptor(hold);
		try {
			// $invalidate-expansion starts this job
			PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
			parameters.setUrl(OUTER);
			JobInstanceStartRequest request = new JobInstanceStartRequest();
			request.setJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET);
			request.setParameters(parameters);
			myJobCoordinator.startInstance(mySrd, request);
			await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				return hold.isPickedUp();
			});

			// the job has written the new codes to the staging row, and has not swapped them in
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.findAll().stream()
				.filter(concept -> OUTER.equals(concept.getValueSet().getUrl()))
				.count())).isEqualTo(6);

			IValidationSupport.CodeValidationResult[] result = new IValidationSupport.CodeValidationResult[1];
			Throwable[] thrown = new Throwable[1];
			try {
				result[0] = validate(OUTER, "B");
			} catch (RuntimeException e) {
				thrown[0] = e;
			}
			assertSoftly(softly -> {
				softly.assertThat(thrown[0]).as("$validate-code B while the job is held").isNull();
				softly.assertThat(result[0] != null && result[0].isOk()).as("B is in the ValueSet").isTrue();
			});
		} finally {
			hold.release();
			unregisterInterceptor(hold);
		}
		hold.awaitDone(30, TimeUnit.SECONDS);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	/**
	 * N6: another node still caches the status {@code EXPANDED} of a ValueSet whose concepts a CodeSystem change
	 * has deleted. The cache entry of that node is put back after the change.
	 */
	@Test
	void n6_validateCode_afterCodeSystemResetOnAnotherNode_acceptsTheCodesOfTheCodeSystem() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(newValueSet("outer", OUTER, Enumerations.PublicationStatus.ACTIVE).setCompose(compose(CS)), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(validate(OUTER, "A").isOk()).isTrue();
		Optional<TermValueSet> nodeBCache = myMemoryCacheService.getIfPresent(MemoryCacheService.CacheEnum.VALUSSET_URL_TO_VALUESET, OUTER);
		assertThat(nodeBCache).as("the cached row of node B").isNotNull().isPresent();

		// node A stores the CodeSystem again, which resets the ValueSet and clears its own caches only
		CodeSystem codeSystem = newCodeSystem("A", "B", "C", "D");
		myCodeSystemDao.update(codeSystem, mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(storedExpansionCodes(OUTER)).as("reset deleted the concepts").isEmpty();
		assertThat(validate(OUTER, "C").isOk()).as("node A, whose caches were cleared, accepts C").isTrue();
		myMemoryCacheService.put(MemoryCacheService.CacheEnum.VALUSSET_URL_TO_VALUESET, OUTER, nodeBCache);

		assertThat(validate(OUTER, "B").isOk()).as("$validate-code B on node B").isTrue();
	}

	private void createCodeSystem(String... theCodes) {
		myCodeSystemDao.update(newCodeSystem(theCodes), mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
	}

	private static CodeSystem newCodeSystem(String... theCodes) {
		CodeSystem retVal = new CodeSystem();
		retVal.setId("cs");
		retVal.setUrl(CS);
		retVal.setStatus(Enumerations.PublicationStatus.ACTIVE);
		retVal.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		for (String next : theCodes) {
			retVal.addConcept().setCode(next).setDisplay("Code " + next);
		}
		return retVal;
	}

	private static ValueSet newValueSet(String theId, String theUrl, Enumerations.PublicationStatus theStatus) {
		ValueSet retVal = new ValueSet();
		retVal.setId(theId);
		retVal.setUrl(theUrl);
		retVal.setStatus(theStatus);
		return retVal;
	}

	/** A compose section that includes the given codes of a CodeSystem, or all of it if none are given. */
	private static ValueSet.ValueSetComposeComponent compose(String theSystem, String... theCodes) {
		ValueSet.ValueSetComposeComponent retVal = new ValueSet.ValueSetComposeComponent();
		ValueSet.ConceptSetComponent include = retVal.addInclude().setSystem(theSystem);
		for (String next : theCodes) {
			include.addConcept().setCode(next);
		}
		return retVal;
	}

	private static ValueSet newOuterExcluding(String theExcludedUrl, Enumerations.PublicationStatus theStatus) {
		ValueSet retVal = newValueSet("outer", OUTER, theStatus);
		retVal.getCompose().addInclude().setSystem(CS);
		retVal.getCompose().addExclude().addValueSet(theExcludedUrl);
		return retVal;
	}

	private IValidationSupport.CodeValidationResult validate(String theValueSetUrl, String theCode) {
		return myValueSetDao.validateCode(
			new CodeType(theValueSetUrl), null, new CodeType(theCode), new CodeType(CS), null, null, null, mySrd);
	}

	private List<String> expandedCodes(String theValueSetUrl) {
		return codes(myValueSetDao.expandByIdentifier(theValueSetUrl, null));
	}

	private static List<String> codes(ValueSet theExpansion) {
		return theExpansion.getExpansion().getContains().stream()
			.map(ValueSet.ValueSetExpansionContainsComponent::getCode)
			.sorted()
			.toList();
	}

	private List<String> storedExpansionCodes(String theValueSetUrl) {
		return runInTransaction(() -> myTermValueSetConceptDao.findAll().stream()
			.filter(concept -> theValueSetUrl.equals(concept.getValueSet().getUrl()))
			.map(TermValueSetConcept::getCode)
			.sorted()
			.toList());
	}
}
