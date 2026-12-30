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

import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * Pre-expansion of a ValueSet that includes another ValueSet must apply the included ValueSet's excludes, whether or
 * not the included ValueSet is itself pre-expanded.
 *
 * <p>See <a href="https://github.com/hapifhir/hapi-fhir/issues/8992">#8992</a>: when the included ValueSet is not
 * pre-expanded, the pre-expansion job expanded it from its definition into an accumulator that ignored its excludes,
 * so the stored expansion of the including ValueSet held codes the included ValueSet excludes.
 */
class ValueSetPreExpandIncludedExcludesR4Test extends BaseTermR4Test {

	private static final String CS = "http://example.org/fhir/CodeSystem/cs";
	private static final String INNER = "http://example.org/fhir/ValueSet/inner";
	private static final String OUTER = "http://example.org/fhir/ValueSet/outer";

	/**
	 * The included ValueSet is {@code draft}, so it is never pre-expanded and is expanded in memory while the including
	 * ValueSet is pre-expanded.
	 */
	@Test
	void preExpansion_includingNotPreExpandedValueSet_appliesTheIncludedValueSetsExcludes() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(innerExcludingB(Enumerations.PublicationStatus.DRAFT), mySrd);
		myValueSetDao.update(outerIncluding(INNER), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		assertSoftly(softly -> {
			softly.assertThat(expandedCodes(INNER)).as("$expand of the included ValueSet").containsExactly("A", "C");
			softly.assertThat(storedExpansionCodes(OUTER)).as("stored expansion").containsExactly("A", "C");
			softly.assertThat(expandedCodes(OUTER)).as("$expand").containsExactly("A", "C");
			softly.assertThat(validate(OUTER, "B").isOk()).as("$validate-code B").isFalse();
		});
	}

	/**
	 * The included ValueSet is {@code active}, so it is itself pre-expanded, and the excludes must be applied whether
	 * the including ValueSet reads them from the included ValueSet's stored expansion or expands it in memory.
	 */
	@Test
	void preExpansion_includingActiveValueSet_appliesTheIncludedValueSetsExcludes() {
		myStorageSettings.setPreExpandValueSets(true);
		createCodeSystem("A", "B", "C");
		myValueSetDao.update(innerExcludingB(Enumerations.PublicationStatus.ACTIVE), mySrd);
		myValueSetDao.update(outerIncluding(INNER), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		assertSoftly(softly -> {
			softly.assertThat(storedExpansionCodes(INNER)).as("included stored expansion").containsExactly("A", "C");
			softly.assertThat(storedExpansionCodes(OUTER)).as("stored expansion").containsExactly("A", "C");
			softly.assertThat(expandedCodes(OUTER)).as("$expand").containsExactly("A", "C");
			softly.assertThat(validate(OUTER, "B").isOk()).as("$validate-code B").isFalse();
		});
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

	private static ValueSet innerExcludingB(Enumerations.PublicationStatus theStatus) {
		ValueSet retVal = newValueSet("inner", INNER, theStatus);
		retVal.getCompose().addInclude().setSystem(CS);
		retVal.getCompose().addExclude().setSystem(CS).addConcept().setCode("B");
		return retVal;
	}

	private static ValueSet outerIncluding(String theIncludedUrl) {
		ValueSet retVal = newValueSet("outer", OUTER, Enumerations.PublicationStatus.ACTIVE);
		retVal.getCompose().addInclude().addValueSet(theIncludedUrl);
		return retVal;
	}

	private static ValueSet newValueSet(String theId, String theUrl, Enumerations.PublicationStatus theStatus) {
		ValueSet retVal = new ValueSet();
		retVal.setId(theId);
		retVal.setUrl(theUrl);
		retVal.setStatus(theStatus);
		return retVal;
	}

	private ca.uhn.fhir.context.support.IValidationSupport.CodeValidationResult validate(
			String theValueSetUrl, String theCode) {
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
				.map(ca.uhn.fhir.jpa.entity.TermValueSetConcept::getCode)
				.sorted()
				.toList());
	}
}
