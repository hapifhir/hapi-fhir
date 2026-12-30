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

import ca.uhn.fhir.jpa.api.dao.IFhirResourceDaoValueSet;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetConceptDao;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetDao;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Reads what the {@link TermValueSet} pre-expansion tests assert on: the {@link TermValueSet} row, the codes of its
 * stored expansion, and the codes {@code $expand} returns. {@link ValueSetExpansionR4Test} covers {@code $expand}
 * content and query behaviour generally.
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionTestHelper {

	private final TransactionTemplate myTxTemplate;
	private final ITermValueSetDao myTermValueSetDao;
	private final ITermValueSetConceptDao myTermValueSetConceptDao;
	private final IFhirResourceDaoValueSet<ValueSet> myValueSetDao;

	TermValueSetPreExpansionTestHelper(
			TransactionTemplate theTxTemplate,
			ITermValueSetDao theTermValueSetDao,
			ITermValueSetConceptDao theTermValueSetConceptDao,
			IFhirResourceDaoValueSet<ValueSet> theValueSetDao) {
		myTxTemplate = theTxTemplate;
		myTermValueSetDao = theTermValueSetDao;
		myTermValueSetConceptDao = theTermValueSetConceptDao;
		myValueSetDao = theValueSetDao;
	}

	/**
	 * @return the {@link TermValueSet} of the ValueSet with this URL and no version
	 */
	TermValueSet findTermValueSet(String theUrl) {
		return myTxTemplate.execute(
				t -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl).orElseThrow());
	}

	/**
	 * @return the codes stored for the ValueSet's pre-expansion, sorted
	 */
	List<String> storedExpansionCodes(String theValueSetUrl) {
		return myTxTemplate.execute(t -> myTermValueSetConceptDao.findAll().stream()
				.filter(concept -> theValueSetUrl.equals(concept.getValueSet().getUrl()))
				.map(TermValueSetConcept::getCode)
				.sorted()
				.toList());
	}

	/**
	 * @return the codes {@code $expand} returns for the ValueSet, from its stored expansion or computed on
	 * request, sorted
	 */
	List<String> expandedCodes(String theValueSetUrl) {
		return myValueSetDao.expandByIdentifier(theValueSetUrl, null).getExpansion().getContains().stream()
				.map(ValueSet.ValueSetExpansionContainsComponent::getCode)
				.sorted()
				.toList();
	}
}
