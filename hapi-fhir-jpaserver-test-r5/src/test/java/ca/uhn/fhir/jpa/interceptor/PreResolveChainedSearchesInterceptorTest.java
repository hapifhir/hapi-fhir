package ca.uhn.fhir.jpa.interceptor;

import ca.uhn.fhir.context.RuntimeSearchParam;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.model.DaoMethodOutcome;
import ca.uhn.fhir.jpa.dao.r5.BaseJpaR5Test;
import ca.uhn.fhir.jpa.searchparam.MatchUrlService;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.rest.api.SearchTotalModeEnum;
import ca.uhn.fhir.rest.api.SummaryEnum;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.HapiExtensions;
import ca.uhn.test.util.LogbackTestExtension;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r5.model.AuditEvent;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.ClaimResponse;
import org.hl7.fhir.r5.model.CodeType;
import org.hl7.fhir.r5.model.Encounter;
import org.hl7.fhir.r5.model.Enumerations;
import org.hl7.fhir.r5.model.Extension;
import org.hl7.fhir.r5.model.Observation;
import org.hl7.fhir.r5.model.PractitionerRole;
import org.hl7.fhir.r5.model.Reference;
import org.hl7.fhir.r5.model.SearchParameter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static ca.uhn.fhir.storage.test.CircularQueueCaptureQueriesListenerAssertions.onAllThreads;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PreResolveChainedSearchesInterceptorTest extends BaseJpaR5Test {
	private final AtomicReference<String> myLastSearch = new AtomicReference<>();

	@RegisterExtension
	private final LogbackTestExtension myLogbackTestExtension = new LogbackTestExtension(PerformanceTracingLoggingInterceptor.class);

	@Autowired
	public PreResolveChainedSearchesInterceptor mySvc;

	@Autowired
	private MatchUrlService myMatchUrlService;

	@BeforeEach
	public void before() throws Exception {
		super.before();
		registerInterceptor(new SearchCaptureInterceptor());
		registerInterceptor(new PerformanceTracingLoggingInterceptor());
	}

	@AfterEach
	void resetStorageSettings() {
		JpaStorageSettings defaults = new JpaStorageSettings();
		myStorageSettings.setIndexOnContainedResources(defaults.isIndexOnContainedResources());
		myStorageSettings.setIndexOnUpliftedRefchains(defaults.isIndexOnUpliftedRefchains());
	}

	@ParameterizedTest
	@CsvSource(useHeadersInDisplayName = true, textBlock = """
		CacheAwareSearch, RegisterInterceptor, ExpectSelectCount, ExpectInsertCount, ExpectActualSearchUrl
		# Tests with interceptor enabled
		true            , true               , 5                , 2                , ?code=http%3A//code%7C0&subject=Patient/P0
		false           , true               , 4                , 0                , ?code=http%3A//code%7C0&subject=Patient/P0
		# Tests without interceptor enabled (to make sure we ultimately get the same search results)
		true            , false              , 3                , 2                , ?code=http%3A//code%7C0&subject.identifier=http%3A//system%7C0
		false           , false              , 2                , 0                , ?code=http%3A//code%7C0&subject.identifier=http%3A//system%7C0
		""")
	void testSearchOnPatientIdentifier_LeveragesInterceptor(boolean theCacheAwareSearch, boolean theRegisterInterceptor, int theExpectSelectCount, int theExpectInsertCount, String theExpectedActualSearchUrl) {
		createPatient(withId("P0"), withIdentifier("http://system", "0"));
		createPatient(withId("P1"), withIdentifier("http://system", "1"));
		createObservation(withId("O0-0"), withSubject("Patient/P0"), withObservationCode("http://code", "0"));
		createObservation(withId("O0-1"), withSubject("Patient/P0"), withObservationCode("http://code", "1"));
		createObservation(withId("O1"), withSubject("Patient/P1"));

		if (theRegisterInterceptor) {
			registerInterceptor(mySvc);
		}

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = new SearchParameterMap();
		map.setLoadSynchronous(!theCacheAwareSearch);
		map.add(Observation.SP_SUBJECT, new ReferenceParam("identifier", "http://system|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0-0");

		if (theRegisterInterceptor) {
			assertThat(myCaptureQueriesListener).has(
				onAllThreads()
					.selectCount(theExpectSelectCount)
					.insertCount(theExpectInsertCount)
					// First query - resolve the identifier to a PID
					.selectSqlAtIndex(theExpectSelectCount - 4).contains("HFJ_SPIDX_TOKEN")
					.selectSqlAtIndex(theExpectSelectCount - 4).doesNotContain("JOIN")
					// Second query - turn the PID into a resource ID so it can go in the search map
					// (It would be nice if we didn't need to do this, but at least we leverage a cache if available)
					.selectSqlAtIndex(theExpectSelectCount - 3).contains("FROM HFJ_RESOURCE")
					.selectSqlAtIndex(theExpectSelectCount - 3).doesNotContain("JOIN")
					// Third query - perform the search using the unwrapped ref
					.selectSqlAtIndex(theExpectSelectCount - 2).countInstances(2, "JOIN")
					.connectionCount(1)
					.commitCount(1)
					.noOtherCounts()
			);
		} else {
			assertThat(myCaptureQueriesListener).has(
				onAllThreads()
					.selectCount(theExpectSelectCount)
					.insertCount(theExpectInsertCount)
					.connectionCount(1)
					.commitCount(1)
					.noOtherCounts()
			);
		}
		assertEquals(theExpectedActualSearchUrl, myLastSearch.get());
	}

	@Test
	void testSearchOnPatientIdentifier_ChainOnInvalidRoot() {
		registerInterceptor(mySvc);

		SearchParameterMap map = new SearchParameterMap();
		map.add("foo", new ReferenceParam("identifier", "http://system|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));

		assertThatThrownBy(()->myObservationDao.search(map, mySrd).size())
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("Unknown search parameter \"foo\" for resource type \"Observation\"");
	}

	@Test
	void testSearchOnPatientIdentifier_ChainOnReferenceWithNoDefinedTypes() {
		// Setup
		registerInterceptor(mySvc);
		createPatient(withId("P0"), withIdentifier("http://system", "0"));

		AuditEvent auditEvent = new AuditEvent();
		auditEvent.setId("AE0");
		auditEvent.getCode().addCoding().setSystem("http://code").setCode("0");
		auditEvent.addEntity().setWhat(new Reference("Patient/P0"));
		doUpdateResource(auditEvent);

		// Test
		SearchParameterMap map = new SearchParameterMap();
		map.add(AuditEvent.SP_ENTITY, new ReferenceParam("identifier", "http://system|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myAuditEventDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("AuditEvent/AE0");
		assertEquals("?code=http%3A//code%7C0&entity.identifier=http%3A//system%7C0", myLastSearch.get());
	}

	@ParameterizedTest
	@CsvSource(useHeadersInDisplayName = true, textBlock = """
		identifierMatchCount , expectPreResolve
		1                    , true
		10                   , true
		100                  , true
		101                  , false
		200                  , false
		""")
	void testSearchOnPatientIdentifier_MultipleTargetsHaveSameIdentifier(int theIdentifierMatchCount, boolean theExpectPreResolve) {
		List<String> expectedIds = new ArrayList<>();
		for (int i = 0; i < theIdentifierMatchCount; i++) {
			createPatient(withId("P" + i), withIdentifier("http://system", "0"));
			IIdType obsId = createObservation(withId("O" + i), withSubject("Patient/P" + i), withObservationCode("http://code", "0"));
			expectedIds.add(obsId.toUnqualifiedVersionless().getValue());
		}

		registerInterceptor(mySvc);

		// Test
		myCaptureQueriesListener.clear();
		myLogbackTestExtension.clearEvents();
		SearchParameterMap map = new SearchParameterMap();
		map.add(Observation.SP_SUBJECT, new ReferenceParam("identifier", "http://system|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactlyInAnyOrderElementsOf(expectedIds);

		if (theExpectPreResolve) {
			assertThat(myLastSearch.get()).doesNotContain("&subject.identifier=");
			assertThat(myLastSearch.get()).contains("&subject=");
			assertThat(myLogbackTestExtension.getLogEvents(t->t.getFormattedMessage().contains("chain")).get(0).getFormattedMessage()).contains("Pre-resolved " + theIdentifierMatchCount + " resource IDs to unwrap chained search parameter[subject.identifier]");
		} else {
			assertThat(myLastSearch.get()).contains("&subject.identifier=");
			assertThat(myLastSearch.get()).doesNotContain("&subject=");
			assertThat(myLogbackTestExtension.getLogEvents(t->t.getFormattedMessage().contains("chain")).get(0).getFormattedMessage()).contains("Unwrapping chained search parameter[subject.identifier] found too many matching results for Patient targets");
		}
	}


	@Test
	void testSearchOnEncounterIdentifier() {
		// Setup
		registerInterceptor(mySvc);
		createEncounter(withId("E0"), withIdentifier("http://enc", "0"), withStatus("planned"));
		createObservation(withId("O0"), withReference("encounter", "Encounter/E0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		myLogbackTestExtension.clearEvents();
		SearchParameterMap map = new SearchParameterMap();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
		assertThat(myLastSearch.get()).doesNotContain("&encounter.identifier=");
		assertThat(myLastSearch.get()).contains("&encounter=");
		assertThat(myLogbackTestExtension.getLogEvents(t->t.getFormattedMessage().contains("chain")).get(0).getFormattedMessage()).contains("Pre-resolved 1 resource IDs to unwrap chained search parameter[encounter.identifier]");
	}

	@Test
	void testSearchOnNonPatientSubjectIdentifier() {
		// Setup
		registerInterceptor(mySvc);
		createGroup(withId("G0"), withIdentifier("http://group", "0"));
		createObservation(withId("O0"), withSubject("Group/G0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		myLogbackTestExtension.clearEvents();
		SearchParameterMap map = new SearchParameterMap();
		map.add(Observation.SP_SUBJECT, new ReferenceParam("Group", "identifier", "http://group|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
		assertThat(myLastSearch.get()).doesNotContain("&subject.identifier=");
		assertThat(myLastSearch.get()).contains("&subject=");
		assertThat(myLogbackTestExtension.getLogEvents(t->t.getFormattedMessage().contains("chain")).get(0).getFormattedMessage()).contains("Pre-resolved 1 resource IDs to unwrap chained search parameter[subject.identifier]");
	}

	/**
	 * {@code Observation.based-on} can point at several types, none of them Patient, so the chain is resolved
	 * against each of them. Here a ServiceRequest and a CarePlan share the identifier, and both are matched.
	 */
	@Test
	void testSearch_withChainOnReferenceWithSeveralNonPatientTargets_preResolvesAgainstEachTarget() {
		// Setup
		registerInterceptor(mySvc);
		createResource("ServiceRequest", withId("SR0"), withIdentifier("http://order", "0"));
		createResource("CarePlan", withId("CP0"), withIdentifier("http://order", "0"));
		createObservation(withId("O-SR0"), withReference("basedOn", "ServiceRequest/SR0"), withObservationCode("http://code", "0"));
		createObservation(withId("O-CP0"), withReference("basedOn", "CarePlan/CP0"), withObservationCode("http://code", "0"));
		createObservation(withId("O-OTHER"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_BASED_ON, new ReferenceParam("identifier", "http://order|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactlyInAnyOrder("Observation/O-SR0", "Observation/O-CP0");
		assertThat(myLastSearch.get()).doesNotContain("based-on.identifier=");
		assertThat(myLastSearch.get()).contains("based-on=");
		assertThat(chainJoinSql()).isEmpty();
	}

	/**
	 * The chain's only target type has no resource with the identifier, so the search can match nothing. The
	 * chain is replaced rather than left for the database to join, which on a sharded database is a cross-shard
	 * query only to find nothing.
	 */
	@Test
	void testSearch_withChainOnUnknownIdentifier_matchesNothingWithoutChainJoin() {
		// Setup
		registerInterceptor(mySvc);
		createEncounter(withId("E0"), withIdentifier("http://enc", "0"), withStatus("planned"));
		createObservation(withId("O0"), withReference("encounter", "Encounter/E0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|unknown"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify - only the identifier lookup ran; the search itself, which would read the reference links, did not
		assertThat(toUnqualifiedVersionlessIdValues(result)).isEmpty();
		assertThat(myLastSearch.get()).contains(SearchParameterMap.RETURN_NOTHING_PARAM);
		assertThat(referenceLinkSql()).isEmpty();
	}

	/**
	 * As above, for a count: a search that can match nothing counts zero without querying.
	 */
	@Test
	void testSearch_withChainOnUnknownIdentifierAndCountOnly_countsZero() {
		// Setup
		registerInterceptor(mySvc);
		createEncounter(withId("E0"), withIdentifier("http://enc", "0"), withStatus("planned"));
		createObservation(withId("O0"), withReference("encounter", "Encounter/E0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = new SearchParameterMap();
		map.setSummaryMode(SummaryEnum.COUNT);
		map.setSearchTotalMode(SearchTotalModeEnum.ACCURATE);
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|unknown"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(result.size()).isZero();
		assertThat(referenceLinkSql()).isEmpty();
	}

	/**
	 * One parameter that can match nothing makes the whole search match nothing, since search parameters are
	 * ANDed, even when another chained parameter would match.
	 */
	@Test
	void testSearch_withOneChainOnUnknownIdentifierAndOneMatchingChain_matchesNothing() {
		// Setup
		registerInterceptor(mySvc);
		createPatient(withId("P0"), withIdentifier("http://system", "0"));
		createEncounter(withId("E0"), withIdentifier("http://enc", "0"), withStatus("planned"));
		createObservation(withId("O0"), withSubject("Patient/P0"), withReference("encounter", "Encounter/E0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|unknown"));
		map.add(Observation.SP_SUBJECT, new ReferenceParam("identifier", "http://system|0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).isEmpty();
		assertThat(referenceLinkSql()).isEmpty();
	}

	/**
	 * A chain with a single target type is checked exhaustively, but when its identifier matches more resources
	 * than are pre-resolved, the chain is kept rather than treated as matching nothing.
	 */
	@Test
	void testSearch_withChainOnSingleTargetTypeMatchingTooMany_keepsChain() {
		// Setup
		registerInterceptor(mySvc);
		int encounterCount = PreResolveChainedSearchesInterceptor.IDENTIFIER_CAP + 1;
		List<String> expectedIds = new ArrayList<>();
		for (int i = 0; i < encounterCount; i++) {
			createEncounter(withId("E" + i), withIdentifier("http://enc", "shared"), withStatus("planned"));
			IIdType obsId = createObservation(withId("O" + i), withReference("encounter", "Encounter/E" + i), withObservationCode("http://code", "0"));
			expectedIds.add(obsId.toUnqualifiedVersionless().getValue());
		}
		// Found only if the encounter parameter is dropped rather than kept
		createObservation(withId("O-NO-ENCOUNTER"), withObservationCode("http://code", "0"));

		// Test
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|shared"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactlyInAnyOrderElementsOf(expectedIds);
		assertThat(myLastSearch.get()).contains("encounter.identifier=");
	}

	/**
	 * With contained resource indexing on, a chained search also matches contained resources.
	 * Here the Encounter with the identifier exists only as a contained resource of the Observation.
	 * The search must still find the Observation.
	 * Registering {@link PreResolveChainedSearchesInterceptor} must not change the result.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withChainMatchingContainedResourceOnly_findsMatch(boolean theRegisterInterceptor) {
		// Setup
		myStorageSettings.setIndexOnContainedResources(true);
		if (theRegisterInterceptor) {
			registerInterceptor(mySvc);
		}
		Encounter encounter = new Encounter();
		encounter.setId("enc");
		encounter.addIdentifier().setSystem("http://enc").setValue("0");
		Observation observation = new Observation();
		observation.setId("O0");
		observation.getContained().add(encounter);
		observation.setEncounter(new Reference("#enc"));
		observation.getCode().addCoding().setSystem("http://code").setCode("0");
		myObservationDao.update(observation, mySrd);

		// Test
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
	}

	/**
	 * With an uplifted refchain on {@code Observation.encounter} for {@code identifier}, the Observation indexes its
	 * Encounter's identifier itself, so the chain is searched without a join. It is left alone rather than
	 * pre-resolved.
	 */
	@Test
	void testSearch_withChainServedByUpliftedRefchain_keepsChain() {
		// Setup
		myStorageSettings.setIndexOnUpliftedRefchains(true);
		createSearchParam_ObservationEncounter_WithUpliftOnIdentifier();
		registerInterceptor(mySvc);
		createEncounter(withId("E0"), withIdentifier("http://enc", "0"), withStatus("planned"));
		createObservation(withId("O0"), withReference("encounter", "Encounter/E0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_ENCOUNTER, new ReferenceParam("identifier", "http://enc|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
		assertThat(myLastSearch.get()).contains("encounter.identifier=");
		assertThat(chainJoinSql()).isEmpty();
	}

	/**
	 * A chain on a reference with several target types, none of them Patient, is pre-resolved with one lookup per
	 * type, but only below {@link PreResolveChainedSearchesInterceptor#MULTIPLE_TARGET_TYPE_CAP} types. At the cap,
	 * the chain is left for the database to join.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testSearch_withChainOnReferenceWithTargetTypesAroundCap_preResolvesOnlyBelowCap(boolean theBelowCap) {
		// Setup
		int targetTypeCount = theBelowCap
			? PreResolveChainedSearchesInterceptor.MULTIPLE_TARGET_TYPE_CAP - 1
			: PreResolveChainedSearchesInterceptor.MULTIPLE_TARGET_TYPE_CAP;
		List<String> targetTypes = List.of("ServiceRequest", "CarePlan", "MedicationRequest", "DeviceRequest", "NutritionOrder",
				"ImmunizationRecommendation", "Appointment", "Practitioner", "Organization", "Location")
			.subList(0, targetTypeCount);
		SearchParameter sp = new SearchParameter();
		sp.addBase(Enumerations.VersionIndependentResourceTypesAll.OBSERVATION);
		sp.setStatus(Enumerations.PublicationStatus.ACTIVE);
		sp.setCode("based-on-many");
		sp.setType(Enumerations.SearchParamType.REFERENCE);
		sp.setExpression("Observation.basedOn");
		targetTypes.forEach(t -> sp.addTarget(Enumerations.VersionIndependentResourceTypesAll.fromCode(t)));
		mySearchParameterDao.create(sp, mySrd);
		mySearchParamRegistry.forceRefresh();

		registerInterceptor(mySvc);
		createResource("ServiceRequest", withId("SR0"), withIdentifier("http://order", "0"));
		createObservation(withId("O0"), withReference("basedOn", "ServiceRequest/SR0"), withObservationCode("http://code", "0"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add("based-on-many", new ReferenceParam("identifier", "http://order|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
		if (theBelowCap) {
			assertThat(myLastSearch.get()).doesNotContain("based-on-many.identifier=");
			assertThat(chainJoinSql()).isEmpty();
		} else {
			assertThat(myLastSearch.get()).contains("based-on-many.identifier=");
			assertThat(chainJoinSql()).isNotEmpty();
		}
	}

	/**
	 * The parameter that marks a search as matching nothing is internal. When a client sends it in a match URL it
	 * has no effect, or a conditional create could be forced to always create.
	 */
	@Test
	void testConditionalCreate_withReturnNothingInMatchUrl_stillMatchesExisting() {
		// Setup
		registerInterceptor(mySvc);
		IIdType existingId = createObservation(withId("O0"), withIdentifier("http://obs", "0")).toUnqualifiedVersionless();

		Observation observation = new Observation();
		observation.setStatus(Enumerations.ObservationStatus.FINAL);
		observation.addIdentifier().setSystem("http://obs").setValue("0");

		// Test
		DaoMethodOutcome outcome = myObservationDao.create(observation, "Observation?identifier=http://obs|0&_returnNothing=true", mySrd);

		// Verify - the existing Observation matched, and nothing was created
		assertThat(outcome.getCreated()).isNotEqualTo(Boolean.TRUE);
		assertThat(outcome.getId().toUnqualifiedVersionless().getValue()).isEqualTo(existingId.getValue());
	}

	/**
	 * {@code Observation.subject} can point at several types, including Patient, so only Patient is tried. When no
	 * Patient has the identifier, the chain is kept, so a Group with it is still found.
	 */
	@Test
	void testSearch_withPatientFirstChainMatchingNoPatient_keepsChain() {
		// Setup
		registerInterceptor(mySvc);
		createGroup(withId("G0"), withIdentifier("http://group", "0"));
		createObservation(withId("O0"), withSubject("Group/G0"), withObservationCode("http://code", "0"));

		// Test
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_SUBJECT, new ReferenceParam("identifier", "http://group|0"));
		map.add(Observation.SP_CODE, new TokenParam("http://code", "0"));
		IBundleProvider result = myObservationDao.search(map, mySrd);

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Observation/O0");
		assertThat(myLastSearch.get()).contains("subject.identifier=");
	}

	/**
	 * The captured queries that read the reference link table, which every reference search does.
	 */
	private List<String> referenceLinkSql() {
		return myCaptureQueriesListener.getSelectQueries().stream()
			.map(t -> t.getSql(true, false))
			.filter(t -> t.contains("HFJ_RES_LINK"))
			.toList();
	}

	/**
	 * The captured queries that ran a chain in SQL: the token table matched against the reference's target, by join
	 * or by subquery. A search that also has a token parameter (e.g. {@code code}) joins the token table on the
	 * searched resource instead, which is not a chain.
	 */
	private List<String> chainJoinSql() {
		Pattern chainOnTarget = Pattern.compile("TARGET_RESOURCE_ID\\s*(=\\s*\\w+\\.RES_ID|IN\\s*\\(\\s*SELECT)");
		return myCaptureQueriesListener.getSelectQueries().stream()
			.map(t -> t.getSql(true, false))
			.filter(t -> t.contains("HFJ_SPIDX_TOKEN") && chainOnTarget.matcher(t).find())
			.toList();
	}

	/**
	 * A conditional write resolves its match URL through {@code MatchResourceUrlService} and
	 * {@code searchForIds()}, not through a search. Outside database partition mode a single parameter chain is not
	 * pre-resolved there, so it runs as a join of {@code HFJ_RES_LINK} and {@code HFJ_SPIDX_TOKEN}, which a
	 * non-sharded database handles well.
	 *
	 * @see ca.uhn.fhir.jpa.dao.r5.dbpartitionmode.PreResolveChainedSearchesInterceptorDbpmTest
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testConditionalUpdate_withChainedIdentifierMatchUrl_isNotPreResolvedOutsideDatabasePartitionMode(boolean theInTransaction) {
		// Setup
		registerInterceptor(mySvc);
		createResource("Practitioner", withId("PR0"), withIdentifier("http://license", "0"));
		IIdType roleId = createResource("PractitionerRole", withId("ROLE0"), withReference("practitioner", "Practitioner/PR0"), withActiveFalse()).toUnqualifiedVersionless();

		PractitionerRole update = new PractitionerRole();
		update.setPractitioner(new Reference("Practitioner/PR0"));
		update.setActive(true);
		String matchUrl = "PractitionerRole?practitioner.identifier=http://license|0";

		// Test
		myCaptureQueriesListener.clear();
		if (theInTransaction) {
			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionUpdateEntry(update).conditional(matchUrl);
			mySystemDao.transaction(mySrd, bb.getBundleTyped());
		} else {
			myPractitionerRoleDao.update(update, matchUrl, mySrd);
		}
		List<String> chainJoinSql = chainJoinSql();

		// Verify - the existing PractitionerRole is updated in place
		PractitionerRole updated = myPractitionerRoleDao.read(roleId, mySrd);
		assertThat(updated.getActive()).isTrue();
		assertThat(updated.getIdElement().getVersionIdPart()).isEqualTo("2");

		// Verify - the chain was left for the database to join
		assertThat(myLastSearch.get()).isEqualTo("?practitioner.identifier=http%3A//license%7C0");
		assertThat(chainJoinSql).isNotEmpty();
	}

	/**
	 * A Bundle can have a token search parameter whose code has a dot (`claimresponse.identifier`) next to a
	 * reference search parameter with the code before the dot (`claimresponse`). The ClaimResponse is stored only
	 * as a Bundle entry. Registering {@link PreResolveChainedSearchesInterceptor} must not change the result.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withDottedTokenParamCodeAndSecondParam_findsBundle(boolean theRegisterInterceptor) {
		// Arrange
		createSearchParam_Bundle(
				"claimresponse",
				Enumerations.SearchParamType.REFERENCE,
				"Bundle.entry.select(resource as ClaimResponse)",
				"ClaimResponse");
		createSearchParam_Bundle(
				"claimresponse.identifier",
				Enumerations.SearchParamType.TOKEN,
				"Bundle.entry.select(resource as ClaimResponse).identifier",
				null);
		if (theRegisterInterceptor) {
			registerInterceptor(mySvc);
		}
		final ClaimResponse claimResponse = new ClaimResponse();
		claimResponse.setId("CR0");
		claimResponse.addIdentifier().setSystem("http://trace").setValue("0");
		final BundleBuilder bundleBuilder = new BundleBuilder(myFhirContext);
		bundleBuilder.setType("collection");
		bundleBuilder.addCollectionEntry(claimResponse);
		final Bundle bundle = bundleBuilder.getBundleTyped();
		bundle.setId("B0");
		myBundleDao.update(bundle, mySrd);

		// Act
		final SearchParameterMap map = myMatchUrlService.translateMatchUrl(
				"Bundle?claimresponse.identifier=http://trace|0&type=collection",
				myFhirContext.getResourceDefinition("Bundle"));
		map.setLoadSynchronous(true);
		final IBundleProvider result = myBundleDao.search(map, mySrd);

		// Assert
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Bundle/B0");
	}

	/**
	 * As {@link #testSearch_withDottedTokenParamCodeAndSecondParam_findsBundle(boolean)}, and a stand-alone
	 * ClaimResponse has the same identifier, so the lookup of the chain finds a resource.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withDottedTokenParamCodeAndSecondParamAndStandAloneTarget_findsBundle(boolean theRegisterInterceptor) {
		// Arrange
		createSearchParam_Bundle(
				"claimresponse",
				Enumerations.SearchParamType.REFERENCE,
				"Bundle.entry.select(resource as ClaimResponse)",
				"ClaimResponse");
		createSearchParam_Bundle(
				"claimresponse.identifier",
				Enumerations.SearchParamType.TOKEN,
				"Bundle.entry.select(resource as ClaimResponse).identifier",
				null);
		if (theRegisterInterceptor) {
			registerInterceptor(mySvc);
		}
		createResource("ClaimResponse", withId("CR1"), withIdentifier("http://trace", "0"));
		final ClaimResponse claimResponse = new ClaimResponse();
		claimResponse.setId("CR0");
		claimResponse.addIdentifier().setSystem("http://trace").setValue("0");
		final BundleBuilder bundleBuilder = new BundleBuilder(myFhirContext);
		bundleBuilder.setType("collection");
		bundleBuilder.addCollectionEntry(claimResponse);
		final Bundle bundle = bundleBuilder.getBundleTyped();
		bundle.setId("B0");
		myBundleDao.update(bundle, mySrd);

		// Act
		final SearchParameterMap map = myMatchUrlService.translateMatchUrl(
				"Bundle?claimresponse.identifier=http://trace|0&type=collection",
				myFhirContext.getResourceDefinition("Bundle"));
		map.setLoadSynchronous(true);
		final IBundleProvider result = myBundleDao.search(map, mySrd);

		// Assert
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Bundle/B0");
	}

	private void createSearchParam_Bundle(
			String theCode, Enumerations.SearchParamType theType, String theExpression, String theTarget) {
		SearchParameter sp = new SearchParameter();
		sp.setId("Bundle-" + theCode.replace('.', '-'));
		sp.setCode(theCode);
		sp.setName(theCode);
		sp.setUrl("http://example.org/SearchParameter/Bundle-" + theCode);
		sp.setStatus(Enumerations.PublicationStatus.ACTIVE);
		sp.setType(theType);
		sp.setExpression(theExpression);
		sp.addBase(Enumerations.VersionIndependentResourceTypesAll.BUNDLE);
		if (theTarget != null) {
			sp.addTarget(Enumerations.VersionIndependentResourceTypesAll.fromCode(theTarget));
		}
		createOrUpdateSearchParameter(sp);
	}

	private void createSearchParam_ObservationEncounter_WithUpliftOnIdentifier() {
		RuntimeSearchParam encounterSp = mySearchParamRegistry.getRuntimeSearchParam("Observation", "encounter", null);
		SearchParameter sp = new SearchParameter();
		Extension upliftRefChain = sp.addExtension().setUrl(HapiExtensions.EXTENSION_SEARCHPARAM_UPLIFT_REFCHAIN);
		upliftRefChain.addExtension(HapiExtensions.EXTENSION_SEARCHPARAM_UPLIFT_REFCHAIN_PARAM_CODE, new CodeType("identifier"));

		sp.setId(encounterSp.getId());
		sp.setCode(encounterSp.getName());
		sp.setName(encounterSp.getName());
		sp.setUrl(encounterSp.getUri());
		sp.setStatus(Enumerations.PublicationStatus.ACTIVE);
		sp.setType(Enumerations.SearchParamType.REFERENCE);
		sp.setExpression(encounterSp.getPath());
		encounterSp.getBase().forEach(t -> sp.addBase(Enumerations.VersionIndependentResourceTypesAll.fromCode(t)));
		encounterSp.getTargets().forEach(t -> sp.addTarget(Enumerations.VersionIndependentResourceTypesAll.fromCode(t)));
		createOrUpdateSearchParameter(sp);
	}

	public class SearchCaptureInterceptor {

		@Hook(value = Pointcut.STORAGE_PRESEARCH_EXECUTED, order = Integer.MAX_VALUE)
		void preResolveChainedSearches(SearchParameterMap theParamMap) {
			myLastSearch.set(theParamMap.toNormalizedQueryString());
		}

	}
}
