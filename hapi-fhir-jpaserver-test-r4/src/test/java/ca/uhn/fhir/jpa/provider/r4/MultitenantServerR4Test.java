package ca.uhn.fhir.jpa.provider.r4;

import ca.uhn.fhir.batch2.jobs.export.BulkDataExportProvider;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.model.BulkExportJobResults;
import ca.uhn.fhir.jpa.dao.r4.FhirResourceDaoR4ConcurrentWriteTest;
import ca.uhn.fhir.jpa.entity.PartitionEntity;
import ca.uhn.fhir.jpa.interceptor.TransactionConcurrencySemaphoreInterceptor;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import ca.uhn.fhir.jpa.test.BulkExportJobHelper;
import ca.uhn.fhir.jpa.util.MemoryCacheService;
import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.RestfulServer;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.MethodNotAllowedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.interceptor.auth.SearchNarrowingInterceptor;
import ca.uhn.fhir.rest.server.provider.ProviderConstants;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.test.utilities.ITestDataBuilder;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.JsonUtil;
import jakarta.annotation.Nonnull;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static ca.uhn.fhir.jpa.util.ConcurrencyTestUtil.executeFutures;
import static ca.uhn.fhir.rest.api.Constants.CT_FHIR_NDJSON;
import static ca.uhn.fhir.rest.api.Constants.HEADER_PREFER;
import static ca.uhn.fhir.rest.api.Constants.HEADER_PREFER_RESPOND_ASYNC;
import static ca.uhn.fhir.rest.server.provider.ProviderConstants.OPERATION_EXPORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("Duplicates")
public class MultitenantServerR4Test extends BaseMultitenantResourceProviderR4Test implements ITestDataBuilder {
	@Captor
	private ArgumentCaptor<JpaPid> myMatchUrlCacheValueCaptor;
	@MockitoSpyBean
	private MemoryCacheService myMemoryCacheService;

	@Autowired
	IRequestPartitionHelperSvc myRequestPartitionHelperSvc;

