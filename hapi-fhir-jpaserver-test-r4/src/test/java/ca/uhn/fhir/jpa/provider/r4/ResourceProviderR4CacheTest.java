package ca.uhn.fhir.jpa.provider.r4;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.dao.data.ISearchDao;
import ca.uhn.fhir.jpa.provider.BaseResourceProviderR4Test;
import ca.uhn.fhir.jpa.util.TestUtil;
import ca.uhn.fhir.model.valueset.BundleEntrySearchModeEnum;
import ca.uhn.fhir.parser.StrictErrorHandler;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.client.interceptor.CapturingInterceptor;
import ca.uhn.fhir.rest.gclient.IOperationUnnamed;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.util.BundleUtil;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ResourceProviderR4CacheTest extends BaseResourceProviderR4Test {

	private static final Logger ourLog = LoggerFactory.getLogger(ResourceProviderR4CacheTest.class);
	private CapturingInterceptor myCapturingInterceptor;
	@Autowired
	private ISearchDao mySearchEntityDao;

	@Override
	@AfterEach
	public void after() throws Exception {
		super.after();
		myStorageSettings.setReuseCachedSearchResultsForMillis(new JpaStorageSettings().getReuseCachedSearchResultsForMillis());
		myStorageSettings.setCacheControlNoStoreMaxResultsUpperLimit(new JpaStorageSettings().getCacheControlNoStoreMaxResultsUpperLimit());

		myClient.unregisterInterceptor(myCapturingInterceptor);
	}

	@BeforeEach
	@Override
	public void before() throws Exception {
		super.before();
		myFhirContext.setParserErrorHandler(new StrictErrorHandler());

		myCapturingInterceptor = new CapturingInterceptor();
		myClient.registerInterceptor(myCapturingInterceptor);
	}

	@Test
	public void testCacheNoStore() {

		Patient pt1 = new Patient();
		pt1.addName().setFamily("FAM");
		myClient.create().resource(pt1).execute();

		Bundle results = myClient
			.search()
			.forResource("Patient")
			.where(Patient.FAMILY.matches().value("FAM"))
			.returnBundle(Bundle.class)
			.cacheControl(new CacheControlDirective().setNoStore(true))
			.execute();
		assertThat(results.getEntry()).hasSize(1);
		runInTransaction(()->assertEquals(0, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();

		Patient pt2 = new Patient();
		pt2.addName().setFamily("FAM");
		myClient.create().resource(pt2).execute();

		results = myClient
			.search()
			.forResource("Patient")
			.where(Patient.FAMILY.matches().value("FAM"))
			.returnBundle(Bundle.class)
			.cacheControl(new CacheControlDirective().setNoStore(true))
			.execute();
		assertThat(results.getEntry()).hasSize(2);
		runInTransaction(()->assertEquals(0, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();

	}

	@Test
	public void testCacheNoStoreMaxResults() {

		for (int i = 0; i < 10; i++) {
			Patient pt1 = new Patient();
			pt1.addName().setFamily("FAM" + i);
			myClient.create().resource(pt1).execute();
		}

		Bundle results = myClient
			.search()
			.forResource("Patient")
			.where(Patient.FAMILY.matches().value("FAM"))
			.returnBundle(Bundle.class)
			.cacheControl(new CacheControlDirective().setNoStore(true).setMaxResults(5))
			.execute();
		assertThat(results.getEntry()).hasSize(5);
		runInTransaction(()->assertEquals(0, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();

	}

	@Test
	public void testCacheNoStoreMaxResultsWithIllegalValue() {
		myStorageSettings.setCacheControlNoStoreMaxResultsUpperLimit(123);
		try {
			myClient
				.search()
				.forResource("Patient")
				.where(Patient.FAMILY.matches().value("FAM"))
				.returnBundle(Bundle.class)
				.cacheControl(new CacheControlDirective().setNoStore(true).setMaxResults(5000))
				.execute();
			fail();
		} catch (InvalidRequestException e) {
			assertEquals("HTTP 400 Bad Request: " + Msg.code(1165) + "Cache-Control header max-results value must not exceed 123", e.getMessage());
		}
	}

	@Test
	public void testCacheSuppressed() {

		Patient pt1 = new Patient();
		pt1.addName().setFamily("FAM");
		myClient.create().resource(pt1).execute();

		Bundle results = myClient.search().forResource("Patient").where(Patient.FAMILY.matches().value("FAM")).returnBundle(Bundle.class).execute();
		assertThat(results.getEntry()).hasSize(1);
		runInTransaction(() -> assertEquals(1, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();

		Patient pt2 = new Patient();
		pt2.addName().setFamily("FAM");
		myClient.create().resource(pt2).execute();

		results = myClient
			.search()
			.forResource("Patient")
			.where(Patient.FAMILY.matches().value("FAM"))
			.returnBundle(Bundle.class)
			.cacheControl(new CacheControlDirective().setNoCache(true))
			.execute();
		assertThat(results.getEntry()).hasSize(2);
		runInTransaction(() -> assertEquals(2, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();

	}

	@Test
	public void testCacheUsedNormally() {

		Patient pt1 = new Patient();
		pt1.addName().setFamily("FAM");
		myClient.create().resource(pt1).execute();

		Date beforeFirst = new Date();

		TestUtil.sleepOneClick();

		Bundle results1 = myClient.search().forResource("Patient").where(Patient.FAMILY.matches().value("FAM")).returnBundle(Bundle.class).execute();

		TestUtil.sleepOneClick();

		assertThat(results1.getEntry()).hasSize(1);
		runInTransaction(() -> assertEquals(1, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();
		Date results1Date = TestUtil.getTimestamp(results1).getValue();
		assertThat(results1Date).isAfter(beforeFirst);
		assertThat(results1Date).isBefore(new Date());
		assertThat(results1.getId()).isNotEmpty();

		Patient pt2 = new Patient();
		pt2.addName().setFamily("FAM");
		myClient.create().resource(pt2).execute();

		Bundle results2 = myClient.search().forResource("Patient").where(Patient.FAMILY.matches().value("FAM")).returnBundle(Bundle.class).execute();
		assertThat(results2.getEntry()).hasSize(1);
		runInTransaction(() -> assertEquals(1, mySearchEntityDao.count()));
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE).get(0))
			.startsWith("HIT from " + myServerBase + " - Cache entry dated 2");
		assertEquals(results1.getMeta().getLastUpdated(), results2.getMeta().getLastUpdated());
		assertEquals(results1.getId(), results2.getId());
	}

	@ParameterizedTest(name = "{0}, instance level: {1}")
	@CsvSource({
		"Patient,   false",
		"Patient,   true",
		"Encounter, false",
		"Encounter, true"
	})
	void testEverythingSearchResultsNotReusedForOrdinarySearch(String theResourceType, boolean theInstanceLevel) {
		// Given: a stored $everything search. It searches with _include=*:recurse (and _id at instance
		// level), so its normalized query string matches an ordinary search with the same parameters
		Patient patient = new Patient();
		IIdType patientId = myClient.create().resource(patient).execute().getId().toUnqualifiedVersionless();

		Encounter encounter = new Encounter();
		encounter.setSubject(new Reference(patientId));
		IIdType encounterId = myClient.create().resource(encounter).execute().getId().toUnqualifiedVersionless();

		Observation observation = new Observation();
		observation.setSubject(new Reference(patientId));
		observation.setEncounter(new Reference(encounterId));
		myClient.create().resource(observation).execute();

		IIdType focusId = "Patient".equals(theResourceType) ? patientId : encounterId;
		IOperationUnnamed operation = theInstanceLevel
			? myClient.operation().onInstance(focusId)
			: myClient.operation().onType(theResourceType);
		Parameters everythingOutput = operation.named("everything").withNoParameters(Parameters.class).execute();
		Bundle everythingBundle = (Bundle) everythingOutput.getParameter().get(0).getResource();
		assertThat(everythingBundle.getEntry()).hasSizeGreaterThan(1);

		// When: an ordinary search with the same parameters runs within the reuse window
		String idParam = theInstanceLevel ? "_id=" + focusId.getIdPart() + "&" : "";
		Bundle searchBundle = myClient.search().byUrl(theResourceType + "?" + idParam + "_include:iterate=*").returnBundle(Bundle.class).execute();

		// Then: it is not served from the stored $everything results
		assertThat(myCapturingInterceptor.getLastResponse().getHeaders(Constants.HEADER_X_CACHE)).isEmpty();
		assertThat(searchBundle.getId()).isNotEqualTo(everythingBundle.getId());
		List<String> matchTypes = BundleUtil.getSearchBundleEntryParts(myFhirContext, searchBundle).stream()
			.filter(parts -> parts.getSearchMode() == BundleEntrySearchModeEnum.MATCH)
			.map(parts -> parts.getResource().fhirType())
			.toList();
		assertThat(matchTypes).containsExactly(theResourceType);
	}

	@Test
	public void testDeletedSearchResultsNotReturnedFromCache() {
		Patient p = new Patient();
		p.addName().setFamily("Foo");
		String p1Id = myPatientDao.create(p).getId().toUnqualifiedVersionless().getValue();

		p = new Patient();
		p.addName().setFamily("Foo");
		myPatientDao.create(p).getId().toUnqualifiedVersionless().getValue();

		Bundle resp1 = myClient
			.search()
			.forResource("Patient")
			.where(Patient.NAME.matches().value("foo"))
			.returnBundle(Bundle.class)
			.execute();
		assertThat(resp1.getEntry()).hasSize(2);

		myClient.delete().resourceById(new IdType(p1Id)).execute();

		Bundle resp2 = myClient
			.search()
			.forResource("Patient")
			.where(Patient.NAME.matches().value("foo"))
			.returnBundle(Bundle.class)
			.execute();

		assertEquals(resp1.getId(), resp2.getId());

		ourLog.debug(myFhirContext.newXmlParser().setPrettyPrint(true).encodeResourceToString(resp2));
		assertThat(resp2.getEntry()).hasSize(1);
	}

	@Test
	public void testParamWithNoValueIsConsideredForCacheResults(){
		// Given: We populate the cache by searching
		myClient
			.search()
			.byUrl("Procedure")
			.returnBundle(Bundle.class)
			.execute();

		// When: We search Procedure?patient=
		BaseServerResponseException exception = assertThrows(BaseServerResponseException.class, () -> {myClient
			.search()
			.byUrl("Procedure?patient=Patient/")
			.returnBundle(Bundle.class)
			.execute();});

		// Then: We do not get a cache hit
		assertThat(exception.getStatusCode()).isNotEqualTo(Constants.STATUS_HTTP_200_OK);
	}

	@Test
	public void testReturn400ForParameterWithNoValue(){
		// When: We search Procedure?patient=
		BaseServerResponseException exception = assertThrows(BaseServerResponseException.class, () -> {myClient
			.search()
			.byUrl("Procedure?patient=Patient/")
			.returnBundle(Bundle.class)
			.execute();});

		// Then: We get a HTTP 400 Bad Request
		assertEquals(Constants.STATUS_HTTP_400_BAD_REQUEST, exception.getStatusCode());
	}

}
