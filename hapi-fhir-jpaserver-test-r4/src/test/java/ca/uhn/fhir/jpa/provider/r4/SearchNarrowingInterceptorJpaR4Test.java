package ca.uhn.fhir.jpa.provider.r4;

import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.provider.BaseResourceProviderR4Test;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.interceptor.auth.AuthorizedList;
import ca.uhn.fhir.rest.server.interceptor.auth.SearchNarrowingConsentService;
import ca.uhn.fhir.rest.server.interceptor.auth.SearchNarrowingInterceptor;
import ca.uhn.fhir.rest.server.interceptor.consent.ConsentInterceptor;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// Created by Claude Opus 5.5
class SearchNarrowingInterceptorJpaR4Test extends BaseResourceProviderR4Test {

	private static final String CODE_SYSTEM_URL = "http://example.com/CodeSystem/larger-than-limit";
	private static final String VALUE_SET_URL = "http://example.com/ValueSet/with-excludes";
	private static final int CODE_COUNT = 5;
	private static final int MAXIMUM_EXPANSION_SIZE = 3;

	private SearchNarrowingInterceptor myNarrowingInterceptor;
	private ConsentInterceptor myConsentInterceptor;

	@Override
	@AfterEach
	public void after() throws Exception {
		myServer.getRestfulServer().unregisterInterceptor(myNarrowingInterceptor);
		myServer.getRestfulServer().unregisterInterceptor(myConsentInterceptor);
		JpaStorageSettings defaults = new JpaStorageSettings();
		myStorageSettings.setMaximumExpansionSize(defaults.getMaximumExpansionSize());
		myStorageSettings.setPreExpandValueSets(defaults.isPreExpandValueSets());
		super.after();
	}

	@Test
	void search_allowedCodesInALargeValueSetWithExcludesNotPreExpanded_returnsEveryAllowedResource() {
		createLargeValueSetExcludingCode0WithAnObservationPerCode();
		registerNarrowing(new AuthorizedList().addCodeInValueSet("Observation", "code", VALUE_SET_URL));

		Bundle result = searchObservations();

		assertThat(toUnqualifiedVersionlessIdValues(result))
				.containsExactlyInAnyOrder(
						"Observation/code1", "Observation/code2", "Observation/code3", "Observation/code4");
	}

	@Test
	void search_allowedCodesNotInALargeValueSetWithExcludesNotPreExpanded_returnsOnlyAllowedResources() {
		createLargeValueSetExcludingCode0WithAnObservationPerCode();
		registerNarrowing(new AuthorizedList().addCodeNotInValueSet("Observation", "code", VALUE_SET_URL));

		Bundle result = searchObservations();

		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/code0");
	}

	private Bundle searchObservations() {
		return myClient.search().forResource(Observation.class).returnBundle(Bundle.class).execute();
	}

	private void registerNarrowing(AuthorizedList theAuthorizedList) {
		myNarrowingInterceptor = new SearchNarrowingInterceptor() {
			@Override
			protected AuthorizedList buildAuthorizedList(RequestDetails theRequestDetails) {
				return theAuthorizedList;
			}
		};
		myNarrowingInterceptor.setValidationSupport(myValidationSupport);
		myNarrowingInterceptor.setPostFilterLargeValueSetThreshold(MAXIMUM_EXPANSION_SIZE);
		myConsentInterceptor =
				new ConsentInterceptor(new SearchNarrowingConsentService(myValidationSupport, mySearchParamRegistry));
		myServer.getRestfulServer().registerInterceptor(myNarrowingInterceptor);
		myServer.getRestfulServer().registerInterceptor(myConsentInterceptor);
	}

	/**
	 * Cutting the expansion off at the maximum expansion size and then removing {@code code0} leaves fewer codes than
	 * the maximum expansion size.
	 */
	private void createLargeValueSetExcludingCode0WithAnObservationPerCode() {
		myStorageSettings.setPreExpandValueSets(false);

		CodeSystem cs = new CodeSystem();
		cs.setUrl(CODE_SYSTEM_URL);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		for (int i = 0; i < CODE_COUNT; i++) {
			cs.addConcept().setCode("code" + i);
		}
		myCodeSystemDao.create(cs, mySrd);

		ValueSet vs = new ValueSet();
		vs.setUrl(VALUE_SET_URL);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(CODE_SYSTEM_URL);
		vs.getCompose().addExclude().setSystem(CODE_SYSTEM_URL).addConcept().setCode("code0");
		myValueSetDao.create(vs, mySrd);

		for (int i = 0; i < CODE_COUNT; i++) {
			createObservation(withId("code" + i), withObservationCode(CODE_SYSTEM_URL, "code" + i));
		}

		myStorageSettings.setMaximumExpansionSize(MAXIMUM_EXPANSION_SIZE);
		myValidationSupport.invalidateCaches();
	}
}