	@Override
	@AfterEach
	public void after() throws Exception {
		super.after();
		JpaStorageSettings defaultStorageSettings = new JpaStorageSettings();

		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.NOT_ALLOWED);
		myStorageSettings.setMatchUrlCacheEnabled(defaultStorageSettings.isMatchUrlCacheEnabled());
		assertFalse(myPartitionSettings.isAllowUnqualifiedCrossPartitionReference());
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 50})
	public void testPartitioningDoesNotReturnDuplicatesOnDoubleInclude(int theCount) {
		myTenantClientInterceptor.setTenantId(TENANT_A);
		IIdType patient = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType encounter = createEncounter(withTenant(TENANT_A), withSubject(patient.toUnqualifiedVersionless().toString()), withId("enc-"),  withIdentifier("http://example.com/", "code"));
		createObservation(withTenant(TENANT_A), withSubject(patient.toUnqualifiedVersionless().toString()), withId("obs-"), withObservationCode("http://example.com/", "code"), withEncounter(encounter.toUnqualifiedVersionless().toString()));
		Parameters parameters = new Parameters();
		parameters.addParameter().setName("_count").setValue(new IntegerType(theCount));
		parameters.addParameter().setName("_format").setValue(new StringType("json"));
		Bundle execute = myClient.search().forResource("Patient").include(new Include("*")).revInclude(new Include("*")).count(theCount).returnBundle(Bundle.class).execute();


		List<String> foundIds = new ArrayList<>(execute.getEntry().stream().map(entry -> entry.getResource().getIdElement().toUnqualifiedVersionless().toString()).toList());
		//Ensure no duplicates in first page
		assertThat(foundIds).doesNotHaveDuplicates();

		while (execute.getLink("next") != null) {
			execute = myClient.loadPage().next(execute).execute();
			foundIds.addAll(execute.getEntry().stream().map(entry -> entry.getResource().getIdElement().toUnqualifiedVersionless().toString()).toList());
		}
		assertThat(foundIds).doesNotHaveDuplicates();
		assertThat(foundIds).hasSize(3);
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 50})
	public void testPartitioningDoesNotReturnDuplicatesOnPatientEverything(int theCount) {
		myTenantClientInterceptor.setTenantId(TENANT_A);
		IIdType patient = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType encounter = createEncounter(withTenant(TENANT_A), withSubject(patient.toUnqualifiedVersionless().toString()), withId("enc-"),  withIdentifier("http://example.com/", "code"));
		createObservation(withTenant(TENANT_A), withSubject(patient.toUnqualifiedVersionless().toString()), withId("obs-"), withObservationCode("http://example.com/", "code"), withEncounter(encounter.toUnqualifiedVersionless().toString()));

		SystemRequestDetails systemRequestDetails = new SystemRequestDetails();
		systemRequestDetails.setTenantId(TENANT_A);

		Parameters parameters = new Parameters();
		parameters.addParameter().setName("_count").setValue(new IntegerType(theCount));
		parameters.addParameter().setName("_format").setValue(new StringType("json"));

		Bundle everything = myClient.operation().onInstance(patient.toUnqualifiedVersionless().toString()).named("$everything").withParameters(parameters).returnResourceType(Bundle.class).execute();

		List<String> foundIds = new ArrayList<>(everything.getEntry().stream().map(entry -> entry.getResource().getIdElement().toUnqualifiedVersionless().toString()).toList());
		//Ensure no duplicates in first page
		assertThat(foundIds).doesNotHaveDuplicates();

		while (everything.getLink("next") != null) {
			everything = myClient.loadPage().next(everything).execute();
			foundIds.addAll(everything.getEntry().stream().map(entry -> entry.getResource().getIdElement().toUnqualifiedVersionless().toString()).toList());
		}
		assertThat(foundIds).doesNotHaveDuplicates();
		assertThat(foundIds).hasSize(3);
	}

	/**
	 * Tests Encounter/$everything operation with REQUEST_TENANT partitioning
	 *
	 * Steps:
	 * 1. Create Patient in TENANT_A
	 * 2. Create Encounter in TENANT_A referencing the Patient
	 * 3. Call Encounter/$everything
	 * 4. Validate response contains both Encounter and Patient
	 */
	@Test
	public void testEncounterEverything_withRequestTenantPartitioning_shouldReturnEncounterAndPatient() {
		// Arrange - Set tenant context to TENANT_A
		myTenantClientInterceptor.setTenantId(TENANT_A);

		// Create Patient in TENANT_A
		IIdType patient = createPatient(withTenant(TENANT_A), withActiveTrue());

		// Create Encounter in TENANT_A referencing the Patient
		IIdType encounter = createEncounter(withTenant(TENANT_A), withSubject(patient.toUnqualifiedVersionless().toString()));

		// Act - Call Encounter/$everything
		Bundle everythingBundle = myClient.operation()
			.onInstance(encounter.toUnqualifiedVersionless().toString())
			.named("$everything")
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert - Should return at least the Encounter and Patient resources
		assertThat(everythingBundle).isNotNull();
		assertThat(everythingBundle.getEntry())
			.as("Encounter/$everything should return at least Encounter and Patient resources")
			.isNotEmpty()
			.hasSizeGreaterThanOrEqualTo(2);

		// Verify Encounter is in the bundle
		boolean hasEncounter = everythingBundle.getEntry().stream()
			.anyMatch(entry -> entry.getResource() instanceof Encounter
				&& entry.getResource().getIdElement().getIdPart().equals(encounter.getIdPart()));
		assertThat(hasEncounter).as("Bundle should contain the Encounter").isTrue();

		// Verify Patient is in the bundle (referenced by Encounter)
		boolean hasPatient = everythingBundle.getEntry().stream()
			.anyMatch(entry -> entry.getResource() instanceof Patient
				&& entry.getResource().getIdElement().getIdPart().equals(patient.getIdPart()));
		assertThat(hasPatient).as("Bundle should contain the referenced Patient").isTrue();
	}

	@ParameterizedTest
	@CsvSource({
		"TENANT-A, TENANT-B",
		"DEFAULT,  TENANT-A"
	})
	void testPatientTypeEverything_returnsOnlyResourcesFromRequestPartition(String theRequestTenant, String theOtherTenant) {
		// Arrange
		IIdType patient = createPatient(withTenant(theRequestTenant), withActiveTrue());
		IIdType observation = createObservation(withTenant(theRequestTenant), withSubject(patient.toUnqualifiedVersionless().getValue()));

		IIdType unlinkedOtherPatient = createPatient(withTenant(theOtherTenant), withActiveTrue());
		IIdType otherPatient = createPatient(withTenant(theOtherTenant), withActiveTrue());
		IIdType otherObservation = createObservation(withTenant(theOtherTenant), withSubject(otherPatient.toUnqualifiedVersionless().getValue()));

		// Act
		myTenantClientInterceptor.setTenantId(theRequestTenant);
		Bundle everything = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.doesNotContainAnyElementsOf(toUnqualifiedVersionlessIdValues(unlinkedOtherPatient, otherPatient, otherObservation))
			.containsExactlyInAnyOrderElementsOf(toUnqualifiedVersionlessIdValues(patient, observation));
	}

	@Test
	void testPatientTypeEverything_withTypeFilter_returnsOnlyLinkedResourcesFromRequestPartition() {
		// Arrange
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType observationA = createObservation(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()));

		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType observationB = createObservation(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()));

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle everything = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withParameter(Parameters.class, Constants.PARAM_TYPE, new StringType("Observation"))
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.doesNotContain(observationB.toUnqualifiedVersionless().getValue())
			.containsExactly(observationA.toUnqualifiedVersionless().getValue());
	}

	@Test
	void testPatientTypeEverything_withCrossPartitionReference_returnsReferencingResourceFromOtherPartition() {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType observationBForPatientA = createObservation(withTenant(TENANT_B), withSubject(patientA.toUnqualifiedVersionless().getValue()));
		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType observationBForPatientB = createObservation(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()));

		// Act
		List<String> everything = patientTypeEverything(TENANT_A);

		// Assert
		assertThat(everything)
			.doesNotContainAnyElementsOf(toUnqualifiedVersionlessIdValues(patientB, observationBForPatientB))
			.containsExactlyInAnyOrderElementsOf(toUnqualifiedVersionlessIdValues(patientA, observationBForPatientA));
	}

	@Test
	void testPatientTypeEverything_withCrossPartitionReference_doesNotReturnOwnResourceReferencingOtherPartition() {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType observationAForPatientB = createObservation(withTenant(TENANT_A), withSubject(patientB.toUnqualifiedVersionless().getValue()));

		// Act
		List<String> everything = patientTypeEverything(TENANT_A);

		// Assert
		assertThat(everything)
			.doesNotContain(observationAForPatientB.toUnqualifiedVersionless().getValue())
			.contains(patientA.toUnqualifiedVersionless().getValue());
	}

	@Test
	void testPatientTypeEverything_withCrossPartitionReferenceWithoutTargetPartition_returnsReferencingResourceFromOtherPartition() {
		// Arrange: links stored before HFJ_RES_LINK.TARGET_RES_PARTITION_ID existed have no value there
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType observationBForPatientA = createObservation(withTenant(TENANT_B), withSubject(patientA.toUnqualifiedVersionless().getValue()));
		clearTargetResourcePartitionIdOfAllResourceLinks();

		// Act
		List<String> everything = patientTypeEverything(TENANT_A);

		// Assert
		assertThat(everything)
			.containsExactlyInAnyOrderElementsOf(toUnqualifiedVersionlessIdValues(patientA, observationBForPatientA));
	}

	@Test
	void testPatientTypeEverything_inDefaultPartitionWithoutTargetPartition_doesNotReturnResourcesFromOtherPartition() {
		// Arrange: links stored before HFJ_RES_LINK.TARGET_RES_PARTITION_ID existed have no value there,
		// which is also how a link to the default partition is stored when it has no partition ID
		IIdType patient = createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withActiveTrue());
		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType observationBForPatientB = createObservation(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()));
		clearTargetResourcePartitionIdOfAllResourceLinks();

		// Act
		List<String> everything = patientTypeEverything(JpaConstants.DEFAULT_PARTITION_NAME);

		// Assert
		assertThat(everything)
			.doesNotContainAnyElementsOf(toUnqualifiedVersionlessIdValues(patientB, observationBForPatientB))
			.containsExactly(patient.toUnqualifiedVersionless().getValue());
	}

	@ParameterizedTest
	@ValueSource(strings = {"Patient", "Encounter"})
	void testInstanceEverything_withCrossPartitionReference_returnsReferencingResourceFromOtherPartition(String theResourceType) {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType encounterA = createEncounter(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()));
		IIdType observationA = createObservation(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()), withEncounter(encounterA.toUnqualifiedVersionless().getValue()));
		IIdType observationB = createObservation(withTenant(TENANT_B), withSubject(patientA.toUnqualifiedVersionless().getValue()), withEncounter(encounterA.toUnqualifiedVersionless().getValue()));
		IIdType focusId = "Patient".equals(theResourceType) ? patientA : encounterA;

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle everything = myClient.operation()
			.onInstance(focusId.toUnqualifiedVersionless())
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.contains(observationA.toUnqualifiedVersionless().getValue(), observationB.toUnqualifiedVersionless().getValue());
	}

	@Test
	void testEncounterTypeEverything_returnsOnlyResourcesFromRequestPartition() {
		// Arrange
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType encounterA = createEncounter(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()));

		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType encounterB = createEncounter(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()));
		IIdType observationB = createObservation(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()), withEncounter(encounterB.toUnqualifiedVersionless().getValue()));

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle everything = myClient.operation()
			.onType(Encounter.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.doesNotContainAnyElementsOf(toUnqualifiedVersionlessIdValues(patientB, encounterB, observationB))
			.contains(encounterA.toUnqualifiedVersionless().getValue());
	}

	@Test
	void testEncounterTypeEverything_withCrossPartitionReference_returnsReferencingResourceFromOtherPartition() {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType encounterA = createEncounter(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()));
		IIdType observationBForEncounterA = createObservation(withTenant(TENANT_B), withEncounter(encounterA.toUnqualifiedVersionless().getValue()));

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle everything = myClient.operation()
			.onType(Encounter.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.contains(encounterA.toUnqualifiedVersionless().getValue(), observationBForEncounterA.toUnqualifiedVersionless().getValue());
	}

	@Test
	void testPatientTypeEverything_withAllPartitionsRequest_returnsResourcesFromEveryPartition() {
		// Arrange
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType observationA = createObservation(withTenant(TENANT_A), withSubject(patientA.toUnqualifiedVersionless().getValue()));

		IIdType patientB = createPatient(withTenant(TENANT_B), withActiveTrue());
		IIdType observationB = createObservation(withTenant(TENANT_B), withSubject(patientB.toUnqualifiedVersionless().getValue()));

		// Act
		myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
		Bundle everything = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(everything))
			.containsExactlyInAnyOrderElementsOf(toUnqualifiedVersionlessIdValues(patientA, observationA, patientB, observationB));
	}

	@Test
	void testSearchNonPartitionableType_withDatabasePaging_returnsEveryResourceAcrossPages() {
		// Arrange: Questionnaire is not partitionable, so it is stored in the default partition and found from any tenant
		myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		List<String> expectedIds = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			Questionnaire questionnaire = new Questionnaire();
			questionnaire.setId("Questionnaire/Q" + i);
			myClient.update().resource(questionnaire).execute();
			expectedIds.add("Questionnaire/Q" + i);
		}

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle firstPage = myClient.search()
			.forResource(Questionnaire.class)
			.count(10)
			.returnBundle(Bundle.class)
			.execute();

		// Assert
		assertThat(fetchAllPagesAsUnqualifiedVersionlessIds(firstPage)).containsExactlyInAnyOrderElementsOf(expectedIds);
	}

	@Test
	void testLoadPage_withUnknownSearchId_returnsGone() {
		myServer.fhirRequest("/" + TENANT_A)
			.withQueryParam(Constants.PARAM_PAGINGACTION, "unknown-search-id")
			.get()
			.assertStatus(410)
			.assertBodyContains("unknown-search-id", "does not exist and may have expired");
	}

	private List<String> fetchAllPagesAsUnqualifiedVersionlessIds(Bundle theFirstPage) {
		List<String> retVal = new ArrayList<>();
		Bundle page = theFirstPage;
		while (true) {
			page.getEntry().forEach(entry -> retVal.add(entry.getResource().getIdElement().toUnqualifiedVersionless().getValue()));
			if (page.getLink(Bundle.LINK_NEXT) == null) {
				break;
			}
			page = myClient.loadPage().next(page).execute();
		}
		return retVal;
	}

	private List<String> patientTypeEverything(String theTenantId) {
		myTenantClientInterceptor.setTenantId(theTenantId);
		Bundle everything = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();
		return fetchAllPagesAsUnqualifiedVersionlessIds(everything);
	}

	private void clearTargetResourcePartitionIdOfAllResourceLinks() {
		runInTransaction(() -> myEntityManager
			.createNativeQuery("UPDATE HFJ_RES_LINK SET TARGET_RES_PARTITION_ID = NULL")
			.executeUpdate());
	}

	private static List<String> toUnqualifiedVersionlessIdValues(IIdType... theIds) {
		return Arrays.stream(theIds).map(id -> id.toUnqualifiedVersionless().getValue()).toList();
	}

	@Test
	public void testFetchCapabilityStatement() {
		myTenantClientInterceptor.setTenantId(TENANT_A);
		CapabilityStatement cs = myClient.capabilities().ofType(CapabilityStatement.class).execute();

		assertEquals("HAPI FHIR Server", cs.getSoftware().getName());
		assertEquals(myServerBase + "/TENANT-A/metadata", myCapturingInterceptor.getLastRequest().getUri());
	}

	@Test
	public void testCreateAndRead_NamedTenant() {

		// Create patients

		IIdType idA = createPatient(withTenant(TENANT_A), withActiveTrue());
		createPatient(withTenant(TENANT_B), withActiveFalse());

		runInTransaction(() -> {
			PartitionEntity partition = myPartitionDao.findForName(TENANT_A).orElseThrow(IllegalStateException::new);
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(partition.getId(), resourceTable.getPartitionId().getPartitionId());
		});

		// Now read back

		myTenantClientInterceptor.setTenantId(TENANT_A);
		Patient response = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(response.getActive());

		// Update resource (should remain in correct partition)

		createPatient(withActiveFalse(), withId(idA));

		// Now read back

		response = myClient.read().resource(Patient.class).withId(idA.withVersion("2")).execute();
		assertFalse(response.getActive());

		myTenantClientInterceptor.setTenantId(TENANT_B);
		try {
			myClient.read().resource(Patient.class).withId(idA).execute();
			fail();
		} catch (ResourceNotFoundException e) {
			// good
		}
	}

	@Test
	public void testCreateAndRead_DefaultTenant() {

		// Create patients

		IIdType idA = createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withActiveTrue());
		createPatient(withTenant(TENANT_B), withActiveFalse());

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
			assertNull(resourceTable.getPartitionId().getPartitionId());
		});


		// Now read back

		myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		Patient response = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(response.getActive());

		// Update resource (should remain in correct partition)

		createPatient(withActiveFalse(), withId(idA));

		// Now read back

		response = myClient.read().resource(Patient.class).withId(idA.withVersion("2")).execute();
		assertFalse(response.getActive());

		// Try reading from wrong partition

		myTenantClientInterceptor.setTenantId(TENANT_B);
		try {
			myClient.read().resource(Patient.class).withId(idA).execute();
			fail();
		} catch (ResourceNotFoundException e) {
			// good
		}
	}

	@Test
	public void testFindAndResolveByForcedIdWithNoType() {
		// Create patients
		String patientId = "AAA";
		IIdType idA = createPatient(withId(patientId));

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeIncludeDeleted(
				"Patient", List.of(patientId)
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoType(
				"Patient", List.of(patientId), true
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Delete resource
		deletePatient(JpaConstants.DEFAULT_PARTITION_NAME, idA);

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeIncludeDeleted(
				"Patient", List.of(patientId)
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoType(
				"Patient", List.of(patientId), true
			);
			assertThat(forcedIds).hasSize(0);
		});
	}

	@Test
	public void findAndResolveByForcedIdWithNoTypeInPartitionNull() {
		// Create patients
		String patientId = "AAA";
		IIdType idA = createPatient(withId(patientId));

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionNull(
				"Patient", List.of(patientId), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionNull(
				"Patient", List.of(patientId), true
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Delete resource
		deletePatient(JpaConstants.DEFAULT_PARTITION_NAME, idA);

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionNull(
				"Patient", List.of(patientId), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionNull(
				"Patient", List.of(patientId), true
			);
			assertEquals(0, forcedIds.size());
		});
	}

	@Test
	public void testFindAndResolveByForcedIdWithNoTypeInPartitionIdOrNullPartitionId(){
		// Create patients
		String patientId = "AAA";
		IIdType idA = createPatient(withTenant(TENANT_A), withId(patientId));

		createPatient(withId("BBB"));

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionIdOrNullPartitionId(
				"Patient", List.of(patientId), List.of(TENANT_A_ID), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionIdOrNullPartitionId(
				"Patient", List.of(patientId), List.of(TENANT_A_ID), true
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		deletePatient(TENANT_A, idA);

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionIdOrNullPartitionId(
				"Patient", List.of(patientId), List.of(TENANT_A_ID), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartitionIdOrNullPartitionId(
				"Patient", List.of(patientId), List.of(TENANT_A_ID), true
			);
			assertEquals(0, forcedIds.size());
		});
	}

	@Test
	public void testFindAndResolveByForcedIdWithNoTypeInPartition() {
		// Create patients
		String patientId = "AAA";
		IIdType idA = createPatient(withTenant(TENANT_A), withId(patientId));

		createPatient(withTenant(TENANT_B), withId("BBB"));

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartition(
				"Patient", List.of(patientId), Arrays.asList(TENANT_A_ID, TENANT_B_ID), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartition(
				"Patient", List.of(patientId), Arrays.asList(TENANT_A_ID, TENANT_B_ID), true
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		deletePatient(TENANT_A, idA);

		// Search and include deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartition(
				"Patient", List.of(patientId), Arrays.asList(TENANT_A_ID, TENANT_B_ID), false
			);
			assertContainsSingleForcedId(forcedIds, patientId);
		});

		// Search and filter deleted
		runInTransaction(() -> {
			Collection<Object[]> forcedIds = myResourceTableDao.findAndResolveByForcedIdWithNoTypeInPartition(
				"Patient", List.of(patientId), Arrays.asList(TENANT_A_ID, TENANT_B_ID), true
			);
			assertEquals(0, forcedIds.size());
		});
	}

	private void assertContainsSingleForcedId(Collection<Object[]> forcedIds, String patientId){
		assertThat(forcedIds).hasSize(1);
		assertEquals(patientId, forcedIds.stream().toList().get(0)[2]);
	}

	private void deletePatient(String tenantId, IIdType patientId){
		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(tenantId);
		myPatientDao.delete(patientId, requestDetails);
	}

	@Test
	public void testCreateAndRead_NonPartitionableResource_DefaultTenant() {

		// Create patients

		IIdType idA = createResource("NamingSystem", withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withStatus("draft"));

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
			assertNull(resourceTable.getPartitionId().getPartitionId());
		});

	}


	@Test
	public void testCreate_InvalidTenant() {

		myTenantClientInterceptor.setTenantId("TENANT-ZZZ");
		Patient patientA = new Patient();
		patientA.setActive(true);
		try {
			myClient.create().resource(patientA).execute();
			fail();
		} catch (ResourceNotFoundException e) {
			assertThat(e.getMessage()).contains("Partition name \"TENANT-ZZZ\" is not valid");
		}

	}


	@Test
	public void testTransaction() {
		Bundle input = new Bundle();
		input.setType(Bundle.BundleType.TRANSACTION);

		Organization org = new Organization();
		org.setId(IdType.newRandomUuid());
		org.setName("org");
		input.addEntry()
			.setFullUrl(org.getId())
			.setResource(org)
			.getRequest().setUrl("Organization").setMethod(Bundle.HTTPVerb.POST);

		Patient p = new Patient();
		p.getMeta().addTag("http://system", "code", "diisplay");
		p.addName().setFamily("FAM");
		p.addIdentifier().setSystem("system").setValue("value");
		p.setBirthDate(new Date());
		p.getManagingOrganization().setReference(org.getId());
		input.addEntry()
			.setFullUrl(p.getId())
			.setResource(p)
			.getRequest().setUrl("Patient").setMethod(Bundle.HTTPVerb.POST);

		myTenantClientInterceptor.setTenantId(TENANT_A);
		Bundle response = myClient.transaction().withBundle(input).execute();

		IdType idA = new IdType(response.getEntry().get(0).getResponse().getLocation());
		IdType idB = new IdType(response.getEntry().get(1).getResponse().getLocation());

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(1, resourceTable.getPartitionId().getPartitionId());
			resourceTable = myResourceTableDao.findById(JpaPid.fromId(idB.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(1, resourceTable.getPartitionId().getPartitionId());
		});

	}

	@Test
	void testTransactionCreate_withCrossPartitionReference_linksTargetInOtherPartition() {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue()).toUnqualifiedVersionless();
		Bundle input = buildTransactionCreatingObservationFor(patientA);

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_B);
		Bundle response = myClient.transaction().withBundle(input).execute();

		// Assert
		String observationId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless().getValue();
		Bundle observationsOfPatientA = myClient.search()
			.forResource(Observation.class)
			.where(Observation.SUBJECT.hasId(patientA))
			.returnBundle(Bundle.class)
			.execute();
		assertThat(toUnqualifiedVersionlessIdValues(observationsOfPatientA)).containsExactly(observationId);
	}

	@Test
	void testTransactionCreate_withCrossPartitionReferenceToDeletedTarget_isRejected() {
		// Arrange
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType patientA = createPatient(withTenant(TENANT_A), withActiveTrue()).toUnqualifiedVersionless();
		myTenantClientInterceptor.setTenantId(TENANT_A);
		myClient.delete().resourceById(patientA).execute();
		Bundle input = buildTransactionCreatingObservationFor(patientA);

		// Act
		myTenantClientInterceptor.setTenantId(TENANT_B);

		// Assert
		assertThatThrownBy(() -> myClient.transaction().withBundle(input).execute())
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining(Msg.code(1096) + "Resource " + patientA.getValue() + " is deleted");
	}

	private Bundle buildTransactionCreatingObservationFor(IIdType thePatientId) {
		Observation observation = new Observation();
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.getSubject().setReference(thePatientId.getValue());
		BundleBuilder bundleBuilder = new BundleBuilder(myFhirContext);
		bundleBuilder.addTransactionCreateEntry(observation);
		return (Bundle) bundleBuilder.getBundle();
	}

	@Test
	public void testTransactionPut_withSearchNarrowingInterceptor_createsPatient() {
		// setup
		IBaseResource patientA = buildPatient(withTenant(TENANT_B), withActiveTrue(), withId("1234a"),
			withFamily("Family"), withGiven("Given"));

		Bundle transactioBundle = new Bundle();
		transactioBundle.setType(Bundle.BundleType.TRANSACTION);
		transactioBundle.addEntry()
			.setFullUrl("http://localhost:8000/TENANT-A/Patient/1234a")
			.setResource((Resource) patientA)
			.getRequest().setUrl("Patient/1234a").setMethod(Bundle.HTTPVerb.PUT);

		myServer.registerInterceptor(new SearchNarrowingInterceptor());

		// execute
		myClient.transaction().withBundle(transactioBundle).execute();

		// verify - read back using DAO
		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		Patient patient1 = myPatientDao.read(new IdType("Patient/1234a"), requestDetails);
		assertEquals("Family", patient1.getName().get(0).getFamily());
	}

	@Test
	public void testTransactionPatch_withConditionalAndMatchUrlCache_sameMatchUrlInDifferentPartitionShouldNotBeFound() {
		// Given
		myStorageSettings.setMatchUrlCacheEnabled(true);

		IBaseResource patientToCreate = buildPatient(withTenant(TENANT_A), withActiveTrue(), withId("1234a"),
			withFamily("Family"), withGiven("Given"), withBirthdate("1970-01-01"));
		myClient.update().resource(patientToCreate).execute();

		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_A);
		JpaPid patientPid = (JpaPid) myPatientDao.readEntity(new IdType("1234a"), requestDetails).getPersistentId();

		String thePatientMatchUrl = "Patient?_id=1234a";
		Bundle patchBundle1 = createPatchBundleReplaceBirthDateOnPatient("2000-01-01", thePatientMatchUrl);

		// When
		myTenantClientInterceptor.setTenantId(TENANT_A);
		myClient.transaction().withBundle(patchBundle1).execute();
		Patient patient1 = myPatientDao.read(new IdType("Patient/1234a"), requestDetails);

		// Then: the Patch is successful and the match url is cached
		assertEquals("Family", patient1.getName().get(0).getFamily());
		assertThat(patient1.getBirthDateElement().getValueAsString()).isEqualTo("2000-01-01");

		// Verify that the entry is put into cache
		verify(myMemoryCacheService).putAfterCommit(eq(MemoryCacheService.CacheEnum.MATCH_URL), eq(thePatientMatchUrl), myMatchUrlCacheValueCaptor.capture());
		JpaPid actualCachedPid = myMatchUrlCacheValueCaptor.getValue();
		assertThat(actualCachedPid.getId()).isEqualTo(patientPid.getId());
		assertThat(actualCachedPid.getPartitionId()).isEqualTo(TENANT_A_ID);

		reset(myMemoryCacheService);
		Bundle patchBundle2 = createPatchBundleReplaceBirthDateOnPatient("2025-01-01", thePatientMatchUrl);

		try {
			// When: Perform Patch with the same match url, but in another partition
			myTenantClientInterceptor.setTenantId(TENANT_B);
			myClient.transaction().withBundle(patchBundle2).execute();
			fail();
		} catch (ResourceNotFoundException e) {
			// Then: the match URl cache should not be resolved
			assertThat(e.getMessage()).contains("Invalid match URL \"" + thePatientMatchUrl + "\" - No resources match this search");
			Patient patientInDb = myPatientDao.read(new IdType("Patient/1234a"), requestDetails);
			assertEquals("Family", patientInDb.getName().get(0).getFamily());
			assertThat(patientInDb.getBirthDateElement().getValueAsString()).isEqualTo("2000-01-01");
			verify(myMemoryCacheService, never()).putAfterCommit(eq(MemoryCacheService.CacheEnum.MATCH_URL), eq(thePatientMatchUrl), any());
		}
	}

	private static Bundle createPatchBundleReplaceBirthDateOnPatient(String theDate, String thePatientUrl) {
		Parameters patch = new Parameters();
		Parameters.ParametersParameterComponent operation = patch.addParameter();
		operation.setName("operation");
		operation.addPart().setName("type").setValue(new CodeType("replace"));
		operation.addPart().setName("path").setValue(new CodeType("Patient.birthDate"));
		operation.addPart().setName("value").setValue(new DateType(theDate));

		Bundle input = new Bundle();
		input.setType(Bundle.BundleType.TRANSACTION);
		input.addEntry()
			.setFullUrl(thePatientUrl)
			.setResource(patch)
			.getRequest().setUrl(thePatientUrl)
			.setMethod(Bundle.HTTPVerb.PATCH);
		return input;
	}

	@Test
	public void testUpdate_withConditionalReferenceAndMatchUrlCache_sameMatchUrlInDifferentPartitionShouldNotBeFound() {
		// Given
		myStorageSettings.setMatchUrlCacheEnabled(true);

		IBaseResource patientA = buildPatient(withTenant(TENANT_A), withActiveTrue(), withId("1234a"),
			withFamily("Family"), withGiven("Given"));
		myClient.update().resource(patientA).execute();

		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_A);
		JpaPid patientPid = (JpaPid) myPatientDao.readEntity(new IdType("1234a"), requestDetails).getPersistentId();

		Encounter encounter = new Encounter();
		encounter.setId("1234b");
		String thePatientMatchUrl = "Patient?_id=1234a";
		encounter.setSubject(new Reference(thePatientMatchUrl));

		// When
		myTenantClientInterceptor.setTenantId(TENANT_A);
		myClient.update().resource(encounter).execute();

		// Then: ensure the Encounter is updated
		Encounter encounter1 = myEncounterDao.read(new IdType("Encounter/1234b"), requestDetails);
		assertEquals("Patient/1234a", encounter1.getSubject().getReference());

		// Also ensure that the match URL cache is populated after resolving
		verify(myMemoryCacheService).putAfterCommit(eq(MemoryCacheService.CacheEnum.MATCH_URL), eq(thePatientMatchUrl), myMatchUrlCacheValueCaptor.capture());
		JpaPid actualCachedPid = myMatchUrlCacheValueCaptor.getValue();
		assertThat(actualCachedPid.getId()).isEqualTo(patientPid.getId());
		assertThat(actualCachedPid.getPartitionId()).isEqualTo(TENANT_A_ID);

		reset(myMemoryCacheService);
		encounter.setId("1234c");

		try {
			// When: try to update the Encounter again with the same Patient match url, but on Partition B
			myTenantClientInterceptor.setTenantId(TENANT_B);
			myClient.update().resource(encounter).execute();
			fail();
		} catch (ResourceNotFoundException e) {
			// Then: the match URL should fail to resolve
			assertThat(e.getMessage()).contains("Invalid match URL \"" + thePatientMatchUrl + "\" - No resources match this search");
			verify(myMemoryCacheService, never()).putAfterCommit(eq(MemoryCacheService.CacheEnum.MATCH_URL), eq(thePatientMatchUrl), any());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"Patient/1234a", "TENANT-B/Patient/1234a"})
	public void testTransactionGet_withSearchNarrowingInterceptor_retrievesPatient(String theEntryUrl) {
		// setup
		createPatient(withTenant(TENANT_B), withActiveTrue(), withId("1234a"),
			withFamily("Family"), withGiven("Given"));

		Bundle transactioBundle = new Bundle();
		transactioBundle.setType(Bundle.BundleType.TRANSACTION);
		transactioBundle.addEntry()
			.getRequest().setUrl(theEntryUrl).setMethod(Bundle.HTTPVerb.GET);

		myServer.registerInterceptor(new SearchNarrowingInterceptor());

		// execute
		Bundle result = myClient.transaction().withBundle(transactioBundle).execute();

		// verify
		assertThat(result.getEntry()).hasSize(1);
		Patient retrievedPatient = (Patient) result.getEntry().get(0).getResource();
		assertNotNull(retrievedPatient);
		assertEquals("Family", retrievedPatient.getName().get(0).getFamily());
	}

	@Test
	public void testDirectDaoAccess_PartitionInRequestDetails_Create() {

		// Create patients
		IBaseResource patientA = buildPatient(withActiveTrue());
		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		IIdType idA = myPatientDao.create((Patient) patientA, requestDetails).getId();

		IBaseResource patientB = buildPatient(withActiveFalse());
		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		IIdType idB = myPatientDao.create((Patient) patientB, requestDetails).getId();

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
			assertNull(resourceTable.getPartitionId().getPartitionId());
			resourceTable = myResourceTableDao.findById(JpaPid.fromId(idB.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(2, resourceTable.getPartitionId().getPartitionId());
		});


		// Now read back

		myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		Patient response = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(response.getActive());

		myTenantClientInterceptor.setTenantId(TENANT_B);
		response = myClient.read().resource(Patient.class).withId(idB).execute();
		assertFalse(response.getActive());

		// Read back using DAO

		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		response = myPatientDao.read(idA, requestDetails);
		assertTrue(response.getActive());

		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		response = myPatientDao.read(idB, requestDetails);
		assertFalse(response.getActive());

	}

	@Test
	@Disabled("This test relied on a tenantId mismatch with the partition ID of the resource - This " +
		"doesn't really make sense since tenant ID != partition ID")
	public void testPartitionInRequestDetails_UpdateWithWrongTenantId() {
		IIdType idA = createPatient(withTenant(TENANT_A), withActiveTrue()).toVersionless();
		IBaseResource patientA = buildPatient(withId(idA), withActiveTrue());
		RequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		try {
			myPatientDao.update((Patient) patientA, requestDetails);
			fail();
		} catch (InvalidRequestException e) {
			String idPart = ((Patient) patientA).getIdElement().getIdPart();
			assertThat(e.getMessage()).contains("HAPI-0960: Can not create resource with ID[" + idPart + "]");
		}
	}

	@Test
	public void testDirectDaoAccess_PartitionInRequestDetails_Update() {

		IIdType idA = createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withActiveFalse()).toVersionless();
		IIdType idB = createPatient(withTenant(TENANT_B), withActiveTrue()).toVersionless();

		// Create patients
		IBaseResource patientA = buildPatient(withId(idA), withActiveTrue());
		RequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		myPatientDao.update((Patient) patientA, requestDetails);

		IBaseResource patientB = buildPatient(withId(idB), withActiveFalse());
		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		myPatientDao.update((Patient) patientB, requestDetails);

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
			assertNull(resourceTable.getPartitionId().getPartitionId());
			resourceTable = myResourceTableDao.findById(JpaPid.fromId(idB.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(2, resourceTable.getPartitionId().getPartitionId());
		});


		// Now read back

		myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		Patient response = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(response.getActive());

		myTenantClientInterceptor.setTenantId(TENANT_B);
		response = myClient.read().resource(Patient.class).withId(idB).execute();
		assertFalse(response.getActive());

		// Read back using DAO

		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
		response = myPatientDao.read(idA, requestDetails);
		assertTrue(response.getActive());

		requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_B);
		response = myPatientDao.read(idB, requestDetails);
		assertFalse(response.getActive());

	}

	@Test
	public void testDirectDaoAccess_PartitionInRequestDetails_Transaction() {
		Bundle input = new Bundle();
		input.setType(Bundle.BundleType.TRANSACTION);

		Organization org = new Organization();
		org.setId(IdType.newRandomUuid());
		org.setName("org");
		input.addEntry()
			.setFullUrl(org.getId())
			.setResource(org)
			.getRequest().setUrl("Organization").setMethod(Bundle.HTTPVerb.POST);

		Patient p = new Patient();
		p.getMeta().addTag("http://system", "code", "diisplay");
		p.addName().setFamily("FAM");
		p.addIdentifier().setSystem("system").setValue("value");
		p.setBirthDate(new Date());
		p.getManagingOrganization().setReference(org.getId());
		input.addEntry()
			.setFullUrl(p.getId())
			.setResource(p)
			.getRequest().setUrl("Patient").setMethod(Bundle.HTTPVerb.POST);

		RequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.setTenantId(TENANT_A);
		Bundle response = mySystemDao.transaction(requestDetails, input);

		IdType idA = new IdType(response.getEntry().get(0).getResponse().getLocation());
		IdType idB = new IdType(response.getEntry().get(1).getResponse().getLocation());

		runInTransaction(() -> {
			ResourceTable resourceTable = myResourceTableDao.findById(JpaPid.fromId(idA.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(1, resourceTable.getPartitionId().getPartitionId());
			resourceTable = myResourceTableDao.findById(JpaPid.fromId(idB.getIdPartAsLong())).orElseThrow(IllegalStateException::new);
            assert resourceTable.getPartitionId().getPartitionId() != null;
            assertEquals(1, resourceTable.getPartitionId().getPartitionId());
		});

	}

	@Test
	public void testDirectDaoAccess_PartitionInRequestDetails_TransactionWithGet() {
		Bundle input = new Bundle();
		input.setType(Bundle.BundleType.TRANSACTION);
		input.addEntry()
			.getRequest().setUrl("Patient").setMethod(Bundle.HTTPVerb.GET);

		try {
			RequestDetails requestDetails = new SystemRequestDetails();
			requestDetails.setTenantId(TENANT_A);
			mySystemDao.transaction(requestDetails, input);
			fail();
		} catch (MethodNotAllowedException e) {
			assertEquals(Msg.code(531) + "Can not call transaction GET methods from this context", e.getMessage());
		}

	}

	@Test
	public void testIncludeInTenantWithAssignedID() {
		IIdType idA = createResource("Patient", withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withId("test"), withFamily("Smith"), withActiveTrue());
		createConditionWithAllowedUnqualified(idA);

		logAllResources();
		logAllResourceLinks();

		myCaptureQueriesListener.clear();
		Bundle response = myClient.search().byUrl(myClient.getServerBase() + "/" + TENANT_A + "/Condition?subject=Patient/" + idA.getIdPart() + "&_include=Condition:subject").returnBundle(Bundle.class).execute();
		myCaptureQueriesListener.logSelectQueries();
		assertThat(response.getEntry()).hasSize(2);
	}

	@Test
	public void testIncludeInTenantWithAutoGeneratedID() {
		IIdType idA = createResource("Patient", withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withFamily("Smith"), withActiveTrue());
		createConditionWithAllowedUnqualified(idA);
		Bundle response = myClient.search().byUrl(myClient.getServerBase() + "/" + TENANT_A + "/Condition?subject=Patient/" + idA.getIdPart() + "&_include=Condition:subject").returnBundle(Bundle.class).execute();
		assertThat(response.getEntry()).hasSize(2);
	}

	@Test
	public void testDetermineGenericPartitionForRequest() {
		ServletRequestDetails request = mock(ServletRequestDetails.class);
		when(request.getResourceName()).thenReturn("MeasureReport");
		when(request.getRestOperationType()).thenReturn(RestOperationTypeEnum.CREATE);
		when(request.getId()).thenReturn(new IdType("Measure", "123"));
		when(request.getTenantId()).thenReturn(TENANT_A);
		RequestPartitionId result = myRequestPartitionHelperSvc.determineGenericPartitionForRequest(request);
		assertThat(result).isNotNull();
		assertThat(result.getPartitionIds()).contains(1);
		assertThat(result.getPartitionNames()).contains(TENANT_A);
	}

	private void createConditionWithAllowedUnqualified(IIdType idA) {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType idB = createResource("Condition", withTenant(TENANT_A), withObservationCode("http://cs", "A"));
		Condition theCondition = myClient.read().resource(Condition.class).withId(idB).execute();
		theCondition.getSubject().setReference("Patient/" + idA.getIdPart());
		logAllResources();
		myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
		doUpdateResource(theCondition);
	}

	/**
	 * Reproduced <a href="https://gitlab.com/simpatico.ai/cdr/-/issues/7241">this issue</a>
	 */
	@Test
	public void testSourceSearchRetrievesResourcesFromOtherPartitions() {
		createPatient(withTenant(TENANT_A), withActiveTrue(), withSource("in-tenant-A"), withGender("female"));

		// setup works well for other parameter types i.e. 'gender'
		{
			// execute
			Bundle result = myClient.search().byUrl(myClient.getServerBase() + "/TENANT-B/Patient?gender=female").returnBundle(Bundle.class).execute();

			// validate search didn't find resource created in different partition
			assertThat(result.getEntry()).isEmpty();
		}

		// also works well when no parameters
		{
			// execute
			Bundle result = myClient.search().byUrl(myClient.getServerBase() + "/TENANT-B/Patient").returnBundle(Bundle.class).execute();

			// validate search didn't find resource created in different partition
			assertThat(result.getEntry()).isEmpty();
		}

		// also works well when any additional parameter, besides '_source'
		{
			// execute
			Bundle result = myClient.search().byUrl(myClient.getServerBase() + "/TENANT-B/Patient?_source=in-tenant-A&gender=female").returnBundle(Bundle.class).execute();

			// validate search didn't find resource created in different partition
			assertThat(result.getEntry()).isEmpty();
		}

		// but didn't work (before referenced issue fix) when only '_source' parameter
		{
			// execute
			Bundle result = myClient.search().byUrl(myClient.getServerBase() + "/TENANT-B/Patient?_source=in-tenant-A").returnBundle(Bundle.class).execute();

			// validate search didn't find resource created in different partition
			assertThat(result.getEntry()).isEmpty();
		}
	}

	@Nested
	public class PartitionTesting {

		@Autowired
		private BulkDataExportProvider myProvider;

		@ParameterizedTest
		@ValueSource(strings = {
			TENANT_A, TENANT_B, JpaConstants.DEFAULT_PARTITION_NAME
		})
		public void testBulkExportForDifferentPartitions(String theTenantName) {
			setBulkDataExportProvider();
			testBulkExport(theTenantName);
		}

		private void testBulkExport(String theTenantId) {
			// setup

			// Should match
			createPatient(withTenant(theTenantId), withId("A"));
			createObservation(withTenant(theTenantId), withId("AO"), withSubject("Patient/A"));

			// Should not match
			createPatient(withTenant(TENANT_C), withId("C"));
			createObservation(withTenant(TENANT_C), withId("CO"), withSubject("Patient/C"));

			myTenantClientInterceptor.setTenantId(theTenantId);

			BulkExportJobHelper helper = new BulkExportJobHelper(myClient);

			Parameters parameters = new Parameters();
			parameters.addParameter(JpaConstants.PARAM_EXPORT_OUTPUT_FORMAT, new StringType(CT_FHIR_NDJSON));
			parameters.addParameter(JpaConstants.PARAM_EXPORT_TYPE, new StringType("Patient,Observation,Organization"));
			MethodOutcome outcome = myClient
				.operation()
				.onServer()
				.named(OPERATION_EXPORT)
				.withParameters(parameters)
				.withAdditionalHeader(HEADER_PREFER, HEADER_PREFER_RESPOND_ASYNC)
				.returnMethodOutcome()
				.execute();

			String jobInstanceId = Batch2JobHelper.getJobIdFromPollingLocation(outcome);
			JobInstance jobInstance = myBatch2JobHelper.awaitJobCompletion(jobInstanceId, 60);
			BulkExportJobResults result =  JsonUtil.deserialize(jobInstance.getReport(), BulkExportJobResults.class);
			BulkExportJobHelper.BulkExportContents fetchedResults = helper.fetchJobResults(result);
			assertThat(fetchedResults.getResourceIdPartsForType("Patient")).containsExactlyInAnyOrder("A");
			assertThat(fetchedResults.getResourceIdPartsForType("Observation")).containsExactlyInAnyOrder("AO");

		}

		@BeforeEach
		public void setBulkDataExportProvider() {
			myServer.getRestfulServer().registerProvider(myProvider);
		}

		private String buildExportUrl(String createInPartition, String jobId) {
			return myClient.getServerBase() + "/" + createInPartition + "/" + ProviderConstants.OPERATION_EXPORT_POLL_STATUS + "?"
				+ JpaConstants.PARAM_EXPORT_POLL_STATUS_JOB_ID + "=" + jobId;
		}
	}

	/**
	 * This is a partitioned version of the same test in
	 * {@link FhirResourceDaoR4ConcurrentWriteTest#testTransactionCreates_WithConcurrencySemaphore_DontLockOnCachedMatchUrlsForConditionalCreate()}
	 */
	@Nested
	class TestConcurrencyInterceptorInPartitioningMode {
		private static final int THREAD_COUNT = 10;

		private ExecutorService myExecutor;
		CompletionService<Boolean> myCompletionService;
		private TransactionConcurrencySemaphoreInterceptor myConcurrencySemaphoreInterceptor;

		@BeforeEach
		public void before() {
			myExecutor = Executors.newFixedThreadPool(THREAD_COUNT);
			myCompletionService = new ExecutorCompletionService<>(myExecutor);
			myConcurrencySemaphoreInterceptor = new TransactionConcurrencySemaphoreInterceptor(myMemoryCacheService);

			RestfulServer server = new RestfulServer(myFhirContext);
			when(mySrd.getServer()).thenReturn(server);
		}

		@AfterEach
		public void after() {
			myExecutor.shutdown();
			myInterceptorRegistry.unregisterInterceptor(myConcurrencySemaphoreInterceptor);
		}

		@Test
		public void testTransactionCreates_WithConcurrencySemaphore_DontLockOnCachedMatchUrlsForConditionalCreate() {
			myStorageSettings.setMatchUrlCacheEnabled(true);
			myPartitionSettings.setConditionalCreateDuplicateIdentifiersEnabled(true);
			myInterceptorRegistry.registerInterceptor(myConcurrencySemaphoreInterceptor);
			myConcurrencySemaphoreInterceptor.setLogWaits(true);

			Callable<Boolean> creatorForPartitionA = () -> {
				Bundle input = createBundleForRunnableTransaction();
				SystemRequestDetails requestDetails = new SystemRequestDetails();
				requestDetails.setTenantId(TENANT_A);
				return executeTransactionOrThrow(requestDetails, input);
			};

			Callable<Boolean> creatorForPartitionB = () -> {
				Bundle input = createBundleForRunnableTransaction();
				SystemRequestDetails requestDetails = new SystemRequestDetails();
				requestDetails.setTenantId(TENANT_B);
				return executeTransactionOrThrow(requestDetails, input);
			};

			for (int set = 0; set < 3; set++) {
				myConcurrencySemaphoreInterceptor.clearSemaphores();

				for (int j = 0; j < 10; j++) {
					if (j % 2 == 0) {
						myCompletionService.submit(creatorForPartitionA);
					} else {
						myCompletionService.submit(creatorForPartitionB);
					}
				}

				executeFutures(myCompletionService, 10);

				// Only a thread from the first iteration (set) will acquire the semaphores for the match urls
				// Since the match URLs will still be present in the Match URL cache for the remaining of the test
				if (set == 0) {
					assertEquals(2, myConcurrencySemaphoreInterceptor.countSemaphores());
				} else {
					assertEquals(0, myConcurrencySemaphoreInterceptor.countSemaphores());
				}
			}

			runInTransaction(() -> {
				Map<String, Integer> counts = getResourceCountMap();
				assertEquals(4, counts.get("Patient"), counts.toString());
			});
		}

		private boolean executeTransactionOrThrow(SystemRequestDetails requestDetails, Bundle input) {
			try {
				mySystemDao.transaction(requestDetails, input);
				return true;
			} catch (Throwable theError) {
				String bundleAsString = myFhirContext.newJsonParser().encodeResourceToString(input);
				ourLog.error("Caught an error during processing instance {}", bundleAsString, theError);
				throw new InternalErrorException("Caught an error during processing instance " + bundleAsString, theError);
			}
		}

		private Bundle createBundleForRunnableTransaction() {
			BundleBuilder bb = new BundleBuilder(myFhirContext);

			Patient patient1 = new Patient();
			patient1.addIdentifier().setSystem("http://foo").setValue("1");
			bb.addTransactionCreateEntry(patient1).conditional("Patient?identifier=http://foo|1");

			Patient patient2 = new Patient();
			patient2.addIdentifier().setSystem("http://foo").setValue("2");
			bb.addTransactionCreateEntry(patient2).conditional("Patient?identifier=http://foo|2");

			return (Bundle) bb.getBundle();
		}

		@Nonnull
		private Map<String, Integer> getResourceCountMap() {
			Map<String, Integer> counts = new TreeMap<>();
			myResourceTableDao
				.findAll()
				.forEach(t -> {
					counts.putIfAbsent(t.getResourceType(), 0);
					int value = counts.get(t.getResourceType());
					value++;
					counts.put(t.getResourceType(), value);
				});
			ourLog.info("Counts: {}", counts);
			return counts;
		}
	}

	/**
	 * The <code>_pid</code> search parameter matches a resource by its internal database id. These tests require a match URL that uses <code>_pid</code> to match only
	 * resources in the partition of the request.
	 */
	// Created by Claude Fable 5.2
	@Nested
	class PidMatchUrl {

		private static final String FAMILY_STORED_IN_TENANT_B = "StoredInTenantB";
		private static final String FAMILY_SENT_BY_TENANT_A = "SentByTenantA";

		private record ResourceIdAndPid(IIdType id, long pid) {}

		@Test
		void testConditionalUpdate_pidOfResourceInOtherTenant_isRejectedAndChangesNothing() {
			ResourceIdAndPid patientInTenantB = createPatientInTenantB();

			Patient body = new Patient();
			body.addName().setFamily(FAMILY_SENT_BY_TENANT_A);

			// A conditional update with no match creates the resource, but a new Patient could never
			// have the requested id. The request is rejected and tenant A stays empty.
			myTenantClientInterceptor.setTenantId(TENANT_A);
			assertThatThrownBy(() -> myClient
							.update()
							.resource(body)
							.conditionalByUrl("Patient?_pid=" + patientInTenantB.pid())
							.execute())
					.isInstanceOf(InvalidRequestException.class);

			Bundle patientsInTenantA = myClient
					.search()
					.forResource(Patient.class)
					.returnBundle(Bundle.class)
					.execute();
			assertThat(patientsInTenantA.getEntry()).isEmpty();
			assertPatientInTenantBIsUnchanged(patientInTenantB);
		}

		@Test
		void testConditionalPatch_pidOfResourceInOtherTenant_isNotFound() {
			ResourceIdAndPid patientInTenantB = createPatientInTenantB();

			Parameters patch = new Parameters();
			Parameters.ParametersParameterComponent operation = patch.addParameter().setName("operation");
			operation.addPart().setName("type").setValue(new CodeType("replace"));
			operation.addPart().setName("path").setValue(new StringType("Patient.name.family"));
			operation.addPart().setName("value").setValue(new StringType(FAMILY_SENT_BY_TENANT_A));

			// A patch response carries the patched resource. If the match URL resolved tenant B's Patient,
			// tenant A would both change it and read it.
			myTenantClientInterceptor.setTenantId(TENANT_A);
			assertThatThrownBy(() -> myClient
							.patch()
							.withFhirPatch(patch)
							.conditionalByUrl("Patient?_pid=" + patientInTenantB.pid())
							.execute())
					.isInstanceOf(ResourceNotFoundException.class);

			assertPatientInTenantBIsUnchanged(patientInTenantB);
		}

		@Test
		void testConditionalDelete_pidOfResourceInOtherTenant_leavesThatResourceInPlace() {
			ResourceIdAndPid patientInTenantB = createPatientInTenantB();

			myTenantClientInterceptor.setTenantId(TENANT_A);
			myClient.delete()
					.resourceConditionalByUrl("Patient?_pid=" + patientInTenantB.pid())
					.execute();

			assertPatientInTenantBIsUnchanged(patientInTenantB);
		}

		@Test
		void testConditionalCreate_pidOfResourceInOtherTenant_answersLikePidThatNoResourceHas() {
			ResourceIdAndPid patientInTenantB = createPatientInTenantB();
			long pidNoResourceHas = patientInTenantB.pid() + 1_000_000L;

			myTenantClientInterceptor.setTenantId(TENANT_A);
			int statusForPidInOtherTenant = statusCodeOfRejectedConditionalCreate(patientInTenantB.pid());
			int statusForPidNoResourceHas = statusCodeOfRejectedConditionalCreate(pidNoResourceHas);

			// If the two answers differed, tenant A could learn which ids exist in other tenants by
			// sending If-None-Exist requests, without leaving any trace in those tenants.
			assertThat(statusForPidInOtherTenant).isEqualTo(statusForPidNoResourceHas);
		}

		@Test
		void testSearch_pidOfResourceInOtherTenant_findsNothing() {
			ResourceIdAndPid patientInTenantB = createPatientInTenantB();
			SearchParameterMap searchByPid = SearchParameterMap.newSynchronous(
					Constants.PARAM_PID, new TokenParam(Long.toString(patientInTenantB.pid())));

			List<String> foundInTenantA =
					toUnqualifiedVersionlessIdValues(myPatientDao.search(searchByPid, systemRequestFor(TENANT_A)));
			List<String> foundInTenantB =
					toUnqualifiedVersionlessIdValues(myPatientDao.search(searchByPid, systemRequestFor(TENANT_B)));

			assertThat(foundInTenantA).isEmpty();
			assertThat(foundInTenantB).containsExactly(patientInTenantB.id().getValue());
		}

		@Test
		void testConditionalUpdate_pidOfResourceInOwnTenant_updatesThatResource() {
			IIdType tenantAPatientId = createPatient(withTenant(TENANT_A), withFamily("StoredInTenantA"))
					.toUnqualifiedVersionless();
			Patient body = new Patient();
			body.addName().setFamily(FAMILY_SENT_BY_TENANT_A);

			myTenantClientInterceptor.setTenantId(TENANT_A);
			MethodOutcome outcome = myClient
					.update()
					.resource(body)
					.conditionalByUrl("Patient?_pid=" + tenantAPatientId.getIdPartAsLong())
					.execute();

			assertThat(outcome.getId().toUnqualifiedVersionless().getValue()).isEqualTo(tenantAPatientId.getValue());
			Patient stored =
					myClient.read().resource(Patient.class).withId(tenantAPatientId).execute();
			assertThat(stored.getIdElement().getVersionIdPart()).isEqualTo("2");
			assertThat(stored.getNameFirstRep().getFamily()).isEqualTo(FAMILY_SENT_BY_TENANT_A);
		}

		private int statusCodeOfRejectedConditionalCreate(long thePid) {
			Patient body = new Patient();
			body.addName().setFamily(FAMILY_SENT_BY_TENANT_A);
			try {
				myClient
						.create()
						.resource(body)
						.conditionalByUrl("Patient?_pid=" + thePid)
						.execute();
			} catch (BaseServerResponseException e) {
				return e.getStatusCode();
			}
			return fail("Conditional create with _pid=" + thePid + " should have been rejected");
		}

		private ResourceIdAndPid createPatientInTenantB() {
			IIdType id = createPatient(withTenant(TENANT_B), withFamily(FAMILY_STORED_IN_TENANT_B))
					.toUnqualifiedVersionless();
			return new ResourceIdAndPid(id, id.getIdPartAsLong());
		}

		private void assertPatientInTenantBIsUnchanged(ResourceIdAndPid thePatientInTenantB) {
			myTenantClientInterceptor.setTenantId(TENANT_B);
			Patient stored = myClient
					.read()
					.resource(Patient.class)
					.withId(thePatientInTenantB.id())
					.execute();

			assertThat(stored.getIdElement().getVersionIdPart()).isEqualTo("1");
			assertThat(stored.getNameFirstRep().getFamily()).isEqualTo(FAMILY_STORED_IN_TENANT_B);
		}

		private static SystemRequestDetails systemRequestFor(String theTenantName) {
			SystemRequestDetails requestDetails = new SystemRequestDetails();
			requestDetails.setTenantId(theTenantName);
			return requestDetails;
		}
	}

	/**
	 * The <code>$meta</code> operation at the type level and at the server level lists the tags, security labels and
	 * profiles in use. These tests require that the operation lists meta information stored in the partition of the
	 * request.
	 */
	// Created by Claude Fable 5.2
	@Nested
	class MetaOperationPartitionScope {

		private static final String TAG_SYSTEM = "http://example.com/tag";
		private static final String SECURITY_SYSTEM = "http://example.com/security";
		private static final String PROFILE_USED_IN_TENANT_A = "http://example.com/profile/used-in-tenant-a";
		private static final String PROFILE_USED_IN_TENANT_B = "http://example.com/profile/used-in-tenant-b";
		private static final int DEFAULT_PARTITION_ID = 99;

		@AfterEach
		void restoreDefaultPartitionId() {
			myPartitionSettings.setDefaultPartitionId(new PartitionSettings().getDefaultPartitionId());
		}

		@Test
		void testTypeLevelMeta_inTenant_returnsOnlyMetaInfoFromTenantPartition() {
			createPatient(
					withTenant(TENANT_A),
					withTag(TAG_SYSTEM, "tag-a"),
					withSecurity(SECURITY_SYSTEM, "security-a"),
					withProfile(PROFILE_USED_IN_TENANT_A));
			createPatient(
					withTenant(TENANT_B),
					withTag(TAG_SYSTEM, "tag-b"),
					withSecurity(SECURITY_SYSTEM, "security-b"),
					withProfile(PROFILE_USED_IN_TENANT_B));

			myTenantClientInterceptor.setTenantId(TENANT_A);
			Meta meta = myClient.meta().get(Meta.class).fromType("Patient").execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-a");
			assertThat(meta.getSecurity()).extracting(Coding::getCode).containsExactly("security-a");
			assertThat(meta.getProfile()).extracting(CanonicalType::getValue).containsExactly(PROFILE_USED_IN_TENANT_A);
		}

		@Test
		void testServerLevelMeta_inTenant_returnsOnlyMetaInfoFromTenantPartition() {
			createPatient(
					withTenant(TENANT_A),
					withTag(TAG_SYSTEM, "tag-a"),
					withSecurity(SECURITY_SYSTEM, "security-a"),
					withProfile(PROFILE_USED_IN_TENANT_A));
			createObservation(
					withTenant(TENANT_B),
					withTag(TAG_SYSTEM, "tag-b"),
					withSecurity(SECURITY_SYSTEM, "security-b"),
					withProfile(PROFILE_USED_IN_TENANT_B));

			myTenantClientInterceptor.setTenantId(TENANT_A);
			Meta meta = myClient.meta().get(Meta.class).fromServer().execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-a");
			assertThat(meta.getSecurity()).extracting(Coding::getCode).containsExactly("security-a");
			assertThat(meta.getProfile()).extracting(CanonicalType::getValue).containsExactly(PROFILE_USED_IN_TENANT_A);
		}

		@Test
		void testTypeLevelMeta_inDefaultPartition_returnsOnlyMetaInfoFromDefaultPartition() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromType("Patient").execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-default");
		}

		@Test
		void testServerLevelMeta_inDefaultPartition_returnsOnlyMetaInfoFromDefaultPartition() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createObservation(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromServer().execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-default");
		}

		@Test
		void testTypeLevelMeta_forAllPartitions_returnsMetaInfoFromEveryPartition() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createPatient(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromType("Patient").execute();

			assertThat(meta.getTag())
					.extracting(Coding::getCode)
					.containsExactlyInAnyOrder("tag-default", "tag-a", "tag-b");
		}

		@Test
		void testServerLevelMeta_forAllPartitions_returnsMetaInfoFromEveryPartition() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createObservation(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromServer().execute();

			assertThat(meta.getTag())
					.extracting(Coding::getCode)
					.containsExactlyInAnyOrder("tag-default", "tag-a", "tag-b");
		}

		@Test
		void testTypeLevelMeta_forDefaultAndTenantPartitions_returnsOnlyMetaInfoFromThosePartitions() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createPatient(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			// A tenant URL names one partition. A system request can name several, and here one of them is
			// the default partition, which has no id.
			SystemRequestDetails defaultAndTenantA = SystemRequestDetails.forRequestPartitionId(
					RequestPartitionId.fromPartitionIds(Arrays.asList(null, TENANT_A_ID)));
			Meta meta = myPatientDao.metaGetOperation(Meta.class, defaultAndTenantA);

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactlyInAnyOrder("tag-default", "tag-a");
		}

		@Test
		void testServerLevelMeta_forDefaultAndTenantPartitions_returnsOnlyMetaInfoFromThosePartitions() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createObservation(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			SystemRequestDetails defaultAndTenantA = SystemRequestDetails.forRequestPartitionId(
					RequestPartitionId.fromPartitionIds(Arrays.asList(null, TENANT_A_ID)));
			Meta meta = mySystemDao.metaGetOperation(defaultAndTenantA);

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactlyInAnyOrder("tag-default", "tag-a");
		}

		@Test
		void testTypeLevelMeta_forSeveralTenantPartitions_returnsOnlyMetaInfoFromThosePartitions() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createPatient(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));
			createPatient(withTenant(TENANT_C), withTag(TAG_SYSTEM, "tag-c"));

			SystemRequestDetails tenantsAAndB = SystemRequestDetails.forRequestPartitionId(
					RequestPartitionId.fromPartitionIds(TENANT_A_ID, TENANT_B_ID));
			Meta meta = myPatientDao.metaGetOperation(Meta.class, tenantsAAndB);

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactlyInAnyOrder("tag-a", "tag-b");
		}

		@Test
		void testServerLevelMeta_forSeveralTenantPartitions_returnsOnlyMetaInfoFromThosePartitions() {
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_A), withTag(TAG_SYSTEM, "tag-a"));
			createObservation(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));
			createObservation(withTenant(TENANT_C), withTag(TAG_SYSTEM, "tag-c"));

			SystemRequestDetails tenantsAAndB = SystemRequestDetails.forRequestPartitionId(
					RequestPartitionId.fromPartitionIds(TENANT_A_ID, TENANT_B_ID));
			Meta meta = mySystemDao.metaGetOperation(tenantsAAndB);

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactlyInAnyOrder("tag-a", "tag-b");
		}

		@Test
		void testTypeLevelMeta_inDefaultPartitionThatHasAnId_returnsOnlyMetaInfoFromDefaultPartition() {
			myPartitionSettings.setDefaultPartitionId(DEFAULT_PARTITION_ID);
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createPatient(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromType("Patient").execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-default");
		}

		@Test
		void testServerLevelMeta_inDefaultPartitionThatHasAnId_returnsOnlyMetaInfoFromDefaultPartition() {
			myPartitionSettings.setDefaultPartitionId(DEFAULT_PARTITION_ID);
			createPatient(withTenant(JpaConstants.DEFAULT_PARTITION_NAME), withTag(TAG_SYSTEM, "tag-default"));
			createObservation(withTenant(TENANT_B), withTag(TAG_SYSTEM, "tag-b"));

			myTenantClientInterceptor.setTenantId(JpaConstants.DEFAULT_PARTITION_NAME);
			Meta meta = myClient.meta().get(Meta.class).fromServer().execute();

			assertThat(meta.getTag()).extracting(Coding::getCode).containsExactly("tag-default");
		}

		@Test
		void testTypeLevelMeta_inTenant_selectsThePartitionOfTheRequest() {
			List<RequestPartitionId> selectedPartitions = new ArrayList<>();
			myInterceptorRegistry.registerAnonymousInterceptor(
					Pointcut.STORAGE_PARTITION_SELECTED,
					(thePointcut, theArgs) -> selectedPartitions.add(theArgs.get(RequestPartitionId.class)));

			myTenantClientInterceptor.setTenantId(TENANT_A);
			myClient.meta().get(Meta.class).fromType("Patient").execute();

			assertThat(selectedPartitions)
					.isNotEmpty()
					.allSatisfy(selected -> assertThat(selected.getPartitionIds()).containsExactly(TENANT_A_ID));
		}

		@Test
		void testServerLevelMeta_inTenant_selectsThePartitionOfTheRequest() {
			List<RequestPartitionId> selectedPartitions = new ArrayList<>();
			myInterceptorRegistry.registerAnonymousInterceptor(
					Pointcut.STORAGE_PARTITION_SELECTED,
					(thePointcut, theArgs) -> selectedPartitions.add(theArgs.get(RequestPartitionId.class)));

			myTenantClientInterceptor.setTenantId(TENANT_A);
			myClient.meta().get(Meta.class).fromServer().execute();

			assertThat(selectedPartitions)
					.isNotEmpty()
					.allSatisfy(selected -> assertThat(selected.getPartitionIds()).containsExactly(TENANT_A_ID));
		}
	}
}
