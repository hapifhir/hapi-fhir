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

import ca.uhn.fhir.jpa.batch2.jobs.term.custom.CustomTerminologyCsvBuilder;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Builds the CodeSystem and ValueSet resources, and the custom terminology import files, that the
 * {@link ca.uhn.fhir.jpa.entity.TermValueSet} pre-expansion tests store. A test class implements it to call the
 * builders directly.
 */
// Created by Claude Opus 5.5
interface ITermValueSetPreExpansionTestDataBuilder {

	/**
	 * Returns an active, complete CodeSystem with one root concept and every other concept as its child.
	 */
	default CodeSystem newHierarchicalCodeSystem(String theUrl, int theConceptCount) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(theUrl);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		CodeSystem.ConceptDefinitionComponent root = cs.addConcept().setCode("root").setDisplay("Root");
		for (int i = 1; i < theConceptCount; i++) {
			root.addConcept().setCode("code-" + i).setDisplay("Code " + i);
		}
		return cs;
	}

	/**
	 * Returns an active, complete CodeSystem with a concept for each code, displayed as "Code" followed by the code.
	 */
	default CodeSystem newCodeSystemWithConcepts(String theUrl, String... theCodes) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(theUrl);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		for (String code : theCodes) {
			cs.addConcept().setCode(code).setDisplay("Code " + code);
		}
		return cs;
	}

	/**
	 * Returns an active ValueSet whose compose includes every concept of the CodeSystem.
	 */
	default ValueSet newValueSetIncludingWholeCodeSystem(String theValueSetUrl, String theCodeSystemUrl) {
		return newValueSetIncludingWholeCodeSystems(theValueSetUrl, theCodeSystemUrl);
	}

	/**
	 * Returns an active ValueSet whose compose has one include per CodeSystem, each including every concept of it.
	 */
	default ValueSet newValueSetIncludingWholeCodeSystems(String theValueSetUrl, String... theCodeSystemUrls) {
		ValueSet vs = new ValueSet();
		vs.setUrl(theValueSetUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		for (String codeSystemUrl : theCodeSystemUrls) {
			vs.getCompose().addInclude().setSystem(codeSystemUrl);
		}
		return vs;
	}

	/**
	 * Returns the files of a custom terminology import with a concept for each code, displayed as "Code" followed
	 * by the code.
	 */
	default ZipCollectionBuilder newCustomTerminologyFiles(String... theCodes) {
		CustomTerminologyCsvBuilder concepts = new CustomTerminologyCsvBuilder();
		for (String code : theCodes) {
			concepts.addConcept(code).withDisplay("Code " + code);
		}
		ZipCollectionBuilder files = new ZipCollectionBuilder(false);
		try {
			files.addCustomTerminology(concepts);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return files;
	}
}
