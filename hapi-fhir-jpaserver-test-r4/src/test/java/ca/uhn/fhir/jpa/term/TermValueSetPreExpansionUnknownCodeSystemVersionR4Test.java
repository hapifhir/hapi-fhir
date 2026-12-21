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
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.entity.TermCodeSystemVersion;
import ca.uhn.fhir.jpa.entity.TermConcept;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a pre-expansion stores, and what {@code validateCode} then answers from it, when the
 * CodeSystem a compose section names cannot be resolved in the terminology tables. Sibling of
 * {@link TermValueSetPreExpansionLargeCodeSystemR4Test#preExpansion_onLargeCodeSystemHierarchy_expandsAllConcepts}:
 * there the job runs against a CodeSystem that is completely stored, here it runs when the version
 * cannot be resolved at all.
 * <p>
 * R5 {@code ValueSet/$expand}, Out Parameters: <i>"When a server cannot correctly expand a value set
 * because it does not fully understand the code systems (e.g. it has the wrong version, or incomplete
 * definitions) then it SHALL return an error."</i> These tests assert that error, and that nothing is
 * stored for {@code validateCode} to answer from, even though the sections here enumerate their
 * concepts - see <a href="https://github.com/hapifhir/hapi-fhir/issues/8415">#8415</a>.
 * <p>
 * Each defect test is paired with a control differing in one step, so that a failure states
 * something about the unresolved CodeSystem rather than about enumerated includes in general.
 */
// Created by Claude Opus 5
class TermValueSetPreExpansionUnknownCodeSystemVersionR4Test extends BaseTermR4Test {

	private TermValueSetPreExpansionTestHelper myPreExpansionHelper;

	@BeforeEach
	void createPreExpansionHelper() {
		myPreExpansionHelper = new TermValueSetPreExpansionTestHelper(
			newTxTemplate(), myTermValueSetDao, myTermValueSetConceptDao, myValueSetDao);
	}

	@AfterEach
	void resetUseCurrentCodeSystemVersion() {
		setUseCurrentVersionForUnknownCodeSystemVersion(
			new JpaStorageSettings().isUseCurrentVersionForUnknownCodeSystemVersion());
	}

	/**
	 * As {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst},
	 * with {@code useCurrentVersionForUnknownCodeSystemVersion} on: the codes come from the version the
	 * terminology tables store, as for a not-present CodeSystem such as LOINC.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_useCurrentVersionAndIncludeNamesUnknownVersion_storesCodesOfTheCurrentVersion() {
		myStorageSettings.setPreExpandValueSets(true);
		setUseCurrentVersionForUnknownCodeSystemVersion(true);

		// Given a not-present CodeSystem whose version 1.0.0 in the terminology tables has code "A"
		givenCodeSystemVersionWithCodeA();

		// And a ValueSet enumerating "A" and "NOT-STORED" from the uninstalled version 2.0.0
		givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the pre-expansion stores the code version 1.0.0 has
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");
		});

		// And validates against it
		IValidationSupport.CodeValidationResult known = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("A"), new CodeType(CS_URL), null, null, null, mySrd);
		IValidationSupport.CodeValidationResult notStored = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
		assertTrue(known.isOk(), known.getMessage());
		assertFalse(notStored.isOk());
	}

	/**
	 * The recovery for a ValueSet that failed for an unknown CodeSystem version: install
	 * that version, then {@code $invalidate-expansion}, after which the ValueSet expands and validates again.
	 */
	// Created by Claude Opus 5.5
	@Test
	void preExpansion_unknownVersionInstalledThenInvalidated_expandsAndValidates() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet whose pre-expansion failed because it names the uninstalled version 2.0.0
		givenCodeSystemVersionWithCodeA();
		givenValueSetEnumeratingCodes("2.0.0", "A");
		myBatch2JobHelper.awaitNoJobsRunning();
		runInTransaction(() -> assertEquals(
				TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND,
				myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow().getExpansionStatus()));

		// When version 2.0.0 is installed and the expansion invalidated, as $invalidate-expansion does
		CodeSystem version2 = new CodeSystem();
		version2.setUrl(CS_URL);
		version2.setVersion("2.0.0");
		version2.setStatus(Enumerations.PublicationStatus.ACTIVE);
		version2.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		version2.addConcept().setCode("A");
		myCodeSystemDao.create(version2, mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
		PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
		parameters.setUrl(VS_URL);
		JobInstanceStartRequest request = new JobInstanceStartRequest();
		request.setJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET);
		request.setParameters(parameters);
		myJobCoordinator.startInstance(mySrd, request);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is expanded from 2.0.0 and the code validates
		runInTransaction(() -> {
			assertEquals(
					TermValueSetPreExpansionStatusEnum.EXPANDED,
					myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow().getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");
		});
		IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("A"), new CodeType(CS_URL), null, null, null, mySrd);
		assertTrue(outcome.isOk(), outcome.getMessage());
	}

	private void setUseCurrentVersionForUnknownCodeSystemVersion(boolean theUseCurrentVersion) {
		myStorageSettings.setUseCurrentVersionForUnknownCodeSystemVersion(theUseCurrentVersion);
	}

	/**
	 * When the include names a CodeSystem version that is not installed, the terminology tables cannot
	 * resolve it and {@code TermReadSvcImpl.expandValueSetHandleIncludeOrExclude} falls through to the
	 * in-memory expander. The enumerated codes must not be taken at face value there: storing them
	 * would let every later {@code validateCode} accept a code no installed CodeSystem version
	 * contains, attributed to a version that was never read.
	 */
	@Test
	void preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem installed at version 1.0.0, with code "A" and not "NOT-STORED"
		givenCodeSystemVersionWithCodeA();

		// And an active ValueSet enumerating both codes, whose include names the uninstalled version 2.0.0
		givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the expansion fails and stores nothing, because no current version backs the codes
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		});

		// And there is nothing to validate the code against
		IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
		assertFalse(outcome.isOk());
	}

	/**
	 * Control for
	 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}:
	 * the same data with an include that resolves. Keeps that test a statement about the unresolved
	 * version rather than about enumerated includes in general.
	 */
	@Test
	void preExpansion_includeResolvesToInstalledVersion_storesAndValidatesOnlyCodesTheCodeSystemContains() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given the same CodeSystem and enumerated ValueSet, with an include that names no version
		givenCodeSystemVersionWithCodeA();
		givenValueSetEnumeratingCodes(null, "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the code the CodeSystem does not have is filtered out of the pre-expansion
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).containsExactly("A");
		});

		// And it is not accepted from the stored expansion either
		IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
		assertFalse(outcome.isOk());
	}

	/**
	 * The same call as
	 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}
	 * with pre-expansion turned off, so validation resolves the code live instead of reading stored
	 * rows. The live answer must agree with the pre-expanded one: the code is rejected because the
	 * version the include names cannot be found, not accepted from the enumeration.
	 */
	@Test
	void validateCode_preExpansionDisabled_rejectsCodeBecauseTheVersionCannotBeFound() {
		myStorageSettings.setPreExpandValueSets(false);

		// Given the same CodeSystem and ValueSet, with no pre-expansion to answer from
		givenCodeSystemVersionWithCodeA();
		givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the enumerated code is rejected, naming the version that could not be found
		IValidationSupport.CodeValidationResult unknownCode = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
		assertFalse(unknownCode.isOk());
		assertThat(unknownCode.getMessage()).contains(CS_URL).contains("2.0.0");
	}

	/**
	 * Listing concepts must not turn a loud failure into a silent one. With no concepts listed, an
	 * include naming a CodeSystem the server does not have fails the job - that is
	 * {@link TermValueSetPreExpansionValueSetStoredR4Test#preExpansion_onExpansionFailure_persistsExpansionError}.
	 * With concepts listed the server understands the code system no better, so the job fails the
	 * same way. This reverses the allowance #2994 made for enumerated codes in an unknown code system.
	 */
	@Test
	void preExpansion_unknownCodeSystemWithEnumeratedConcepts_failsAndStoresNothingToValidateAgainst() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given an active ValueSet enumerating concepts from a CodeSystem the server does not have
		String unknownSystem = "http://unknown-system-enumerated";
		givenValueSetIncluding(unknownSystem, null, "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the expansion fails and stores nothing
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		});

		// And the enumerated code is not accepted
		IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
			new CodeType(VS_URL),
			null,
			new CodeType("NOT-STORED"),
			new CodeType(unknownSystem),
			null,
			null,
			null,
			mySrd);
		assertFalse(outcome.isOk());
	}

	/**
	 * A filter cannot be applied to a CodeSystem that does not resolve, so there is nothing for the
	 * fallback to copy and the job fails. This is the behaviour the enumerated case should match.
	 */
	@Test
	void preExpansion_includeWithFilterNamesUninstalledCodeSystemVersion_failsTheExpansion() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a CodeSystem installed at 1.0.0, and a ValueSet filtering on the uninstalled 2.0.0
		givenCodeSystemVersionWithCodeA();
		ValueSet vs = new ValueSet();
		vs.setId("ValueSet/vs-filtered-include");
		vs.setUrl(VS_URL);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose()
			.addInclude()
			.setSystem(CS_URL)
			.setVersion("2.0.0")
			.addFilter()
			.setProperty("concept")
			.setOp(ValueSet.FilterOperator.ISA)
			.setValue("A");
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the expansion fails and stores nothing
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		});
	}

	/**
	 * Not confined to not-present CodeSystems: the same thing happens for one whose content the
	 * server stores in full, so this is not the documented compromise for a CodeSystem that cannot
	 * be supplied. Asserts the same outcome as
	 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}.
	 */
	@Test
	void preExpansion_completeCodeSystemAndIncludeNamesUnknownVersion_failsAndStoresNothingToValidateAgainst() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given the CodeSystem stored as COMPLETE rather than NOTPRESENT
		givenCodeSystemVersionWithCodeA(CodeSystem.CodeSystemContentMode.COMPLETE);
		givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the expansion fails here too, so this is not the allowance made for a CodeSystem
		// whose content cannot be supplied
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion(VS_URL)
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(myPreExpansionHelper.storedExpansionCodes(VS_URL)).isEmpty();
		});

		// And there is nothing to validate the code against
		IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
			new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
		assertFalse(outcome.isOk());
	}

	private void givenCodeSystemVersionWithCodeA() {
		givenCodeSystemVersionWithCodeA(CodeSystem.CodeSystemContentMode.NOTPRESENT);
	}

	/**
	 * Installs {@code CS_URL} version 1.0.0 in the terminology tables with the single concept "A",
	 * so that 2.0.0 is a version this server does not have. not-present is how LOINC and SNOMED are
	 * stored; the tests pass COMPLETE to show the behaviour does not depend on it.
	 */
	private void givenCodeSystemVersionWithCodeA(CodeSystem.CodeSystemContentMode theContent) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(CS_URL);
		cs.setVersion("1.0.0");
		cs.setContent(theContent);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		IIdType csId = myCodeSystemDao.create(cs, mySrd).getId().toUnqualified();

		runInTransaction(() -> {
			ResourceTable table = myResourceTableDao
				.findById(csId.getIdPartAsLong())
				.orElseThrow(IllegalArgumentException::new);
			TermCodeSystemVersion codeSystemVersion = new TermCodeSystemVersion();
			codeSystemVersion.setResource(table);
			codeSystemVersion.getConcepts().add(new TermConcept(codeSystemVersion, "A"));
			myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(CS_URL, "CS NAME", "1.0.0", codeSystemVersion, table);
		});
	}

	private void givenValueSetEnumeratingCodes(String theIncludeVersion, String... theCodes) {
		givenValueSetIncluding(CS_URL, theIncludeVersion, theCodes);
	}

	/**
	 * An active ValueSet whose single include enumerates the given codes, naming a CodeSystem
	 * version only when one is given.
	 */
	private void givenValueSetIncluding(String theSystem, String theIncludeVersion, String... theCodes) {
		ValueSet vs = new ValueSet();
		vs.setId("ValueSet/vs-enumerated-concepts");
		vs.setUrl(VS_URL);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		ValueSet.ConceptSetComponent include = vs.getCompose().addInclude().setSystem(theSystem);
		if (theIncludeVersion != null) {
			include.setVersion(theIncludeVersion);
		}
		for (String code : theCodes) {
			include.addConcept().setCode(code);
		}
		myValueSetDao.update(vs, mySrd);
	}

}
