package ca.uhn.fhir.jpa.dao.r4;

import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.bulk.export.api.IBulkExportProcessor;
import ca.uhn.fhir.jpa.bulk.export.model.ExportPIDIteratorParameters;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import ca.uhn.fhir.rest.param.HasParam;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.bulk.BulkExportJobParameters;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.AuditEvent;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;

import static ca.uhn.fhir.jpa.model.config.PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class PartitioningAllowedUnqualifiedR4Test extends BasePartitioningR4Test {
	@Autowired
	private IBulkExportProcessor<JpaPid> myBulkExportProcessor;

	@BeforeEach
	public void beforeEach() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(ALLOWED_UNQUALIFIED);
	}

	@AfterEach
	@Override
	public void after() {
		PartitionSettings defaultPartitionSettings = new PartitionSettings();
		myPartitionSettings.setIncludePartitionInSearchHashes(defaultPartitionSettings.isIncludePartitionInSearchHashes());
		myPartitionSettings.setPartitioningEnabled(defaultPartitionSettings.isPartitioningEnabled());
		myPartitionSettings.setAllowReferencesAcrossPartitions(defaultPartitionSettings.getAllowReferencesAcrossPartitions());
		myPartitionSettings.setDefaultPartitionId(defaultPartitionSettings.getDefaultPartitionId());

		mySrdInterceptorService.unregisterInterceptorsIf(MyReadWriteInterceptor.class::isInstance);

	}

	@Test
	public void testCreate_differentForcedIdInDifferentPartition_created() {
		// Set up
		addNextTargetPartitionForCreateWithId(myPartitionId, myPartitionDate);
		Patient p1 = createPatient("Patient/P1");
		addNextTargetPartitionForCreateWithId(myPartitionId2, myPartitionDate2);
		Patient p2 = createPatient("Patient/P2");

		// Execute/Verify
		runInTransaction(() -> {
			IIdType p1Id = myPatientDao.update(p1, mySrd).getId();
			assertNotNull(p1Id);
			assertThat(p1Id.getIdPart()).isEqualTo("P1");

			IIdType p2Id = myPatientDao.update(p2, mySrd).getId();
			assertNotNull(p2Id);
			assertThat(p2Id.getIdPart()).isEqualTo("P2");

			// Verify that the resources are created in the correct partition
			ResourceTable entity1 = myResourceTableDao.findByTypeAndFhirId(p1Id.getResourceType(), p1Id.getIdPart())
				.orElseThrow(IllegalArgumentException::new);
			ResourceTable entity2 = myResourceTableDao.findByTypeAndFhirId(p1Id.getResourceType(), p2Id.getIdPart())
				.orElseThrow(IllegalArgumentException::new);

			assertThat(entity1.getPartitionId().getPartitionId()).isEqualTo(myPartitionId);
			assertThat(entity2.getPartitionId().getPartitionId()).isEqualTo(myPartitionId2);
		});
	}

	@Test
	public void testCreate_reuseForcedIdInDifferentPartition_throwException() {
		// Set up
		addNextTargetPartitionForCreateWithId(myPartitionId, myPartitionDate);
		Patient p1 = createPatient("Patient/P");
		IIdType idType = myPatientDao.update(p1, mySrd).getId();

		assertNotNull(idType);
		assertThat(idType.getIdPart()).isEqualTo("P");

		// Create the same resource in a different partition
		addNextTargetPartitionForCreateWithId(myPartitionId2, myPartitionDate2);
		Patient p2 = createPatient("Patient/P");

		// Execute
		ResourceVersionConflictException exception = assertThrows(
			ResourceVersionConflictException.class,
			() -> myPatientDao.update(p2, mySrd)
		);

		// Verify
		assertThat(exception.getMessage()).contains("client-assigned ID constraint failure");
	}

	/**
	 * Patient?_has:Observation:subject:device.identifier=1234-5
	 * is a chain on "Observation.device" which is a Reference(Device,DeviceMetric). So we need
	 * to make sure we're using the correct partitions for those resource types.
	 */
	@Test
	void testHasQuery_Chained() {
		// Setup
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("Device", RequestPartitionId.fromPartitionId(3));
		myPartitionInterceptor.addTypeToPartitionId("DeviceMetric", RequestPartitionId.fromPartitionId(3));

		createDevice(withId("D"), withIdentifier("http://foo", "1234-5"));
		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("B"), withSubject("Patient/A"), withReference("device", "Device/D"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap params = SearchParameterMap
			.newSynchronous()
			.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "device.identifier", "1234-5"));
		IBundleProvider results = myPatientDao.search(params, mySrd);

		// Verify
		List<String> actual = toUnqualifiedVersionlessIdValues(results);
		myCaptureQueriesListener.logSelectQueries();
		assertThat(actual).containsExactly("Patient/A");
	}

	/**
	 * Patient?_has:Observation:subject:device.location.identifier=1234-5
	 * is a chain on "Observation.device" which is a Reference(Device,DeviceMetric), followed
	 * by a chain on "Device.location". So we need
	 * to make sure we're using the correct partitions for those resource types even
		 * if each step of the way is in a different partition.
	 */
	@Test
	void testHasQuery_DoubleChained() {
		// Setup
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("Device", RequestPartitionId.fromPartitionId(3));
		myPartitionInterceptor.addTypeToPartitionId("Location", RequestPartitionId.fromPartitionId(4));

		createLocation(withId("L"), withIdentifier("http://foo", "1234-5"));
		createDevice(withId("D"), withReference("location", "Location/L"));
		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("B"), withSubject("Patient/A"), withReference("device", "Device/D"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap params = SearchParameterMap
			.newSynchronous()
			.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "device.location.identifier", "1234-5"));
		IBundleProvider results = myPatientDao.search(params, mySrd);

		// Verify
		List<String> actual = toUnqualifiedVersionlessIdValues(results);
		myCaptureQueriesListener.logSelectQueries();
		assertThat(actual).containsExactly("Patient/A");
	}

	/**
	 * The query Patient?_has:Observation:subject:focus.identifier=1234-5
	 * is a chain on "Observation.focus" which has a Reference(any). Make sure
	 * we can still resolve that even though we don't know what type the target
	 * would be.
	 */
	@Test
	void testHasQuery_ChainedToUntypedTarget() {
		// Setup
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("Device", RequestPartitionId.fromPartitionId(3));
		myPartitionInterceptor.addTypeToPartitionId("*", RequestPartitionId.fromPartitionId(4));

		createDevice(withId("D"), withIdentifier("http://foo", "1234-5"));
		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("B"), withSubject("Patient/A"), withReference("focus", "Device/D"));

		// Test
		myCaptureQueriesListener.clear();
		SearchParameterMap params = SearchParameterMap
			.newSynchronous()
			.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "focus.identifier", "1234-5"));
		IBundleProvider results = myPatientDao.search(params, mySrd);

		// Verify
		List<String> actual = toUnqualifiedVersionlessIdValues(results);
		myCaptureQueriesListener.logSelectQueries();
		assertThat(actual).containsExactly("Patient/A");
	}


	@Test
	void testHasQuery_SourcesInOtherPartition() {
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));

		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("B"), withSubject("Patient/A"), withObservationCode("http://foo", "code"));

		SearchParameterMap params = SearchParameterMap
			.newSynchronous()
			.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "code", "http://foo|code"));
		IBundleProvider results = myPatientDao.search(params, mySrd);

		assertThat(toUnqualifiedVersionlessIdValues(results)).containsExactly("Patient/A");
	}

	@Test
	void testHasQuery_SourcesInRequestPartition_SourceTypeAssignedElsewhere_StillMatches() {
		addNextTargetPartitionForCreate(1);
		IIdType patientId = createPatient(withActiveTrue());
		addNextTargetPartitionForCreate(1);
		createObservation(withSubject(patientId), withObservationCode("http://foo", "code"));
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));

		addNextTargetPartitionsForRead(1);
		SearchParameterMap params = SearchParameterMap
			.newSynchronous()
			.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "code", "http://foo|code"));
		IBundleProvider results = myPatientDao.search(params, mySrd);

		assertThat(toUnqualifiedVersionlessIds(results)).containsExactly(patientId);
	}

	@Test
	void testHasQuery_DatabasePartitionMode_SourcesInOtherPartition_OnlyMatchesRequestPartition() {
		myPartitionSettings.setDatabasePartitionMode(true);
		try {
			myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(2));

			addNextTargetPartitionForCreateWithId(1);
			createPatient(withId("A"), withActiveTrue());
			createObservation(withSubject("Patient/A"), withObservationCode("http://foo", "code"));
			addNextTargetPartitionForCreateWithId(3);
			createPatient(withId("B"), withActiveTrue());
			createObservation(withSubject("Patient/B"), withObservationCode("http://foo", "code"));

			addNextTargetPartitionsForRead(1);
			SearchParameterMap params = SearchParameterMap
				.newSynchronous()
				.add(Constants.PARAM_HAS, new HasParam("Observation", "subject", "code", "http://foo|code"));
			IBundleProvider results = myPatientDao.search(params, mySrd);

			assertThat(toUnqualifiedVersionlessIdValues(results)).containsExactly("Patient/A");
		} finally {
			myPartitionSettings.setDatabasePartitionMode(new PartitionSettings().isDatabasePartitionMode());
		}
	}

	/**
	 * A Group export finds the Organizations its member Patients reference in the partition
	 * of the Patients' work package. The Organization can be in another partition and must
	 * still be exported.
	 */
	@Test
	void testGroupBulkExport_ForwardReferenceTargetInOtherPartition() {
		// Setup
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Organization", RequestPartitionId.fromPartitionId(2));
		IIdType orgId = createOrganization(withId("O1"));
		createPatient(withId("P1"), withReference("managingOrganization", "Organization/O1"));
		Long orgPid = runInTransaction(() -> myResourceTableDao.findByTypeAndFhirId("Organization", "O1")
			.orElseThrow()
			.getResourceId()
			.getId());

		ExportPIDIteratorParameters parameters = new ExportPIDIteratorParameters();
		parameters.setRequestDetails(new SystemRequestDetails(mySrdInterceptorService));
		parameters.setExportStyle(BulkExportJobParameters.ExportStyle.GROUP);
		parameters.setGroupId("Group/G1");
		parameters.setPatientIds(List.of("Patient/P1"));
		parameters.setPartitionId(RequestPartitionId.fromPartitionId(1));
		parameters.setResourceType("Organization");
		parameters.setRequestedResourceTypes(List.of("Patient", "Organization"));
		parameters.setFilters(List.of());

		// Test
		List<JpaPid> pids = new ArrayList<>();
		myBulkExportProcessor.getResourcePidIterator(parameters).forEachRemaining(pids::add);

		// Verify
		assertThat(orgId.getIdPart()).isEqualTo("O1");
		assertThat(pids).extracting(JpaPid::getId).containsExactly(orgPid);
	}

	/**
	 * Observation?encounter.service-provider.name=Acme where each hop lives in a different
	 * partition: the Observation must come from the request partition, the Encounter and
	 * Organization from the partitions their types are assigned to.
	 */
	@Test
	void testSearch_NestedChain_TargetsInOtherPartitions_OnlyMatchesSourcesInRequestPartition() {
		myPartitionInterceptor.addTypeToPartitionId("Encounter", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("Organization", RequestPartitionId.fromPartitionId(3));

		createOrganization(withId("O"), withName("Acme"));
		createEncounter(withId("E"), withReference("serviceProvider", "Organization/O"));
		addNextTargetPartitionForCreate(1);
		IIdType observationId1 = createObservation(withEncounter("Encounter/E"));
		addNextTargetPartitionForCreate(4);
		createObservation(withEncounter("Encounter/E"));

		addNextTargetPartitionsForRead(1);
		SearchParameterMap map = SearchParameterMap.newSynchronous(
			Observation.SP_ENCOUNTER, new ReferenceParam("service-provider.name", "Acme"));
		IBundleProvider results = myObservationDao.search(map, mySrd);

		assertThat(toUnqualifiedVersionlessIds(results)).containsExactly(observationId1);
	}

	/**
	 * Observation?subject.identifier=... can target Patient, Device, Group or Location. Each target type
	 * must be searched in the partitions assigned to that type, not in those of every candidate type.
	 */
	@Test
	void testSearch_UnqualifiedChain_SearchesEachTargetTypeInItsOwnPartition() {
		myPartitionInterceptor.addTypeToPartitionId("Observation", RequestPartitionId.fromPartitionId(1));
		myPartitionInterceptor.addTypeToPartitionId("Patient", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("Device", RequestPartitionId.fromPartitionId(2));

		IIdType patientId = createPatient(withIdentifier("http://foo", "X"));
		IIdType deviceId = createDevice(withIdentifier("http://foo", "X"));
		IIdType observationId1 = createObservation(withSubject(patientId));
		createObservation(withSubject(deviceId));

		myPartitionInterceptor.addTypeToPartitionId("Device", RequestPartitionId.fromPartitionId(3));
		myPartitionInterceptor.addTypeToPartitionId("*", RequestPartitionId.fromPartitionId(4));

		SearchParameterMap map = SearchParameterMap.newSynchronous(
			Observation.SP_SUBJECT, new ReferenceParam("identifier", "http://foo|X"));
		IBundleProvider results = myObservationDao.search(map, mySrd);

		assertThat(toUnqualifiedVersionlessIds(results)).containsExactly(observationId1);
	}

	@ParameterizedTest
	@CsvSource({
		"_type,        Encounter",
		"_lastUpdated, gt2000-01-01"
	})
	void testSearch_ChainedMetaParam_TargetsInOtherPartition_OnlyMatchesSourcesInRequestPartition(String theChain, String theValue) {
		myPartitionInterceptor.addTypeToPartitionId("Encounter", RequestPartitionId.fromPartitionId(2));
		myPartitionInterceptor.addTypeToPartitionId("EpisodeOfCare", RequestPartitionId.fromPartitionId(2));

		createEncounter(withId("E"));
		addNextTargetPartitionForCreate(1);
		IIdType observationId1 = createObservation(withEncounter("Encounter/E"));
		addNextTargetPartitionForCreate(4);
		createObservation(withEncounter("Encounter/E"));

		addNextTargetPartitionsForRead(1);
		SearchParameterMap map = SearchParameterMap.newSynchronous(
			Observation.SP_ENCOUNTER, new ReferenceParam(theChain, theValue));
		IBundleProvider results = myObservationDao.search(map, mySrd);

		assertThat(toUnqualifiedVersionlessIds(results)).containsExactly(observationId1);
	}

	@Test
	void testSearch_UnqualifiedTarget() {
		// Setup

		addNextTargetPartitionForReadAllPartitions();
		addNextTargetPartitionForReadAllPartitions();

		// Test - unqualified reference should succeed by falling back to
		// the search parameter's declared target types for partition resolution
		// (GL-8588: previously threw HAPI-2870)

		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(AuditEvent.SP_ENTITY, new ReferenceParam("A"));

		IBundleProvider results = myAuditEventDao.search(map, mySrd);
		assertThat(toUnqualifiedVersionlessIdValues(results)).isEmpty();
	}


	private Patient createPatient(String theId) {
		Patient p = new Patient();
		p.setId(theId);
		p.setActive(true);
		return p;
	}
}
