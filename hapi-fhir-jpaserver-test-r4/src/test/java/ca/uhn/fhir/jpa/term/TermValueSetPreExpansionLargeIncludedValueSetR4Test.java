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
import ca.uhn.fhir.context.support.ValueSetExpansionOptions;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.search.builder.SearchBuilder;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A ValueSet that includes another ValueSet with more codes than
 * {@link JpaStorageSettings#getMaximumExpansionSize()}. The maximum limits what a request may expand,
 * not what a pre-expansion stores, so the pre-expansion of the including ValueSet stores every code of
 * the included one, whether that one is pre-expanded already or not. Likewise, a ValueSet that excludes
 * such a ValueSet is pre-expanded without any of its codes.
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionLargeIncludedValueSetR4Test extends BaseTermR4Test
		implements ITermValueSetPreExpansionTestDataBuilder {

	private static final String INCLUDING_VS_URL = "http://example.com/including_value_set";
	private static final String OTHER_CS_URL = "http://example.com/other_code_system";
	private static final int MAXIMUM_EXPANSION_SIZE = 10;
	private static final int INCLUDED_CODE_COUNT = MAXIMUM_EXPANSION_SIZE + 5;

	private TermValueSetPreExpansionTestHelper myPreExpansionHelper;

	@BeforeEach
	void createPreExpansionHelper() {
		myPreExpansionHelper = new TermValueSetPreExpansionTestHelper(
			newTxTemplate(), myTermValueSetDao, myTermValueSetConceptDao, myValueSetDao);
	}

	@BeforeEach
	void lowerTheMaximumExpansionSize() {
		myStorageSettings.setMaximumExpansionSize(MAXIMUM_EXPANSION_SIZE);
	}

	@AfterEach
	void resetThePageSize() {
		SearchBuilder.setMaxPageSizeForTest(null);
	}

	@Test
	void preExpansion_includedValueSetPreExpanded_storesEveryCodeOfTheIncludedValueSet() {
		myStorageSettings.setPreExpandValueSets(true);
		givenCodeSystemAndValueSetIncludingAllOfIt();
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);

		myValueSetDao.create(newIncludingValueSet(), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL))
			.containsExactlyInAnyOrderElementsOf(includedCodes());
		assertThat(validateLastIncludedCode().isOk()).isTrue();
		assertExpandPagesThroughEveryIncludedCode();
	}

	@Test
	void preExpansion_includedValueSetPreExpanded_readsTheIncludedValueSetOnePageAtATime() {
		myStorageSettings.setPreExpandValueSets(true);
		SearchBuilder.setMaxPageSizeForTest(50);
		List<String> codes = codes(120);
		givenCodeSystemAndValueSetIncluding(codes);
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		myCaptureQueriesListener.clear();
		myValueSetDao.create(newIncludingValueSet(), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(myCaptureQueriesListener.getSelectQueries())
			.extracting(query -> query.getSql(true, false).toLowerCase())
			.filteredOn(sql -> sql.contains("trm_valueset_c_designation") && sql.contains("concept_valueset_order>="))
			.as("120 codes read in pages of 50")
			.hasSize(3);
		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL))
			.containsExactlyInAnyOrderElementsOf(codes);
	}

	@Test
	void preExpansion_includedValueSetNotPreExpanded_storesEveryCodeOfTheIncludedValueSet() {
		myStorageSettings.setPreExpandValueSets(false);
		givenCodeSystemAndValueSetIncludingAllOfIt();
		myStorageSettings.setPreExpandValueSets(true);

		myValueSetDao.create(newIncludingValueSet(), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL)))
			.as("The included ValueSet was stored with pre-expansion off, so it has no pre-expansion to read")
			.isEmpty();
		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL))
			.containsExactlyInAnyOrderElementsOf(includedCodes());
		assertThat(validateLastIncludedCode().isOk()).isTrue();
		assertExpandPagesThroughEveryIncludedCode();
	}

	@Test
	void preExpansion_excludedValueSetPreExpanded_storesNoCodeOfTheExcludedValueSet() {
		myStorageSettings.setPreExpandValueSets(true);
		givenCodeSystemAndValueSetIncludingAllOfIt();
		List<String> otherCodes = List.of("other-1", "other-2");
		givenOtherCodeSystem(otherCodes);
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);
		assertThat(myPreExpansionHelper.findTermValueSet(VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);

		ValueSet vs = newValueSetIncludingWholeCodeSystems(INCLUDING_VS_URL, CS_URL, OTHER_CS_URL);
		vs.getCompose().addExclude().addValueSet(VS_URL);
		myValueSetDao.create(vs, newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(myPreExpansionHelper.findTermValueSet(INCLUDING_VS_URL).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(myPreExpansionHelper.storedExpansionCodes(INCLUDING_VS_URL))
			.containsExactlyInAnyOrderElementsOf(otherCodes);
		assertThat(validateLastIncludedCode().isOk()).isFalse();
	}

	/**
	 * A request expands at most the maximum, so the codes past it are read as a second page.
	 */
	private void assertExpandPagesThroughEveryIncludedCode() {
		ValueSetExpansionOptions secondPage = new ValueSetExpansionOptions()
			.setOffset(MAXIMUM_EXPANSION_SIZE)
			.setCount(MAXIMUM_EXPANSION_SIZE);
		ValueSet expansion = myTermSvc.expandValueSet(secondPage, INCLUDING_VS_URL);
		assertThat(expansion.getExpansion().getTotal()).isEqualTo(INCLUDED_CODE_COUNT);
		assertThat(expansion.getExpansion().getContains())
			.extracting(ValueSet.ValueSetExpansionContainsComponent::getCode)
			.containsExactlyInAnyOrderElementsOf(includedCodes().subList(MAXIMUM_EXPANSION_SIZE, INCLUDED_CODE_COUNT));
	}

	private void givenCodeSystemAndValueSetIncludingAllOfIt() {
		givenCodeSystemAndValueSetIncluding(includedCodes());
	}

	private void givenCodeSystemAndValueSetIncluding(List<String> theCodes) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(CS_URL);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		theCodes.forEach(code -> cs.addConcept().setCode(code));
		myCodeSystemDao.create(cs, newSrd());
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd());
	}

	private void givenOtherCodeSystem(List<String> theCodes) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(OTHER_CS_URL);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		theCodes.forEach(code -> cs.addConcept().setCode(code));
		myCodeSystemDao.create(cs, newSrd());
	}

	private ValueSet newIncludingValueSet() {
		ValueSet vs = new ValueSet();
		vs.setUrl(INCLUDING_VS_URL);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().addValueSet(VS_URL);
		return vs;
	}

	private List<String> includedCodes() {
		return codes(INCLUDED_CODE_COUNT);
	}

	private List<String> codes(int theCount) {
		return IntStream.rangeClosed(1, theCount).mapToObj(i -> "code-" + i).toList();
	}

	private String lastIncludedCode() {
		return "code-" + INCLUDED_CODE_COUNT;
	}

	private IValidationSupport.CodeValidationResult validateLastIncludedCode() {
		return myValueSetDao.validateCode(
			new CodeType(INCLUDING_VS_URL),
			null,
			new CodeType(lastIncludedCode()),
			new CodeType(CS_URL),
			null,
			null,
			null,
			mySrd);
	}
}
