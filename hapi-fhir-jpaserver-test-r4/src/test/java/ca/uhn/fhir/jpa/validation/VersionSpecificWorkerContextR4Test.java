package ca.uhn.fhir.jpa.validation;

import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.jpa.provider.BaseResourceProviderR4Test;
import ca.uhn.fhir.util.ClasspathUtil;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.common.hapi.validation.validator.WorkerContextValidationSupportAdapter;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.ElementDefinition;
import org.hl7.fhir.r4.model.Measure;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static ca.uhn.fhir.test.utilities.validation.ValidationTestUtil.getValidationErrors;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain.CacheConfiguration.defaultValues;

public class VersionSpecificWorkerContextR4Test extends BaseResourceProviderR4Test {
	@Autowired
	private FhirInstanceValidator myInstanceValidator;
	@Autowired
	private IValidationSupport myValidationSupport;

	@Nested
	public class ValidateWithCachePositiveTest {
		@BeforeEach
		public void before() {
			ValidationSupportChain chain = new ValidationSupportChain(defaultValues(), myValidationSupport);
			myInstanceValidator.setValidationSupport(chain);
		}

		@Test
		public void validate_profileResourceFetchedMultipleTimes_returnsNoErrors() {
			// setup
			StructureDefinition profileProcedure = ClasspathUtil.loadResource(myFhirContext, StructureDefinition.class, "validation/practitionerrole/profile-practitionerrole.json");
			myClient.update().resource(profileProcedure).execute();

			Bundle bundle = ClasspathUtil.loadResource(myFhirContext, Bundle.class, "validation/practitionerrole/bundle-with-medicationdispense.json");

			// execute and verify
			List<String> errors = getValidationErrors(myClient, bundle);
			assertThat(errors).isEmpty();
		}
	}

	@Nested
	public class FetchTests {
		private WorkerContextValidationSupportAdapter myWorkerContext;

		@BeforeEach
		public void before() {
			myWorkerContext = WorkerContextValidationSupportAdapter.newVersionSpecificWorkerContextWrapper(myValidationSupport);
		}

		@Test
		public void fetchResource_withStructureDefinition_usesCache() {
			final String resourceUrl = createStructureDefinition();

			// verify that the snapshot is generated
			org.hl7.fhir.model.core.StructureDefinition fetchedStructureDefinition1 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.StructureDefinition.class, resourceUrl);
			assertThat(fetchedStructureDefinition1.hasSnapshot()).isTrue();

			// verify that the sub-subsequent fetchResource returns the same resource instance from the cache
			org.hl7.fhir.model.core.StructureDefinition fetchedStructureDefinition2 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.StructureDefinition.class, resourceUrl);
			assertThat(fetchedStructureDefinition2).isSameAs(fetchedStructureDefinition1);
		}

		@Test
		public void fetchResource_withCodeSystem_cacheIsUsed() {
			final String resourceUrl = "http://example.com/CodeSystem/example-system";

			CodeSystem codeSystem = new CodeSystem();
			codeSystem.setId("CodeSystem/example-system");
			codeSystem.setUrl(resourceUrl);

			myCodeSystemDao.create(codeSystem, mySrd);

			org.hl7.fhir.model.core.CodeSystem fetchedCodeSystem1 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.CodeSystem.class, resourceUrl);

			// verify that the sub-subsequent fetchResource returns the same resource instance from the cache
			org.hl7.fhir.model.core.CodeSystem fetchedCodeSystem2 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.CodeSystem.class, resourceUrl);
			assertThat(fetchedCodeSystem2).isSameAs(fetchedCodeSystem1);
		}

		@Test
		public void fetchResource_cacheIsUsed() {
			final String resourceUrl = "http://example.com/ValueSet/example-set";

			ValueSet valueSet = new ValueSet();
			valueSet.setId("ValueSet/example-set");
			valueSet.setUrl(resourceUrl);

			myValueSetDao.create(valueSet, mySrd);

			org.hl7.fhir.model.core.ValueSet fetchedCodeSystem1 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.ValueSet.class, resourceUrl);

			// verify that the sub-subsequent fetchResource returns the same resource instance from the cache
			org.hl7.fhir.model.core.ValueSet fetchedCodeSystem2 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.ValueSet.class, resourceUrl);
			assertThat(fetchedCodeSystem2).isSameAs(fetchedCodeSystem1);
		}

		@Test
		void fetchResourceVersions_withMeasure_returnsMatchingResource() {
			// setup
			final String measureUrl = "http://example.com/Measure/example-measure";
			final String measureVersion = "1.0.0";
			Measure measure = new Measure();
			measure.setUrl(measureUrl);
			measure.setVersion(measureVersion);
			measure.setName("ExampleMeasure");
			myDaoRegistry.getResourceDao(Measure.class).create(measure, mySrd);

			// execute
			List<org.hl7.fhir.model.core.Measure> results = myWorkerContext.fetchResourceVersions(
				org.hl7.fhir.model.core.Measure.class, measureUrl);

			// validate
			assertThat(results).hasSize(1);
			assertThat(results.get(0).getVersion()).isEqualTo(measureVersion);
		}

		@Test
		void fetchResourceVersions_withNonExistentResource_returnsEmptyList() {
			// execute
			List<org.hl7.fhir.model.core.Measure> results = myWorkerContext.fetchResourceVersions(
				org.hl7.fhir.model.core.Measure.class, "http://example.com/Measure/non-existent");

			// validate
			assertThat(results).isEmpty();
		}

		@Test
		public void fetchResource_expireCache_cacheWorksAsExpected() {
			final String resourceUrl = createStructureDefinition();

			org.hl7.fhir.model.core.StructureDefinition fetchedStructureDefinition1 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.StructureDefinition.class, resourceUrl);

			// simulate cache timeout by invalidating cache
			myValidationSupport.invalidateCaches();

			// verify that the sub-subsequent fetchResource returns a different resource instance from the cache
			org.hl7.fhir.model.core.StructureDefinition fetchedStructureDefinition3 = myWorkerContext.fetchResource(org.hl7.fhir.model.core.StructureDefinition.class, resourceUrl);
			assertThat(fetchedStructureDefinition3).isNotSameAs(fetchedStructureDefinition1);
		}
	}

	private String createStructureDefinition() {
		final String resourceUrl = "http://example.com/StructureDefinition/example-profile-patient";
		StructureDefinition structureDefinition = new StructureDefinition();
		structureDefinition.setId("StructureDefinition/example-profile-patient");
		structureDefinition.setUrl(resourceUrl);
		structureDefinition.setType("Patient");
		structureDefinition.setBaseDefinition("http://hl7.org/fhir/StructureDefinition/Patient");
		structureDefinition.setDerivation(StructureDefinition.TypeDerivationRule.CONSTRAINT);
		ElementDefinition telecomElement = structureDefinition.getDifferential().addElement().setPath("Patient.telecom");
		telecomElement.setMax("1");

		myStructureDefinitionDao.create(structureDefinition, mySrd);

		return resourceUrl;
	}
}
