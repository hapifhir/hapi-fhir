package ca.uhn.fhir.jpa.interceptor;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.IAnonymousInterceptor;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.ReadPartitionIdRequestDetails;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.interceptor.model.TransactionResponseFinalizedDetails;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.model.DaoMethodOutcome;
import ca.uhn.fhir.jpa.cache.IResourceIdentifierCacheSvc;
import ca.uhn.fhir.jpa.dao.TestDaoSearch;
import ca.uhn.fhir.jpa.dao.TransactionPrePartitionResponse;
import ca.uhn.fhir.jpa.dao.TransactionUtil;
import ca.uhn.fhir.jpa.dao.tx.HapiTransactionService;
import ca.uhn.fhir.jpa.interceptor.PatientIdPartitionReferenceScenarios.ExpectedEntry;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.entity.ResourceSearchUrlEntity;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.provider.BaseResourceProviderR4Test;
import ca.uhn.fhir.jpa.searchparam.MatchUrlService;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.searchparam.extractor.ISearchParamExtractor;
import ca.uhn.fhir.jpa.util.SqlQuery;
import ca.uhn.fhir.mdm.api.IMdmSettings;
import ca.uhn.fhir.mdm.rules.config.MdmSettings;
import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.model.api.StorageResponseCodeEnum;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.PatchTypeEnum;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.bulk.BulkExportJobParameters;
import ca.uhn.fhir.rest.param.ReferenceOrListParam;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.MethodNotAllowedException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import ca.uhn.fhir.rest.server.provider.ProviderConstants;
import ca.uhn.fhir.storage.interceptor.AutoCreatePlaceholderReferenceEnabledByTypeInterceptor;
import ca.uhn.fhir.test.utilities.HttpTestResponse;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.BundleUtil;
import ca.uhn.fhir.util.FhirPatchBuilder;
import ca.uhn.fhir.util.FhirTerser;
import ca.uhn.fhir.util.HapiExtensions;
import ca.uhn.fhir.util.MultimapCollector;
import com.google.common.collect.ListMultimap;
import com.google.common.collect.Multimap;
import jakarta.annotation.Nonnull;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static ca.uhn.fhir.jpa.interceptor.PatientIdPartitionReferenceScenarios.inCompartmentOf;
import static ca.uhn.fhir.jpa.interceptor.PatientIdPartitionReferenceScenarios.inCompartmentOfOwnSubject;
import static ca.uhn.fhir.jpa.interceptor.PatientIdPartitionReferenceScenarios.inCompartmentOfSelf;
import static ca.uhn.fhir.jpa.interceptor.PatientIdPartitionReferenceScenarios.inSamePartitionAsEntry;
import static ca.uhn.fhir.storage.test.CircularQueueCaptureQueriesListenerAssertions.onAllThreads;
import static ca.uhn.fhir.storage.test.CircularQueueCaptureQueriesListenerAssertions.onCurrentThread;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@Import({PatientIdPartitionInterceptorR4Test.TestConfig.class, TestDaoSearch.Config.class})
@TestMethodOrder(MethodOrderer.MethodName.class)
public class PatientIdPartitionInterceptorR4Test extends BaseResourceProviderR4Test {
	// Captures the contents between parentheses in a "PARTITION_ID IN (...)" SQL clause
	private static final Pattern PARTITION_ID_IN_PATTERN = Pattern.compile("PARTITION_ID IN \\(([^)]+)\\)");
	public static final int ALTERNATE_DEFAULT_ID = -1;
	public static final int PATIENT_A_COMPARTMENT_ID = 65;

	@Autowired
	private HapiTransactionService myTransactionService;
	@Autowired
	private ISearchParamExtractor mySearchParamExtractor;
	@Autowired
	TestDaoSearch myTestDaoSearch;

	@Autowired
	private MatchUrlService myMatchUrlService;
	@Autowired
	private IResourceIdentifierCacheSvc myResourceIdentifierCacheSvc;
	@Autowired
	private PreResolveChainedSearchesInterceptor myPreResolveChainedSearchesInterceptor;

	private ForceOffsetSearchModeInterceptor myForceOffsetSearchModeInterceptor;
	private PatientIdPartitionInterceptor mySvc;

	@Override
	@BeforeEach
	public void before() throws Exception {
		super.before();
		myForceOffsetSearchModeInterceptor = new ForceOffsetSearchModeInterceptor();
		mySvc = new PatientIdPartitionInterceptor(getFhirContext(), mySearchParamExtractor, myPartitionSettings, myDaoRegistry, myTransactionBundleNormalizer);

		myInterceptorRegistry.registerInterceptor(mySvc);
		myInterceptorRegistry.registerInterceptor(myForceOffsetSearchModeInterceptor);

		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setUnnamedPartitionMode(true);
		myPartitionSettings.setDefaultPartitionId(ALTERNATE_DEFAULT_ID);

		initResourceTypeCacheFromConfig();
	}

	@Override
	@AfterEach
	public void after() throws Exception {
		super.after();
		myInterceptorRegistry.unregisterInterceptor(mySvc);
		myInterceptorRegistry.unregisterInterceptor(myForceOffsetSearchModeInterceptor);

		PartitionSettings defaultSettings = new PartitionSettings();
		myPartitionSettings.setPartitioningEnabled(defaultSettings.isPartitioningEnabled());
		myPartitionSettings.setUnnamedPartitionMode(defaultSettings.isUnnamedPartitionMode());
		myPartitionSettings.setDefaultPartitionId(defaultSettings.getDefaultPartitionId());
		myPartitionSettings.setAllowReferencesAcrossPartitions(defaultSettings.getAllowReferencesAcrossPartitions());
		myPartitionSettings.setAllPartitionSearchSupported(defaultSettings.isAllPartitionSearchSupported());

		myTransactionService.setTransactionPropagationWhenChangingPartitions(HapiTransactionService.DEFAULT_TRANSACTION_PROPAGATION_WHEN_CHANGING_PARTITIONS);

		JpaStorageSettings defaultStorageSettings = new JpaStorageSettings();
		myStorageSettings.setResourceServerIdStrategy(defaultStorageSettings.getResourceServerIdStrategy());
		myStorageSettings.setResourceClientIdStrategy(defaultStorageSettings.getResourceClientIdStrategy());
		myStorageSettings.setAutoVersionReferenceAtPaths(defaultStorageSettings.getAutoVersionReferenceAtPaths());
		myStorageSettings.setExpungeEnabled(defaultStorageSettings.isExpungeEnabled());
		myStorageSettings.setAllowMultipleDelete(defaultStorageSettings.isAllowMultipleDelete());
		myStorageSettings.setEnforceReferentialIntegrityOnWrite(
				defaultStorageSettings.isEnforceReferentialIntegrityOnWrite());
		myFhirContext.getParserOptions().setStripVersionsFromReferences(true);
	}

	@Test
	public void testDeleteResource_Patient_InTransaction_ById() {
		// Setup
		createPatientA();
		myMemoryCacheService.invalidateAllCaches();

		// Test
		myCaptureQueriesListener.clear();

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionDeleteEntry("Patient", "A");
		mySystemDao.transaction(newSrd(), bb.getBundleTyped());

		// Verify
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(true, true)).contains("rt1_0.PARTITION_ID='65'");
	}

	/**
	 * An Encounter is stored in its patient's partition.
	 * Its service provider Organization is stored in the default partition.
	 * A search that chains on the Organization's identifier must still find the Encounter.
	 * Registering {@link PreResolveChainedSearchesInterceptor} must not change the result.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withChainedIdentifierOfDefaultPartitionTarget_findsCompartmentResource(boolean thePreResolveChainedSearches) {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		if (thePreResolveChainedSearches) {
			registerInterceptor(myPreResolveChainedSearchesInterceptor);
		}
		createPatient(withId("A"), withActiveTrue());
		createOrganization(withId("ORG"), withIdentifier("http://org", "0"));
		createEncounter(withId("E"), withSubject("Patient/A"), withReference("serviceProvider", "Organization/ORG"));

		// Test
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Encounter.SP_PATIENT, new ReferenceParam("Patient/A"));
		map.add(Encounter.SP_SERVICE_PROVIDER, new ReferenceParam("identifier", "http://org|0"));
		IBundleProvider result = myEncounterDao.search(map, newSrd());

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Encounter/E");
	}

	/**
	 * Two member Observations share an identifier, one in Patient A's partition and one in Patient B's.
	 * Patient A's Observations reference both.
	 * A search in Patient A's partition that chains on the member identifier must find both.
	 * Registering {@link PreResolveChainedSearchesInterceptor} must not change the result.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withChainedIdentifierMatchingTargetsInSeveralPartitions_findsAll(boolean thePreResolveChainedSearches) {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		if (thePreResolveChainedSearches) {
			registerInterceptor(myPreResolveChainedSearchesInterceptor);
		}
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());
		createObservation(withId("MEMBER-A"), withSubject("Patient/A"), withIdentifier("http://member", "0"));
		createObservation(withId("MEMBER-B"), withSubject("Patient/B"), withIdentifier("http://member", "0"));
		createObservation(withId("O-A"), withSubject("Patient/A"), withReference("hasMember", "Observation/MEMBER-A"));
		createObservation(withId("O-B"), withSubject("Patient/A"), withReference("hasMember", "Observation/MEMBER-B"));

		// Test
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Observation.SP_PATIENT, new ReferenceParam("Patient/A"));
		map.add(Observation.SP_HAS_MEMBER, new ReferenceParam("identifier", "http://member|0"));
		IBundleProvider result = myObservationDao.search(map, newSrd());

		// Verify
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactlyInAnyOrder("Observation/O-A", "Observation/O-B");
	}

	/**
	 * Encounter.participant can target a Practitioner, stored in the default partition, or a RelatedPerson,
	 * stored in its patient's partition. An unqualified chain must search each target type in its own partition.
	 */
	@Test
	void testSearch_withUnqualifiedChainOverTargetsWithDifferentPolicies_findsBoth() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createPatient(withId("A"), withActiveTrue());
		createResource("Practitioner", withId("PRAC"), withIdentifier("http://participant", "0"));
		createResource("RelatedPerson", withId("REL"), withReference("patient", "Patient/A"), withIdentifier("http://participant", "0"));
		createEncounter(withId("E-PRAC"), withSubject("Patient/A"), t -> ((Encounter) t).addParticipant().setIndividual(new Reference("Practitioner/PRAC")));
		createEncounter(withId("E-REL"), withSubject("Patient/A"), t -> ((Encounter) t).addParticipant().setIndividual(new Reference("RelatedPerson/REL")));

		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Encounter.SP_PATIENT, new ReferenceParam("Patient/A"));
		map.add(Encounter.SP_PARTICIPANT, new ReferenceParam("identifier", "http://participant|0"));
		IBundleProvider result = myEncounterDao.search(map, newSrd());

		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactlyInAnyOrder("Encounter/E-PRAC", "Encounter/E-REL");
	}

	@Test
	public void testDeleteResource_InPatientCompartment() {
		// Setup
		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("O"), withSubject("Patient/A"));

		// Test
		myCaptureQueriesListener.clear();
		myObservationDao.delete(new IdType("Observation/O"), newSrd());
		myCaptureQueriesListener.logSelectQueries();

		// Verify
		assertGone("Observation/O");
	}

	@Test
	public void testDeleteResource_NotInPatientCompartment() {
		createOrganization(withId("O"), withName("Org O"));

		// Test
		myCaptureQueriesListener.clear();
		myOrganizationDao.delete(new IdType("Organization/O"), newSrd());
		myCaptureQueriesListener.logSelectQueries();

		// Verify
		assertGone("Organization/O");
	}

	@Test
	void testCreateProvenance_InPatientCompartmentThroughSecondTargetReference() {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createResource("Bundle", withId("B"), withResourcePrimitiveAttribute("type", "collection"));
		createPatient(withId("A"), withActiveTrue());

		// Test
		Provenance provenance = new Provenance();
		provenance.addTarget().setReference("Bundle/B");
		provenance.addTarget().setReference("Patient/A");
		IIdType provenanceId = myProvenanceDao.create(provenance, newSrd()).getId();

		// Verify
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, provenanceId);
	}

	@Test
	void testCreateProvenance_InMultiplePatientCompartments() {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());

		// Test
		Provenance provenance = new Provenance();
		provenance.addTarget().setReference("Patient/A");
		provenance.addTarget().setReference("Patient/B");
		IIdType provenanceId = myProvenanceDao.create(provenance, newSrd()).getId();

		// Verify - default policy for Provenance is NON_UNIQUE_COMPARTMENT_IN_DEFAULT,
		// so multi-patient Provenance goes to default partition
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, provenanceId);
	}

	@Test
	void testCreateProvenance_NoPatientCompartment() {
		// Setup
		createResource("Organization", withId("O"), withName("Test Org"));

		// Test
		Provenance provenance = new Provenance();
		provenance.addTarget().setReference("Organization/O");
		IIdType provenanceId = myProvenanceDao.create(provenance, newSrd()).getId();

		// Verify - Provenance with no Patient targets goes to default partition
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, provenanceId);
	}

	@ParameterizedTest
	@CsvSource({"MANDATORY_SINGLE_COMPARTMENT", "OPTIONAL_SINGLE_COMPARTMENT", "NON_UNIQUE_COMPARTMENT_IN_DEFAULT"})
	void testCreateProvenance_InMultiplePatientCompartments_withCompartmentExtension(String thePolicy) {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		mySvc.setResourceTypePolicies(Map.of("Provenance", ResourceCompartmentStoragePolicy.parse(thePolicy)));
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());

		// Test
		Provenance provenance = new Provenance();
		provenance.addTarget().setReference("Patient/A");
		provenance.addTarget().setReference("Patient/B");
		provenance.addExtension()
			.setUrl("http://hapifhir.io/fhir/StructureDefinition/patient-compartment")
			.setValue(new StringType("Patient/A"));
		IIdType provenanceId = myProvenanceDao.create(provenance, newSrd()).getId();

		// Verify
		int patientBPartitionId = PatientIdPartitionInterceptor.defaultPartitionAlgorithm("B");
		assertThat(patientBPartitionId).isNotEqualTo(PATIENT_A_COMPARTMENT_ID);
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, provenanceId);
	}

	@Test
	public void testCreatePatient_ClientAssignedId() {
		createPatientA();

		runInTransaction(() -> {
			ResourceTable pt = myResourceTableDao.findAll().iterator().next();
			assertEquals("A", pt.getIdDt().getIdPart());
			assertEquals(65, pt.getPartitionId().getPartitionId());
		});
	}

	/**
	 * This is an edge case where a client assigned ID has a Java hashCode equal to Integer.MIN_VALUE.
	 */
	@Test
	public void testCreatePatient_polygenelubricants() {
		Patient patient = new Patient();
		patient.setId("Patient/polygenelubricants");
		patient.setActive(true);
		DaoMethodOutcome update = myPatientDao.update(patient);

		runInTransaction(() -> {
			ResourceTable pt = myResourceTableDao.findAll().iterator().next();
			assertEquals("polygenelubricants", pt.getIdDt().getIdPart());
			assertEquals(8648, pt.getPartitionId().getPartitionId());
		});
	}

	@Test
	public void testCreatePatient_NonClientAssignedId() {
		Patient patient = new Patient();
		patient.setActive(true);
		try {
			myPatientDao.create(patient);
			fail();
		} catch (MethodNotAllowedException e) {
			assertEquals(Msg.code(1321) + "Patient resource IDs must be client-assigned in patient compartment mode, or server id strategy must be UUID", e.getMessage());
		}
	}

	@Test
	public void testCreateObservation_ValidMembershipInCompartment() {
		createPatientA();

		Observation obs = new Observation();
		obs.getSubject().setReference("Patient/A");
		Long id = myObservationDao.create(obs).getId().getIdPartAsLong();

		runInTransaction(() -> {
			ResourceTable observation = myResourceTableDao.findById(id).orElseThrow(() -> new IllegalArgumentException());
			assertEquals("Observation", observation.getResourceType());
			assertEquals(65, observation.getPartitionId().getPartitionId());
		});
	}

	/**
	 * Encounter.subject has a FHIRPath expression with a resolve() on it
	 */
	@Test
	public void testCreateEncounter_ValidMembershipInCompartment() {
		createPatientA();

		Encounter encounter = new Encounter();
		encounter.getSubject().setReference("Patient/A");
		Long id = myEncounterDao.create(encounter).getId().getIdPartAsLong();

		runInTransaction(() -> {
			ResourceTable observation = myResourceTableDao.findById(id).orElseThrow(() -> new IllegalArgumentException());
			assertEquals("Encounter", observation.getResourceType());
			assertEquals(65, observation.getPartitionId().getPartitionId());
		});
	}

	/**
	 * SMILE-11985
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testCreateEob_AutoPlaceholderCreationOfOtherResourceInCompartment(boolean theRegisterOtherInterceptor) {
		// Setup
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		if (theRegisterOtherInterceptor) {
			AutoCreatePlaceholderReferenceEnabledByTypeInterceptor interceptor = new AutoCreatePlaceholderReferenceEnabledByTypeInterceptor("Patient", "Coverage");
			registerInterceptor(interceptor);
		}

		// Test
		ExplanationOfBenefit request = new ExplanationOfBenefit();
		request.setId("A");
		request.setPatient(new Reference("Patient/PAT1"));
		request.addInsurance().setCoverage(new Reference("Coverage/COV1"));

		myExplanationOfBenefitDao.update(request, newSrd());

		 // Verify
		Coverage actualCoverage = myCoverageDao.read(new IdType("Coverage/COV1"), newSrd());
		List<IIdType> compartmentOwners = myFhirContext.newTerser().getCompartmentOwnersForResource("Patient", actualCoverage, Set.of());
		assertThat(compartmentOwners).containsExactly(new IdType("Patient/PAT1"));
	}

	/**
	 * Type is not in the patient compartment
	 */
	@Test
	public void testCreateOrganization_ValidMembershipInCompartment() {
		Organization org = new Organization();
		org.setName("Foo");
		Long id = myOrganizationDao.create(org, mySrd).getId().getIdPartAsLong();

		runInTransaction(() -> {
			ResourceTable observation = myResourceTableDao.findById(id).orElseThrow(() -> new IllegalArgumentException());
			assertEquals("Organization", observation.getResourceType());
			assertEquals(ALTERNATE_DEFAULT_ID, observation.getPartitionId().getPartitionId().intValue());
		});
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testPatch(boolean theById) {
		createPatientA();

		Observation obs = new Observation();
		obs.setId("B");
		obs.getSubject().setReference("Patient/A");
		IIdType obsId = myObservationDao.update(obs).getId().toUnqualifiedVersionless();

		// Test
		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.insert()
			.path("Observation.identifier")
			.index(0)
			.value(new Identifier().setSystem("http://foo").setValue("123"));
		if (theById) {
			myObservationDao.patch(obsId, null, PatchTypeEnum.FHIR_PATCH_JSON, myFhirContext.newJsonParser().encodeResourceToString(patchBuilder.build()), patchBuilder.build(), newSrd());
		} else {
			myObservationDao.patch(null, "Observation?subject=Patient/A", PatchTypeEnum.FHIR_PATCH_JSON, myFhirContext.newJsonParser().encodeResourceToString(patchBuilder.build()), patchBuilder.build(), newSrd());
		}

		// Verify
		Observation actual = myObservationDao.read(obsId, mySrd);
		assertEquals("123", actual.getIdentifier().get(0).getValue());
	}


	@Test
	public void testCreateGroupWithNoPatientReferenceValueIsInTheDefaultPartition() {
		//Given: A Group resource with no members
		Group group = new Group();
		group.setActual(false);

		Long id = myGroupDao.create(group, mySrd).getId().getIdPartAsLong();
		//Verify: Group is successfully created and put in the default partition
		runInTransaction(() -> {
			ResourceTable table = myResourceTableDao.findById(id).orElseThrow(() -> new IllegalArgumentException());
			assertEquals("Group", table.getResourceType());
			assertEquals(ALTERNATE_DEFAULT_ID, table.getPartitionId().getPartitionId().intValue());
		});
	}

	@Test
	public void testReadPatient_Good() {
		createPatientA();

		myCaptureQueriesListener.clear();
		Patient patient = myPatientDao.read(new IdType("Patient/A"), mySrd);
		assertTrue(patient.getActive());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("rt1_0.PARTITION_ID=?");
	}

	@Test
	public void testReadObservation_Good() {
		createPatientA();

		Observation obs = new Observation();
		obs.getSubject().setReference("Patient/A");
		Long id = myObservationDao.create(obs).getId().getIdPartAsLong();

		try {
			myObservationDao.read(new IdType("Observation/" + id), mySrd);
		} catch (MethodNotAllowedException e) {
			assertEquals("This server is not able to handle this request of type READ", e.getMessage());
		}
	}

	@Test
	public void testReadPatientHistory_Good() {
		Patient patientA = createPatientA();
		patientA.setGender(Enumerations.AdministrativeGender.MALE);
		myPatientDao.update(patientA, newSrd());


		IdType patientVersionOne = new IdType("Patient", "A", "1");
		myCaptureQueriesListener.clear();
		Patient patient = myPatientDao.read(patientVersionOne);
		assertEquals("1", patient.getIdElement().getVersionIdPart());

		assertThat(myCaptureQueriesListener).has(
			onCurrentThread()
				.selectCount(1)
				.commitCount(1)
				.noOtherCounts()
				.selectSqlAtIndex(0).contains("PARTITION_ID='65'")
		);
	}

	@SuppressWarnings("GrazieInspection")
	@ParameterizedTest
	@CsvSource(textBlock =
		//  Policy                            | Part 1: Create                       | Part 2: Search
		//                                    | DocRefWithPatient | DocRefNoPatient  | IncludePatientIdInSearch | ExpectedSearchPartition
		//                                    | Expected Part ID  | Expected Part ID |                          |
		"""
			ALWAYS_USE_DEFAULT_PARTITION      , -1                , -1               , false                    , -1
			OPTIONAL_SINGLE_COMPARTMENT       , 65                , -1               , false                    , ALL
			MANDATORY_SINGLE_COMPARTMENT      , 65                , FAIL             , false                    , ALL
			ALWAYS_USE_PARTITION_ID/5         , 5                 , 5                , false                    , 5
			ALWAYS_USE_DEFAULT_PARTITION      , -1                , -1               , true                     , -1
			OPTIONAL_SINGLE_COMPARTMENT       , 65                , -1               , true                     , 65
			MANDATORY_SINGLE_COMPARTMENT      , 65                , FAIL             , true                     , 65
			ALWAYS_USE_PARTITION_ID/5         , 5                 , 5                , true                     , 5
			NON_UNIQUE_COMPARTMENT_IN_DEFAULT , 65                , -1               , false                    , ALL
			NON_UNIQUE_COMPARTMENT_IN_DEFAULT , 65                , -1               , true                     , '65,-1'
			""")
	void testResourceTypePolicies_PatientCompartmentResource(String thePolicyString, int thePatientSpecificDocRefCompartmentId, String theDocRefNoPatientCompartmentString, boolean theIncludePatientIdInSearch, String theExpectedSearchPartitionString) {
		/*
		 * Part 1: Create DocumentReference resource
		 */

		// Setup
		ResourceCompartmentStoragePolicy policy = ResourceCompartmentStoragePolicy.parse(thePolicyString);

		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		mySvc.setResourceTypePolicies(Map.of("DocumentReference", policy));
		createPatient(withId("A"), withActiveTrue());

		// Test

		// Create a DocRef in the patient compartment
		DocumentReference docRef = new DocumentReference();
		docRef.setSubject(new Reference("Patient/A"));
		docRef.getContentFirstRep().getAttachment().setContentType("text/plain");
		IIdType ptCompartmentDocRefId = myDocumentReferenceDao.create(docRef, newSrd()).getId().toUnqualifiedVersionless();
		assertResourceIsInPartition(thePatientSpecificDocRefCompartmentId, ptCompartmentDocRefId);

		// Create a DocRef NOT in the patient compartment
		DocumentReference nonCompartmentDocRef = new DocumentReference();
		nonCompartmentDocRef.getContentFirstRep().getAttachment().setContentType("text/plain");
		IIdType nonCompartmentDocRefId;
		if (theDocRefNoPatientCompartmentString.equals("FAIL")) {
			assertThatThrownBy(() -> myDocumentReferenceDao.create(nonCompartmentDocRef, newSrd()))
				.isInstanceOf(MethodNotAllowedException.class)
				.hasMessageContaining("Resource of type DocumentReference has no values placing it in the Patient compartment");
			nonCompartmentDocRefId = null;
		} else {
			nonCompartmentDocRefId = myDocumentReferenceDao.create(nonCompartmentDocRef, newSrd()).getId().toUnqualifiedVersionless();
			int partition = Integer.parseInt(theDocRefNoPatientCompartmentString);
			assertResourceIsInPartition(partition, nonCompartmentDocRefId);
		}
		logAllResources();

		/*
		 * Part 2: Perform a Search for DOcumentReference Resources
		 */

		// Test: Search for DocRefs with no parameters
		SearchParameterMap paramMap = SearchParameterMap.newSynchronous();
		if (theIncludePatientIdInSearch) {
			paramMap.add(DocumentReference.SP_PATIENT, new ReferenceParam("Patient/A"));
		}
		myCaptureQueriesListener.clear();
		IBundleProvider outcome = myDocumentReferenceDao.search(paramMap, newSrd());
		myCaptureQueriesListener.logSelectQueries();

		// Verify: All compartments searched
		SqlQuery searchQuery = myCaptureQueriesListener.getSelectQueriesForCurrentThread().get(0);
		if (theExpectedSearchPartitionString.equals("ALL")) {
			assertTrue(searchQuery.getRequestPartitionId().isAllPartitions());
			assertThat(searchQuery.getSql(true, true)).doesNotContain("PARTITION_ID =");
			assertThat(searchQuery.getSql(true, true)).doesNotContain("PARTITION_ID IN");
		} else if (theExpectedSearchPartitionString.contains(",")) {
			// Multiple expected partitions — verify PARTITION_ID IN (...) clause
			List<Integer> expectedPartitions = Arrays.stream(theExpectedSearchPartitionString.split(","))
				.map(String::trim)
				.map(Integer::parseInt)
				.toList();
			assertThat(searchQuery.getRequestPartitionId().getPartitionIds()).containsExactlyInAnyOrderElementsOf(expectedPartitions);
			assertThat(parseMultiplePartitionIdsFromSqlInClause(searchQuery.getSql(true, true))).containsExactlyInAnyOrderElementsOf(expectedPartitions);
		} else {
			// Single expected partition — verify PARTITION_ID = ... clause
			int partition = Integer.parseInt(theExpectedSearchPartitionString);
			assertThat(searchQuery.getRequestPartitionId().getPartitionIds()).containsExactly(partition);
			assertThat(searchQuery.getSql(true, true)).containsAnyOf(
				"PARTITION_ID = '" + partition + "'",
				"PARTITION_ID='" + partition + "'"
			);
		}

		// Verify: Both DocRefs should be found
		if (nonCompartmentDocRefId != null && !theIncludePatientIdInSearch) {
			assertThat(toUnqualifiedVersionlessIdValues(outcome)).containsExactlyInAnyOrder(ptCompartmentDocRefId.getValue(), nonCompartmentDocRefId.getValue());
		} else {
			assertThat(toUnqualifiedVersionlessIdValues(outcome)).containsExactlyInAnyOrder(ptCompartmentDocRefId.getValue());
		}
	}

	@Test
	public void testSearchPatient_Good() {
		createPatientA();

		myCaptureQueriesListener.clear();
		IBundleProvider outcome = myPatientDao.search(SearchParameterMap.newSynchronous("_id", new TokenParam("A")), mySrd);
		assertEquals(1, outcome.size());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("PARTITION_ID = ?");
	}

	@Test
	public void testSearchObservation_Good() {
		createPatientA();
		createObservationB();

		myCaptureQueriesListener.clear();
		IBundleProvider outcome = myObservationDao.search(SearchParameterMap.newSynchronous("subject", new ReferenceParam("Patient/A")), mySrd);
		assertEquals(1, outcome.size());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("SELECT t0.PARTITION_ID,t0.SRC_RESOURCE_ID FROM HFJ_RES_LINK t0 WHERE ((t0.PARTITION_ID = ?)");

		// Typed
		myCaptureQueriesListener.clear();
		ReferenceParam referenceParam = new ReferenceParam();
		referenceParam.setValueAsQueryToken(myFhirContext, "subject", ":Patient", "A");
		outcome = myObservationDao.search(SearchParameterMap.newSynchronous("subject", referenceParam), mySrd);
		assertEquals(1, outcome.size());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("SELECT t0.PARTITION_ID,t0.SRC_RESOURCE_ID FROM HFJ_RES_LINK t0 WHERE ((t0.PARTITION_ID = ?)");

		// superset parameter
		myCaptureQueriesListener.clear();
		outcome = myObservationDao.search(SearchParameterMap.newSynchronous("patient", new ReferenceParam("Patient/A")), mySrd);
		assertEquals(1, outcome.size());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("SELECT t0.PARTITION_ID,t0.SRC_RESOURCE_ID FROM HFJ_RES_LINK t0 WHERE ((t0.PARTITION_ID = ?)");

	}

	@Test
	public void testSearchObservation_NoCompartmentMembership() {
		createPatientA();
		createObservationB();

		myCaptureQueriesListener.clear();
		myObservationDao.search(SearchParameterMap.newSynchronous(), mySrd);
		myCaptureQueriesListener.logSelectQueries();
		assertEquals("SELECT t0.PARTITION_ID,t0.RES_ID FROM HFJ_RESOURCE t0 WHERE ((t0.RES_TYPE = 'Observation') AND (t0.RES_DELETED_AT IS NULL)) fetch first '10000' rows only", myCaptureQueriesListener.getSelectQueries().get(0).getSql(true, false));
	}

	@Test
	void testSearchObservation_mixedCompartmentParam_findsAll() {
	    // given
		mySvc.setResourceTypePolicies(Map.of(
			"Observation",
			ResourceCompartmentStoragePolicy.optionalSingleCompartment()
		));
		createPatientA();
		IIdType patAObsId = createObservation(withSubject("Patient/A"), withStatus("final"), withIdentifier("http://example.com", "patObsIdentifier"));
		IIdType g1 = createGroup(withId("G1"));
		IIdType g1ObsId = createObservation(withSubject(g1), withStatus("final"), withIdentifier("http://example.com", "groupObsIdentifier"));

		myTestDaoSearch.assertSearchFinds("find both cross partition", "Observation?status=final", patAObsId, g1ObsId);
		myTestDaoSearch.assertSearchFinds("find only patient Obs", "Observation?status=final&subject=Patient/A", patAObsId);
		myTestDaoSearch.assertSearchFinds("find only group Obs", "Observation?status=final&subject=Group/G1", g1ObsId);
		myTestDaoSearch.assertSearchFinds("find by identifier for patient observation", "Observation?identifier=patObsIdentifier", patAObsId);
		myTestDaoSearch.assertSearchFinds("find by identifier for group observation", "Observation?identifier=groupObsIdentifier", g1ObsId);
	}

	@Test
	public void testSearchWithChainedNonCompartmentResources() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		createPatient(withId("A"), withActiveTrue());
		IIdType orgId = createOrganization(withId("org1"), withName("orgName"), withActiveTrue());
		IIdType encounterId = createEncounter(withSubject("Patient/A"), withReference("serviceProvider", orgId));

		myTestDaoSearch.assertSearchFinds("find Encounter", "Encounter?service-provider.name=orgName&service-provider.active=true", encounterId);
	}

	@Test
	public void testSearchWithChainedAndResolvedReference() {
		createPatient(withId("A"), withActiveTrue());
		IIdType patAObsId = createObservation(withSubject("Patient/A"), withStatus("final"));

		myTestDaoSearch.assertSearchFinds("find patient Observation", "Observation?subject=Patient/A&subject.active=true", patAObsId);
		myTestDaoSearch.assertSearchNotFound("find patient Observation", "Observation?subject=Patient/A&subject.active=false", patAObsId);
		myTestDaoSearch.assertSearchFinds("find patient Observation", "Observation?subject.active=true&subject=Patient/A", patAObsId);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testSearchChainedValue_noResolvedReference(boolean theSupportsAllPartitionSearch) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);

		createPatientA(); // Patient/A has no identifier, so the chained identifier below matches nothing
		createObservationB();

		SearchParameterMap map = SearchParameterMap.newSynchronous()
				.add("subject", new ReferenceParam("identifier", "http://foo|123"));

		if (theSupportsAllPartitionSearch) {
			// Can fan out: the search runs across all partitions, matches no Patient, and returns an empty bundle.
			IBundleProvider outcome = myObservationDao.search(map, mySrd);
			assertEquals(0, outcome.size());
		} else {
			// Cannot fan out: the unresolved chained parameter is rejected up front, before any search runs.
			MethodNotAllowedException e =
					assertThrows(MethodNotAllowedException.class, () -> myObservationDao.search(map, mySrd));
			assertEquals(
					"HAPI-2928: Could not resolve chained parameter(s) [identifier] on parameter subject. Consider adding a direct Patient reference to your search (?subject=Patient/abc&subject.identifier=...)",
					e.getMessage());
		}
	}

	@Test
	void testSearchChainedValue_resolvedByIdentifier_searchesAllPartitionsAndFinds() {
		// Default all-partition search (isAllPartitionSearchSupported() == true): a chained
		// subject.identifier with no direct reference searches all partitions and resolves to the
		// matching Patient's Observation.
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());
		IIdType obsId = createObservation(withSubject("Patient/A"), withStatus("final"));

		myTestDaoSearch.assertSearchFinds(
				"find Observation by patient identifier chain",
				"Observation?subject.identifier=http://acme.org/mrn|PT00062",
				obsId);
	}

	@Test
	public void testSearchObservation_ChainedSubjectParameterNoDirectReference() {
		createPatientA();
		createObservationB();

		// Multiple ANDs
		assertThatThrownBy(() -> myObservationDao.search(SearchParameterMap
				.newSynchronous()
				.add("performer", new ReferenceParam("identifier", "http://patient|1")), mySrd))
			.isInstanceOf(MethodNotAllowedException.class)
			.hasMessageContaining(Msg.code(1323) + "The parameter performer.identifier is not supported in patient compartment mode");
	}

	@Test
	public void testSearchObservation_MultipleCompartmentMembership() {
		createPatientA();
		createPatient(withId("B"), withActiveTrue());
		createObservationB();

		// Multiple ANDs
		try {
			myObservationDao.search(SearchParameterMap.newSynchronous()
					.add("subject", new ReferenceParam("Patient/A"))
					.add("subject", new ReferenceParam("Patient/B"))
				, mySrd);
//			fail();
		} catch (MethodNotAllowedException e) {
			assertEquals(Msg.code(1324) + "Multiple values for parameter subject is not supported in patient compartment mode", e.getMessage());
		}

		// Multiple ORs
		try {
			myObservationDao.search(SearchParameterMap.newSynchronous()
				.add(
					"subject", new ReferenceOrListParam().add(new ReferenceParam("Patient/A")).add(new ReferenceParam("Patient/B"))
				), mySrd);
//			fail();
		} catch (MethodNotAllowedException e) {
			assertEquals(Msg.code(1324) + "Multiple values for parameter subject is not supported in patient compartment mode", e.getMessage());
		}
	}

	@Test
	void testTransaction_ObservationInMultipleCompartments_throws() {
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());

		Observation obs = new Observation();
		obs.getSubject().setReference("Patient/A");
		obs.addPerformer().setReference("Patient/B");

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(obs);

		assertThatThrownBy(() -> mySystemDao.transaction(newSrd(), bb.getBundleTyped()))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining(Msg.code(1324));
	}

	@Test
	public void testSearchObservation_allowsMdmQualifier() {
		try {
			myObservationDao.search(SearchParameterMap.newSynchronous().add("subject", new ReferenceParam("Patient/ABC").setMdmExpand(true)), mySrd);
		} catch (MethodNotAllowedException e) {
			fail("Searching with :mdm qualifier is allowed and should not trow an exception");
		}
	}

	/**
	 * Type is not in the patient compartment
	 */
	@Test
	public void testSearchOrganization_Good() {
		createOrganizationC();

		myCaptureQueriesListener.clear();
		IBundleProvider outcome = myOrganizationDao.search(SearchParameterMap.newSynchronous(), mySrd);
		assertEquals(1, outcome.size());
		myCaptureQueriesListener.logSelectQueries();
		assertThat(myCaptureQueriesListener.getSelectQueries()).hasSize(2);
		assertThat(myCaptureQueriesListener.getSelectQueries().get(0).getSql(false, false)).contains("t0.PARTITION_ID = ?");
	}

	@Test
	public void testSearch_MultipleCompartments() {
		// Setup

		createPatient(withId("PAT-0"), withIdentifier("http://patient", "0"));
		createEncounter(withId("ENC-0"), withSubject("Patient/PAT-0"));

		createPatient(withId("PAT-1"), withIdentifier("http://patient", "1"));
		createEncounter(withId("ENC-1"), withSubject("Patient/PAT-1"));

		createPatient(withId("PAT-2"), withIdentifier("http://patient", "2"));
		createEncounter(withId("ENC-2"), withSubject("Patient/PAT-2"));

		// Test

		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(Encounter.SP_PATIENT, new ReferenceOrListParam("Patient/PAT-0", "Patient/PAT-1"));
		myCaptureQueriesListener.clear();
		IBundleProvider actual = myEncounterDao.search(map, newSrd());
		myCaptureQueriesListener.logSelectQueries();

		// Verify

		SqlQuery searchQuery = myCaptureQueriesListener.getSelectQueries().get(1);
		assertThat(searchQuery.getRequestPartitionId().getPartitionIds()).contains(262, 263);
		assertThat(searchQuery.getSql(true, true)).contains("PARTITION_ID IN ('262', '263')");

		List<String> actualIds = toUnqualifiedVersionlessIdValues(actual);
		assertThat(actualIds).containsExactlyInAnyOrder(
			"Encounter/ENC-0",
			"Encounter/ENC-1"
		);
	}


	@Test
	public void testHistory_Instance() {
		Organization org = createOrganizationC();
		org.setName("name 2");

		logAllResources();

		myOrganizationDao.update(org, newSrd());

		myCaptureQueriesListener.clear();
		IBundleProvider outcome = myOrganizationDao.history(new IdType("Organization/C"), null, null, null, mySrd);
		assertEquals(2, outcome.size());
		assertThat(myCaptureQueriesListener).has(
			onAllThreads()
				.selectCount(1)
				.commitCount(2)
				.noOtherCounts()
				.selectSqlAtIndex(0).contains("PARTITION_ID='-1'")
		);
	}

	@Test
	public void testTransactionWithPlaceholderReferencesToNormallyUpdatedResource() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

		String patientFullUrl = "urn:uuid:123-456-789";

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(
			buildPatient(withId("A"), withActiveTrue()),
			"Patient/A",
			patientFullUrl
		);
		bb.addTransactionCreateEntry(
			buildEncounter(withSubject(patientFullUrl), withStatus("cancelled"))
		);
		Bundle request = bb.getBundleTyped();

		Bundle result = mySystemDao.transaction(mySrd, request);
		TransactionUtil.TransactionResponse parsedResult = TransactionUtil.parseTransactionResponse(myFhirContext, request, result);
		assertEquals(2, parsedResult.getStorageOutcomes().size());
		assertEquals("Patient/A/_history/1", parsedResult.getStorageOutcomes().get(0).getTargetId().getValue());
		assertThat(parsedResult.getStorageOutcomes().get(1).getTargetId().getValue()).matches("Encounter/.*/_history/1");

		Encounter actual = myEncounterDao.read(new IdType(parsedResult.getStorageOutcomes().get(1).getTargetId().getValue()), mySrd);
		assertEquals("Patient/A", actual.getSubject().getReference());
	}

	@Test
	public void testTransaction_NoRequestDetails() throws IOException {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		Bundle input = loadResourceFromClasspath(Bundle.class, "/r4/load_bundle.json");

		// Maybe in the future we'll make request details mandatory and if that
		// causes this to fail that's ok
		Bundle outcome = mySystemDao.transaction(null, input);

		ListMultimap<String, String> resourceIds = outcome
			.getEntry()
			.stream()
			.collect(MultimapCollector.toMultimap(t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getResourceType(), t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getValue()));

		logAllResources();
		Multimap<String, Integer> resourcesByType = runInTransaction(() -> {
			return myResourceTableDao.findAll().stream().collect(MultimapCollector.toMultimap(t -> t.getResourceType(), t -> t.getPartitionId().getPartitionId()));
		});

		assertThat(resourcesByType.get("Patient")).containsExactly(4267);
		assertThat(resourcesByType.get("ExplanationOfBenefit")).containsExactly(4267);
		assertThat(resourcesByType.get("Coverage")).containsExactly(4267);
		assertThat(resourcesByType.get("Organization")).containsExactly(-1, -1);
		assertThat(resourcesByType.get("Practitioner")).containsExactly(-1, -1, -1);
	}

	@Test
	public void testTransaction_SystemRequestDetails() throws IOException {
		Bundle input = loadResourceFromClasspath(Bundle.class, "/r4/load_bundle.json");
		myCaptureQueriesListener.clear();
		Bundle outcome = mySystemDao.transaction(new SystemRequestDetails(), input);
		myCaptureQueriesListener.logSelectQueries();
		List<String> selectQueryStrings = myCaptureQueriesListener
			.getSelectQueries()
			.stream()
			.map(t -> t.getSql(false, false).toUpperCase(Locale.US))
			.filter(t -> !t.contains("FROM HFJ_TAG_DEF"))
			.collect(Collectors.toList());
		for (String next : selectQueryStrings) {
			assertThat(next).satisfiesAnyOf(s -> assertThat(s).contains("PARTITION_ID ="),
				s -> assertThat(s).contains("PARTITION_ID IN"));
		}

		ListMultimap<String, String> resourceIds = outcome
			.getEntry()
			.stream()
			.collect(MultimapCollector.toMultimap(t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getResourceType(), t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getValue()));

		String patientId = resourceIds.get("Patient").get(0);

		logAllResources();
		Multimap<String, Integer> resourcesByType = runInTransaction(() -> {
			return myResourceTableDao.findAll().stream().collect(MultimapCollector.toMultimap(t -> t.getResourceType(), t -> t.getPartitionId().getPartitionId()));
		});

		assertThat(resourcesByType.get("Patient")).containsExactly(4267);
		assertThat(resourcesByType.get("ExplanationOfBenefit")).containsExactly(4267);
		assertThat(resourcesByType.get("Coverage")).containsExactly(4267);
		assertThat(resourcesByType.get("Organization")).containsExactly(-1, -1);
		assertThat(resourcesByType.get("Practitioner")).containsExactly(-1, -1, -1);

		// Try Searching
		SearchParameterMap map = new SearchParameterMap();
		map.add(ExplanationOfBenefit.SP_PATIENT, new ReferenceParam(patientId));
		map.addInclude(new Include("*"));
		myCaptureQueriesListener.clear();
		IBundleProvider result = myExplanationOfBenefitDao.search(map);
		List<String> resultIds = toUnqualifiedVersionlessIdValues(result);
		assertThat(resultIds).as(resultIds.toString()).containsExactlyInAnyOrder(resourceIds.get("Coverage").get(0), resourceIds.get("Organization").get(0), resourceIds.get("ExplanationOfBenefit").get(0), resourceIds.get("Patient").get(0), resourceIds.get("Practitioner").get(0), resourceIds.get("Practitioner").get(1), resourceIds.get("Practitioner").get(2));

		myCaptureQueriesListener.logSelectQueries();

		List<SqlQuery> selectQueries = myCaptureQueriesListener.getSelectQueries();
		assertThat(selectQueries.get(0).getSql(true, false).toUpperCase(Locale.US)).matches("SELECT.*FROM HFJ_RES_LINK.*WHERE.*PARTITION_ID = '4267'.*");

	}

	@Test
	public void testTransaction_ConditionallyCreatedPatientAndConditionallyCreatedObservation() {

		BundleBuilder tx = new BundleBuilder(myFhirContext);

		Patient p = new Patient();
		p.setId(IdType.newRandomUuid());
		p.addIdentifier().setSystem("http://ids").setValue("A");
		tx.addTransactionCreateEntry(p).conditional("Patient?identifier=http://ids|A");

		Observation o = new Observation();
		o.addIdentifier().setSystem("http://ids").setValue("B");
		o.setSubject(new Reference(p.getId()));
		tx.addTransactionCreateEntry(o).conditional("Observation?identifier=http://ids|B");

		try {
			mySystemDao.transaction(mySrd, (Bundle) tx.getBundle());
			fail();
		} catch (MethodNotAllowedException e) {
			assertEquals("HAPI-1321: Patient resource IDs must be client-assigned in patient compartment mode, or server id strategy must be UUID", e.getMessage());
		}
	}


	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testTransaction_CreateObservationWithPatientInlineMatchUrl(boolean theSupportsAllPartitionSearch) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);

		// Patient already exists, identified by a business (MRN) identifier
		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());

		Observation obs = new Observation();
		obs.getSubject().setReference("Patient?identifier=http://acme.org/mrn|PT00062");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(obs);

		if (theSupportsAllPartitionSearch) {
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// The inline match URL was resolved to a literal Patient/A reference before storage
			IIdType obsId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
			Observation stored = myObservationDao.read(obsId, mySrd);
			assertEquals("Patient/A", stored.getSubject().getReference());
		} else {
			MethodNotAllowedException e = assertThrows(
					MethodNotAllowedException.class, () -> mySystemDao.transaction(mySrd, bb.getBundleTyped()));
			assertEquals(
					"HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment",
					e.getMessage());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testTransaction_UpdateObservationWithPatientInlineMatchUrl(boolean theSupportsAllPartitionSearch) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);

		// Patient and Observation already exist, linked by a literal Patient/A reference
		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());
		IIdType obsId = createObservation(withId("O"), withSubject("Patient/A"), withStatus("final"));

		// Update the Observation, re-expressing the same subject as an inline match URL
		Observation update = new Observation();
		update.setId(obsId.toUnqualifiedVersionless().getIdPart());
		update.setStatus(Observation.ObservationStatus.AMENDED);
		update.getSubject().setReference("Patient?identifier=http://acme.org/mrn|PT00062");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(update);

		if (theSupportsAllPartitionSearch) {
			mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// The inline match URL was resolved back to the literal Patient/A reference
			Observation stored = myObservationDao.read(obsId.toUnqualifiedVersionless(), mySrd);
			assertEquals("Patient/A", stored.getSubject().getReference());
			assertEquals(Observation.ObservationStatus.AMENDED, stored.getStatus());
		} else {
			MethodNotAllowedException e = assertThrows(
					MethodNotAllowedException.class, () -> mySystemDao.transaction(mySrd, bb.getBundleTyped()));
			assertEquals(
					"HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment",
					e.getMessage());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testTransaction_CreateObservationWithPatientInlineMatchUrl_noMatch_fails(boolean theSupportsAllPartitionSearch) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);

		// No Patient carries this identifier
		Observation obs = new Observation();
		obs.getSubject().setReference("Patient?identifier=http://acme.org/mrn|NO_SUCH_PATIENT");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(obs);

		// With no matching Patient the inline match URL is never resolved, so the reference stays unroutable and
		// per-entry partition determination rejects the resource with HAPI-1326 — under both configs.
		MethodNotAllowedException e = assertThrows(
				MethodNotAllowedException.class, () -> mySystemDao.transaction(mySrd, bb.getBundleTyped()));
		assertEquals(
				"HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment",
				e.getMessage());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testTransaction_CreateObservationWithPatientInlineMatchUrl_multipleMatches_fails(boolean theSupportsAllPartitionSearch) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);

		// Two Patients carry the same identifier
		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());
		createPatient(withId("B"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());

		Observation obs = new Observation();
		obs.getSubject().setReference("Patient?identifier=http://acme.org/mrn|PT00062");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(obs);

		if (theSupportsAllPartitionSearch) {
			// The pre-fetch resolves the inline match URL across partitions and rejects the ambiguous
			// match with HAPI-2207 before any entry is written.
			PreconditionFailedException e = assertThrows(
					PreconditionFailedException.class, () -> mySystemDao.transaction(mySrd, bb.getBundleTyped()));
			assertEquals(
					Msg.code(2207)
							+ "Invalid match URL \"Patient?identifier=http://acme.org/mrn|PT00062\" - Multiple resources match this search",
					e.getMessage());
		} else {
			// When all-partition search is not supported, the inline match URL cannot be routed to a Patient
			// compartment and the resource is rejected with HAPI-1326.
			MethodNotAllowedException e = assertThrows(
					MethodNotAllowedException.class, () -> mySystemDao.transaction(mySrd, bb.getBundleTyped()));
			assertEquals(
					"HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment",
					e.getMessage());
		}
	}

	@Test
	public void testTransaction_IdlessConditionalUpdatePatient_noMatch_uuidStrategy_createsPatient() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setResourceClientIdStrategy(JpaStorageSettings.ClientIdStrategyEnum.NOT_ALLOWED);

		Patient patient = new Patient();
		patient.addIdentifier().setSystem("http://ids").setValue("A");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(patient).conditional("Patient?identifier=http://ids|A");

		Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

		IIdType patientId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		Patient stored = myPatientDao.read(patientId, mySrd);
		assertEquals("A", stored.getIdentifierFirstRep().getValue());

		assertResourceIsInPartition(
			PatientIdPartitionInterceptor.defaultPartitionAlgorithm(patientId.getIdPart()), patientId);
	}

	@Test
	public void testTransaction_IdlessConditionalCreatePatient_noMatch_uuidStrategy_createsPatient() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setResourceClientIdStrategy(JpaStorageSettings.ClientIdStrategyEnum.NOT_ALLOWED);

		Patient patient = new Patient();
		patient.addIdentifier().setSystem("http://ids").setValue("A");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(patient).conditional("Patient?identifier=http://ids|A");

		Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

		IIdType patientId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		Patient stored = myPatientDao.read(patientId, mySrd);
		assertEquals("A", stored.getIdentifierFirstRep().getValue());

		assertResourceIsInPartition(
			PatientIdPartitionInterceptor.defaultPartitionAlgorithm(patientId.getIdPart()), patientId);
	}

	@Nested
	class PreAssignedPatientIdTest {

		@ParameterizedTest
		@ValueSource(booleans = {false, true})
		void testTransaction_createPatientWithPreAssignedServerId_uuidStrategy_keepsPreAssignedId(boolean theConditionalCreate) {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			IdType preAssignedId = new IdType("Patient", UUID.randomUUID().toString());
			Patient patient = new Patient();
			patient.setId(preAssignedId);
			patient.setUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE, preAssignedId.getIdPart());

			String patientFullUrl = IdType.newRandomUuid().getValue();
			BundleBuilder bb = new BundleBuilder(myFhirContext);
			BundleBuilder.CreateBuilder createPatient = bb.addTransactionCreateEntry(patient, patientFullUrl);
			if (theConditionalCreate) {
				createPatient.conditional("Patient?_id=" + preAssignedId.getValue());
			}

			// Test
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			String patientLocation = response.getEntry().get(0).getResponse().getLocation();
			IdType patientId = new IdType(patientLocation);
			assertThat(patientId.getIdPart()).isEqualTo(preAssignedId.getIdPart());
		}

		@Test
		void testTransaction_createPatientWithPreAssignedServerId_defaultStrategy_fails() {
			// Setup
			Patient patient = buildPatientWithPreAssignedServerId();
			String patientFullUrl = IdType.newRandomUuid().getValue();

			Observation observation = buildObservationWithSubject(patientFullUrl);

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl);
			bb.addTransactionCreateEntry(observation);

			// Test & Verify
			assertThatThrownBy(() -> mySystemDao.transaction(mySrd, bb.getBundleTyped()))
					.isInstanceOf(MethodNotAllowedException.class)
					.hasMessageContaining("HAPI-1326");
		}

		@Test
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_matchesExistingPatient_referencesExistingPatient() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
			IIdType existingPatientId = createPatient(withIdentifier("http://ids", "A"));

			Patient patient = buildPatientWithPreAssignedServerId();
			patient.addIdentifier().setSystem("http://ids").setValue("A");
			String patientFullUrl = IdType.newRandomUuid().getValue();

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl).conditional("Patient?identifier=http://ids|A");
			bb.addTransactionCreateEntry(buildObservationWithSubject(patientFullUrl));

			// Test
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			String subject = readSubjectOfObservationAtEntry(response, 1);
			assertThat(subject).isEqualTo(existingPatientId.toUnqualifiedVersionless().getValue());
		}

		@Test
		void testTransaction_updatePatientWithPreAssignedServerId_referencesUpdatedPatient() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient patient = buildPatientWithPreAssignedServerId();
			patient.setId("Patient/A");
			String patientFullUrl = IdType.newRandomUuid().getValue();

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionUpdateEntry(patient, "Patient/A", patientFullUrl);
			bb.addTransactionCreateEntry(buildObservationWithSubject(patientFullUrl));

			// Test
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			String subject = readSubjectOfObservationAtEntry(response, 1);
			assertThat(subject).isEqualTo("Patient/A");
		}

		@Test
		void testTransaction_conditionalUpdatePatientWithPreAssignedServerId_noMatch_referencesCreatedPatient() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient patient = buildPatientWithPreAssignedServerId();
			String preAssignedIdPart = (String) patient.getUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE);
			patient.addIdentifier().setSystem("http://ids").setValue("A");
			String patientFullUrl = IdType.newRandomUuid().getValue();

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionUpdateEntry(patient, null, patientFullUrl).conditional("Patient?identifier=http://ids|A");
			bb.addTransactionCreateEntry(buildObservationWithSubject(patientFullUrl));

			// Test
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			String patientLocation = response.getEntry().get(0).getResponse().getLocation();
			IdType createdPatientId = new IdType(patientLocation);
			assertThat(createdPatientId.getIdPart()).isNotEqualTo(preAssignedIdPart);

			String subject = readSubjectOfObservationAtEntry(response, 1);
			assertThat(subject).isEqualTo(createdPatientId.toUnqualifiedVersionless().getValue());
		}

		@Test
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_sameMatchUrlTwice_createsOnePatient() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient preAssignedPatient = buildPatientWithPreAssignedServerId();
			preAssignedPatient.addIdentifier().setSystem("http://ids").setValue("A");
			String preAssignedPatientFullUrl = IdType.newRandomUuid().getValue();

			Patient otherPatient = new Patient();
			otherPatient.addIdentifier().setSystem("http://ids").setValue("A");
			String otherPatientFullUrl = IdType.newRandomUuid().getValue();

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(preAssignedPatient, preAssignedPatientFullUrl)
					.conditional("Patient?identifier=http://ids|A");
			bb.addTransactionCreateEntry(otherPatient, otherPatientFullUrl).conditional("Patient?identifier=http://ids|A");
			bb.addTransactionCreateEntry(buildObservationWithSubject(preAssignedPatientFullUrl));
			bb.addTransactionCreateEntry(buildObservationWithSubject(otherPatientFullUrl));

			// Test
			mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			SearchParameterMap patientsWithIdentifier =
					SearchParameterMap.newSynchronous("identifier", new TokenParam("http://ids", "A"));
			IBundleProvider patients = myPatientDao.search(patientsWithIdentifier, mySrd);
			List<IBaseResource> createdPatients = patients.getAllResources();
			assertThat(createdPatients).hasSize(1);

			IIdType createdPatientId = createdPatients.get(0).getIdElement().toUnqualifiedVersionless();
			ReferenceParam createdPatientReference = new ReferenceParam(createdPatientId.getValue());
			SearchParameterMap observationsOfCreatedPatient =
					SearchParameterMap.newSynchronous("subject", createdPatientReference);
			IBundleProvider observations = myObservationDao.search(observationsOfCreatedPatient, mySrd);
			assertThat(observations.getAllResources()).hasSize(2);
		}

		@Test
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_sameIdMatchUrlTwice_bothReferencePreAssignedId() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient preAssignedPatient = buildPatientWithPreAssignedServerId();
			String preAssignedIdPart = (String) preAssignedPatient.getUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE);
			String preAssignedPatientFullUrl = IdType.newRandomUuid().getValue();

			Patient otherPatient = new Patient();
			otherPatient.setUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE, preAssignedIdPart);
			String otherPatientFullUrl = IdType.newRandomUuid().getValue();
			String matchUrl = "Patient?_id=" + preAssignedIdPart;

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(preAssignedPatient, preAssignedPatientFullUrl)
					.conditional(matchUrl);
			bb.addTransactionCreateEntry(otherPatient, otherPatientFullUrl).conditional(matchUrl);
			bb.addTransactionCreateEntry(buildObservationWithSubject(preAssignedPatientFullUrl));
			bb.addTransactionCreateEntry(buildObservationWithSubject(otherPatientFullUrl));

			// Test
			mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			SearchParameterMap observationsOfCreatedPatient =
					SearchParameterMap.newSynchronous("subject", new ReferenceParam("Patient/" + preAssignedIdPart));
			IBundleProvider observations = myObservationDao.search(observationsOfCreatedPatient, mySrd);
			assertThat(observations.getAllResources()).hasSize(2);
		}

		@Test
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_sameTagMatchUrlTwice_createsOnePatient() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient preAssignedPatient = buildPatientWithPreAssignedServerId();
			preAssignedPatient.getMeta().addTag("http://tags", "A", null);
			String preAssignedPatientFullUrl = IdType.newRandomUuid().getValue();

			Patient otherPatient = new Patient();
			otherPatient.getMeta().addTag("http://tags", "A", null);
			String otherPatientFullUrl = IdType.newRandomUuid().getValue();

			Observation preAssignedPatientObservation = buildObservationWithSubject(preAssignedPatientFullUrl);
			Observation otherPatientObservation = buildObservationWithSubject(otherPatientFullUrl);

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(preAssignedPatient, preAssignedPatientFullUrl)
					.conditional("Patient?_tag=http://tags|A");
			bb.addTransactionCreateEntry(otherPatient, otherPatientFullUrl).conditional("Patient?_tag=http://tags|A");
			bb.addTransactionCreateEntry(preAssignedPatientObservation);
			bb.addTransactionCreateEntry(otherPatientObservation);

			// Test
			mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			SearchParameterMap patientsWithTag =
					SearchParameterMap.newSynchronous("_tag", new TokenParam("http://tags", "A"));
			IBundleProvider patients = myPatientDao.search(patientsWithTag, mySrd);
			List<IBaseResource> createdPatients = patients.getAllResources();
			assertThat(createdPatients).hasSize(1);

			IIdType createdPatientId = createdPatients.get(0).getIdElement().toUnqualifiedVersionless();
			ReferenceParam createdPatientReference = new ReferenceParam(createdPatientId.getValue());
			SearchParameterMap observationsOfCreatedPatient =
					SearchParameterMap.newSynchronous("subject", createdPatientReference);
			IBundleProvider observations = myObservationDao.search(observationsOfCreatedPatient, mySrd);
			assertThat(observations.getAllResources()).hasSize(2);
		}

		@ParameterizedTest
		@ValueSource(strings = {"Patient?_id=%s", "Patient?_id=%s&active=true"})
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_matchUrlSelectsExistingPatient_doesNotUpdatePatient(
				String theMatchUrlFormat) {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
			IIdType createdPatientId = createPatient(withActiveTrue(), withFamily("Existing"));
			IIdType existingPatientId = createdPatientId.toUnqualifiedVersionless();

			Patient patient = new Patient();
			patient.setActive(true);
			patient.addName().setFamily("New");
			patient.setUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE, existingPatientId.getIdPart());
			String patientFullUrl = IdType.newRandomUuid().getValue();
			String matchUrl = String.format(theMatchUrlFormat, existingPatientId.getValue());

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl).conditional(matchUrl);

			// Test
			mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// Verify
			Patient storedPatient = myPatientDao.read(existingPatientId, mySrd);
			assertThat(storedPatient.getIdElement().getVersionIdPart()).isEqualTo("1");
			assertThat(storedPatient.getNameFirstRep().getFamily()).isEqualTo("Existing");

			SearchParameterMap patientsWithNewFamily =
					SearchParameterMap.newSynchronous("family", new StringParam("New"));
			IBundleProvider newPatients = myPatientDao.search(patientsWithNewFamily, mySrd);
			assertThat(newPatients.getAllResources()).isEmpty();
		}

		@Test
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_matchUrlMatchesOtherPatient_fails() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
			myStorageSettings.setEnforceReferentialIntegrityOnWrite(false);
			createPatient(withTag("http://tags", "A"));

			Patient patient = buildPatientWithPreAssignedServerId();
			String patientFullUrl = IdType.newRandomUuid().getValue();

			Observation observation = buildObservationWithSubject(patientFullUrl);

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl).conditional("Patient?_tag=http://tags|A");
			bb.addTransactionCreateEntry(observation);

			// Test & Verify
			assertThatThrownBy(() -> mySystemDao.transaction(mySrd, bb.getBundleTyped()))
					.isInstanceOf(InvalidRequestException.class)
					.hasMessageContaining("HAPI-2279");
		}

		@ParameterizedTest
		@ValueSource(strings = {"Patient?_tag=http://tags|A", "Patient?_id=%s,B"})
		void testTransaction_conditionalCreatePatientWithPreAssignedServerId_matchUrlMatchesButDoesNotSelectExistingPatient_fails(
				String theMatchUrlFormat) {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
			IIdType createdPatientId = createPatient(withTag("http://tags", "A"), withFamily("Existing"));
			IIdType existingPatientId = createdPatientId.toUnqualifiedVersionless();

			Patient patient = new Patient();
			patient.getMeta().addTag("http://tags", "A", null);
			patient.addName().setFamily("New");
			patient.setUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE, existingPatientId.getIdPart());
			String patientFullUrl = IdType.newRandomUuid().getValue();
			String matchUrl = String.format(theMatchUrlFormat, existingPatientId.getIdPart());

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl).conditional(matchUrl);

			// Test & Verify
			assertThatThrownBy(() -> mySystemDao.transaction(mySrd, bb.getBundleTyped()))
					.isInstanceOf(InvalidRequestException.class)
					.hasMessageContaining("HAPI-2279");

			Patient storedPatient = myPatientDao.read(existingPatientId, mySrd);
			assertThat(storedPatient.getIdElement().getVersionIdPart()).isEqualTo("1");
			assertThat(storedPatient.getNameFirstRep().getFamily()).isEqualTo("Existing");
		}

		@Test
		void testTransaction_createPatientWithStampedId_uuidStrategy_mintsNewId() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
			Patient patient = new Patient();

			BundleBuilder firstBundle = new BundleBuilder(myFhirContext);
			firstBundle.addTransactionCreateEntry(patient, IdType.newRandomUuid().getValue());

			BundleBuilder secondBundle = new BundleBuilder(myFhirContext);
			secondBundle.addTransactionCreateEntry(patient, IdType.newRandomUuid().getValue());

			// Test
			Bundle firstResponse = mySystemDao.transaction(mySrd, firstBundle.getBundleTyped());
			Bundle secondResponse = mySystemDao.transaction(mySrd, secondBundle.getBundleTyped());

			// Verify
			String firstPatientLocation = firstResponse.getEntry().get(0).getResponse().getLocation();
			IdType firstPatientId = new IdType(firstPatientLocation);

			String secondPatientLocation = secondResponse.getEntry().get(0).getResponse().getLocation();
			IdType secondPatientId = new IdType(secondPatientLocation);

			assertThat(secondPatientId.getIdPart()).isNotEqualTo(firstPatientId.getIdPart());
		}

		@Test
		void testTransaction_createPatientWithPreAssignedServerId_retriedAfterVersionConflict_keepsPreAssignedId() {
			// Setup
			myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);

			Patient patient = buildPatientWithPreAssignedServerId();
			String preAssignedIdPart = (String) patient.getUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE);
			String patientFullUrl = IdType.newRandomUuid().getValue();

			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionCreateEntry(patient, patientFullUrl);

			AtomicBoolean firstAttemptFailed = new AtomicBoolean(false);
			IAnonymousInterceptor failFirstAttempt = (thePointcut, theArgs) -> {
				if (firstAttemptFailed.compareAndSet(false, true)) {
					throw new ResourceVersionConflictException("Version conflict on the first attempt");
				}
			};
			myInterceptorRegistry.registerAnonymousInterceptor(
					Pointcut.STORAGE_PRESTORAGE_RESOURCE_CREATED, failFirstAttempt);

			UserRequestRetryVersionConflictsInterceptor retryInterceptor =
					new UserRequestRetryVersionConflictsInterceptor();
			registerInterceptor(retryInterceptor);

			SystemRequestDetails requestWithRetry = new SystemRequestDetails();
			UserRequestRetryVersionConflictsInterceptor.addRetryHeader(requestWithRetry, 1);

			// Test
			Bundle response = mySystemDao.transaction(requestWithRetry, bb.getBundleTyped());

			// Verify
			assertThat(firstAttemptFailed).isTrue();
			String patientLocation = response.getEntry().get(0).getResponse().getLocation();
			IdType patientId = new IdType(patientLocation);
			assertThat(patientId.getIdPart()).isEqualTo(preAssignedIdPart);
		}

		private Patient buildPatientWithPreAssignedServerId() {
			Patient patient = new Patient();
			patient.setUserData(JpaConstants.RESOURCE_ID_SERVER_ASSIGNED_VALUE, UUID.randomUUID().toString());
			return patient;
		}

		private Observation buildObservationWithSubject(String theSubject) {
			Observation observation = new Observation();
			observation.getSubject().setReference(theSubject);
			return observation;
		}

		private String readSubjectOfObservationAtEntry(Bundle theTransactionResponse, int theEntryIndex) {
			String observationLocation =
					theTransactionResponse.getEntry().get(theEntryIndex).getResponse().getLocation();
			IdType observationId = new IdType(observationLocation);
			Observation observation = myObservationDao.read(observationId.toUnqualifiedVersionless(), mySrd);
			return observation.getSubject().getReference();
		}
	}

	@Test
	void transaction_provenanceTargetsPlaceholderPatientAtAutoVersionedPath_versionsTarget() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoVersionReferenceAtPaths("Provenance.target");
		myFhirContext.getParserOptions().setStripVersionsFromReferences(false);

		String patientFullUrl = IdType.newRandomUuid().getValue();
		Patient patient = new Patient();
		patient.addIdentifier().setSystem("http://ids").setValue("A");
		Provenance provenance = new Provenance();
		// In Patient ID mode, urn:uuid is replaced by a reference to the Patient's FHIR ID (e.g. Patient/123)
		provenance.addTarget().setReference(patientFullUrl);
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(patient, "Patient?identifier=http://ids|A", patientFullUrl);
		bb.addTransactionCreateEntry(provenance);

		Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

		IIdType patientId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		IIdType provenanceId = new IdType(response.getEntry().get(1).getResponse().getLocation()).toUnqualifiedVersionless();
		Provenance storedProvenance = myProvenanceDao.read(provenanceId, mySrd);
		assertThat(storedProvenance.getTargetFirstRep().getReference())
			.isEqualTo(patientId.withVersion("1").getValue());
	}

	@Test
	public void testTransaction_IdlessConditionalUpdatePatient_noMatch_defaultStrategy_fails() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.SEQUENTIAL_NUMERIC);

		Patient patient = new Patient();
		patient.addIdentifier().setSystem("http://ids").setValue("A");
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(patient).conditional("Patient?identifier=http://ids|A");

		assertThatThrownBy(() -> mySystemDao.transaction(mySrd, bb.getBundleTyped()))
			.isInstanceOf(MethodNotAllowedException.class)
			.hasMessage("HAPI-1321: Patient resource IDs must be client-assigned in patient compartment mode, or server id strategy must be UUID");
	}

	@Test
	void testTransaction_ConditionalUpdatePatientByIdentifier_differentBodyId_rejectedWith2279_noDuplicate() {
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());

		Patient update = new Patient();
		update.setId("B");
		update.addIdentifier().setSystem("http://acme.org/mrn").setValue("PT00062");
		update.setActive(false);
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(update).conditional("Patient?identifier=http://acme.org/mrn|PT00062");

		assertThatThrownBy(() -> mySystemDao.transaction(mySrd, bb.getBundleTyped()))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessage(
				"HAPI-2279: Failed to UPDATE resource with match URL \"Patient?identifier=http://acme.org/mrn|PT00062\" because the matching resource does not match the provided ID");

		// Only the original Patient A carries the MRN — no duplicate was created.
		assertThat(myTestDaoSearch.searchForIds("Patient?identifier=http://acme.org/mrn|PT00062"))
			.containsExactly("A");
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testTransaction_ConditionalUpdatePatientByIdentifier_updatesInPlace(boolean theBodyCarriesMatchingId) {
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://acme.org/mrn", "PT00062"), withActiveTrue());

		Patient update = new Patient();
		if (theBodyCarriesMatchingId) {
			update.setId("A");
		}
		update.addIdentifier().setSystem("http://acme.org/mrn").setValue("PT00062");
		update.setActive(false);
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(update).conditional("Patient?identifier=http://acme.org/mrn|PT00062");

		mySystemDao.transaction(mySrd, bb.getBundleTyped());

		assertThat(myTestDaoSearch.searchForIds("Patient?identifier=http://acme.org/mrn|PT00062"))
			.containsExactly("A");
		assertThat(myPatientDao.read(new IdType("Patient/A"), mySrd).getActive()).isFalse();
	}

	/**
	 * A conditional update whose body carries no id updates the Patient matched by the conditional URL, in that
	 * Patient's own compartment. Covered under both server id strategies.
	 */
	// Created by Claude Opus 5
	@ParameterizedTest
	@EnumSource(JpaStorageSettings.IdStrategyEnum.class)
	void testConditionalUpdate_patientIdlessBodyOneMatch_updatesInPlace(JpaStorageSettings.IdStrategyEnum theIdStrategy) {
		// setup
		myPartitionSettings.setAllPartitionSearchSupported(true);
		myStorageSettings.setResourceServerIdStrategy(theIdStrategy);

		createPatient(withId("A"), withIdentifier("http://patient", "1"), withActiveTrue());

		Patient patientToUpdate = new Patient();
		patientToUpdate.addIdentifier().setSystem("http://patient").setValue("1");
		patientToUpdate.addName().setFamily("Smith").addGiven("John");

		// execute
		DaoMethodOutcome outcome = myPatientDao.update(patientToUpdate, "Patient?identifier=http://patient|1", mySrd);

		// verify
		assertThat(outcome.getId().getIdPart()).isEqualTo("A");
		assertThat(outcome.getCreated()).isFalse();
		assertPatientCountInDatabase(1);
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, outcome.getId().toUnqualifiedVersionless());
		assertThat(myPatientDao.read(new IdType("Patient/A"), mySrd).getNameFirstRep().getFamily())
			.isEqualTo("Smith");
	}

	/**
	 * The same conditional update over HTTP, so the response status is covered and not just the DAO outcome.
	 */
	// Created by Claude Opus 5
	@Test
	void testConditionalUpdate_patientIdlessBodyOneMatchOverRest_updatesInPlace() {
		// setup
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://patient", "1"), withActiveTrue());

		Patient patientToUpdate = new Patient();
		patientToUpdate.addIdentifier().setSystem("http://patient").setValue("1");
		patientToUpdate.addName().setFamily("Smith").addGiven("John");

		// execute
		HttpTestResponse response = myServer.fhirRequest("/Patient?identifier=http://patient%7C1")
			.put(myFhirContext.newJsonParser().encodeResourceToString(patientToUpdate), Constants.CT_FHIR_JSON);

		// verify
		response.assertStatus(200);

		assertThat(myTestDaoSearch.searchForIds("Patient?identifier=http://patient|1")).containsExactly("A");
		assertThat(myPatientDao.read(new IdType("Patient/A"), mySrd).getNameFirstRep().getFamily())
			.isEqualTo("Smith");
	}

	/**
	 * An id-less Patient that matches nothing has no compartment to be routed to, so it is rejected rather than
	 * created.
	 */
	// Created by Claude Opus 5
	@Test
	void testConditionalUpdate_patientIdlessBodyNoMatch_rejectedWith1321() {
		// setup
		myPartitionSettings.setAllPartitionSearchSupported(true);

		Patient patientToUpdate = new Patient();
		patientToUpdate.addIdentifier().setSystem("http://patient").setValue("1");
		patientToUpdate.addName().setFamily("Smith").addGiven("John");

		// execute & verify
		assertThatThrownBy(() -> myPatientDao.update(patientToUpdate, "Patient?identifier=http://patient|1", mySrd))
			.isInstanceOf(MethodNotAllowedException.class)
			.hasMessageContaining("HAPI-1321");

		assertPatientCountInDatabase(0);
	}

	/**
	 * A conditional URL matching more than one Patient is ambiguous, so the update is rejected and nothing is
	 * written.
	 */
	// Created by Claude Opus 5
	@Test
	void testConditionalUpdate_patientIdlessBodyMultipleMatches_preconditionFailed() {
		// setup
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://patient", "1"), withActiveTrue());
		createPatient(withId("B"), withIdentifier("http://patient", "1"), withActiveTrue());

		Patient patientToUpdate = new Patient();
		patientToUpdate.addIdentifier().setSystem("http://patient").setValue("1");
		patientToUpdate.addName().setFamily("Smith").addGiven("John");

		// execute & verify
		assertThatThrownBy(() -> myPatientDao.update(patientToUpdate, "Patient?identifier=http://patient|1", mySrd))
			.isInstanceOf(PreconditionFailedException.class)
			.hasMessageContaining("HAPI-0988");

		assertPatientCountInDatabase(2);
	}

	/**
	 * A body id that disagrees with the Patient matched by the conditional URL is rejected, so resolving the match
	 * to fill in an absent id never overrides an id the caller supplied.
	 */
	// Created by Claude Opus 5
	@Test
	void testConditionalUpdate_patientDifferentBodyId_rejectedWith2279() {
		// setup
		myPartitionSettings.setAllPartitionSearchSupported(true);

		createPatient(withId("A"), withIdentifier("http://patient", "1"), withActiveTrue());

		Patient patientToUpdate = new Patient();
		patientToUpdate.setId("B");
		patientToUpdate.addIdentifier().setSystem("http://patient").setValue("1");
		patientToUpdate.addName().setFamily("Smith").addGiven("John");

		// execute & verify
		assertThatThrownBy(() -> myPatientDao.update(patientToUpdate, "Patient?identifier=http://patient|1", mySrd))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("HAPI-2279");

		assertPatientCountInDatabase(1);
	}

	@Test
	public void testTransaction_SplitAncillaryAndPatient_NewTransactionPerPartition() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		registerInterceptor(new MyTransactionSplitInterceptor());
		myTransactionService.setTransactionPropagationWhenChangingPartitions(Propagation.REQUIRES_NEW);

		String practitionerFullUrl = IdType.newRandomUuid().getValue();
		String patientFullUrl = IdType.newRandomUuid().getValue();
		String encounterFullUrl = IdType.newRandomUuid().getValue();

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(
			buildPractitioner(
				withIdentifier("http://practitioner", "1")
			),
			practitionerFullUrl
		);
		bb.addTransactionCreateEntry(
			buildPatient(
				withIdentifier("http://patient", "1"),
				withReference("generalPractitioner", practitionerFullUrl)
			),
			patientFullUrl
		);
		bb.addTransactionCreateEntry(
			buildEncounter(
				withIdentifier("http://encounter", "1"),
				withSubject(patientFullUrl),
				withReference("participant.individual", practitionerFullUrl)
			),
			encounterFullUrl
		);

		Bundle request = bb.getBundleTyped();

		// Test
		myCaptureQueriesListener.clear();
		mySystemDao.transaction(mySrd, request);

		// Verify
		myCaptureQueriesListener.logSelectQueries();
		assertEquals(1, myCaptureQueriesListener.countSelectQueries());
		// One commit per sub-bundle: the compartment writes join their sub-bundle's all-partitions
		// transaction rather than each committing a REQUIRES_NEW transaction of its own.
		assertEquals(2, myCaptureQueriesListener.countCommits());
	}

	/**
	 * A patient-compartment entry may reference a default-partition entry in the same transaction bundle
	 * even under the default {@code NOT_ALLOWED} cross-partition reference mode: in-bundle targets resolve
	 * from {@code TransactionDetails} before any partition-scoped lookup.
	 *
	 * TODO-TG: Pinning this behaviour for now. In future, may need to change this so that it is rejected in
	 *  NOT_ALLOWED mode.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_CompartmentEntryReferencingInBundleDefaultPartitionEntry_worksUnderNotAllowed() {
		assertThat(myPartitionSettings.getAllowReferencesAcrossPartitions())
			.isEqualTo(PartitionSettings.CrossPartitionReferenceMode.NOT_ALLOWED);
		createPatient(withId("A"), withActiveTrue());

		String orgFullUrl = IdType.newRandomUuid().getValue();
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(buildOrganization(withName("Ancillary Org")), orgFullUrl);
		bb.addTransactionCreateEntry(buildEncounter(withSubject("Patient/A"), withReference("serviceProvider", orgFullUrl)));

		Bundle output = mySystemDao.transaction(newSrd(), bb.getBundleTyped());

		IIdType orgId = new IdType(output.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		IIdType encounterId = new IdType(output.getEntry().get(1).getResponse().getLocation()).toUnqualifiedVersionless();
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, orgId);
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, encounterId);

		Encounter encounter = myEncounterDao.read(encounterId, newSrd());
		assertThat(encounter.getServiceProvider().getReference()).isEqualTo(orgId.getValue());
	}

	/**
	 * A reference to a <i>pre-existing</i> default-partition resource also works in a transaction under
	 * {@code NOT_ALLOWED}: transaction pre-fetch resolves every direct reference target on its own read
	 * partition and records it in {@code TransactionDetails}, so the partition-scoped target lookup that
	 * {@code NOT_ALLOWED} would otherwise force never runs.
	 *
	 * TODO-TG: Pinning this behaviour for now. In future, may need to change this so that it is rejected in
	 * 	NOT_ALLOWED mode.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_CompartmentEntryReferencingPreexistingDefaultPartitionResource_alsoWorksUnderNotAllowed() {
		assertThat(myPartitionSettings.getAllowReferencesAcrossPartitions())
			.isEqualTo(PartitionSettings.CrossPartitionReferenceMode.NOT_ALLOWED);
		createPatient(withId("A"), withActiveTrue());
		IIdType orgId = createOrganization(withId("ORG"), withName("Ancillary Org"));

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(buildEncounter(withSubject("Patient/A"), withReference("serviceProvider", orgId)));

		Bundle output = mySystemDao.transaction(newSrd(), bb.getBundleTyped());

		IIdType encounterId = new IdType(output.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, encounterId);
		Encounter encounter = myEncounterDao.read(encounterId, newSrd());
		assertThat(encounter.getServiceProvider().getReference()).isEqualTo(orgId.toUnqualifiedVersionless().getValue());
	}

	/**
	 * Where {@code NOT_ALLOWED} does bite: a plain (non-transaction) create has no pre-resolved target in
	 * {@code TransactionDetails}, so the target lookup is scoped to the source's compartment partition and
	 * the default-partition Organization is not visible from it.
	 */
	// Created by Claude Fable 5
	@Test
	void testCreate_CompartmentResourceReferencingPreexistingDefaultPartitionResource_rejectedUnderNotAllowed() {
		assertThat(myPartitionSettings.getAllowReferencesAcrossPartitions())
			.isEqualTo(PartitionSettings.CrossPartitionReferenceMode.NOT_ALLOWED);
		createPatient(withId("A"), withActiveTrue());
		IIdType orgId = createOrganization(withId("ORG"), withName("Ancillary Org"));

		assertThatThrownBy(() -> createEncounter(withSubject("Patient/A"), withReference("serviceProvider", orgId)))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("Organization/ORG");
	}

	// Created by Claude Fable 5
	@Test
	void testTransaction_CompartmentEntryReferencingPreexistingDefaultPartitionResource_worksUnderAllowedUnqualified() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createPatient(withId("A"), withActiveTrue());
		IIdType orgId = createOrganization(withId("ORG"), withName("Ancillary Org"));

		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(buildEncounter(withSubject("Patient/A"), withReference("serviceProvider", orgId)));

		Bundle output = mySystemDao.transaction(newSrd(), bb.getBundleTyped());

		IIdType encounterId = new IdType(output.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, encounterId);
		Encounter encounter = myEncounterDao.read(encounterId, newSrd());
		assertThat(encounter.getServiceProvider().getReference()).isEqualTo(orgId.toUnqualifiedVersionless().getValue());
	}

	/**
	 * An inline match URL reference to an ancillary type with no match anywhere: the normalizer mints a
	 * synthetic Organization conditional-create, which routes to the default partition while the referencing
	 * Observation lands in the patient's compartment — the synthetic and its referencing entry end up in
	 * different partitions.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_InlineMatchUrlAncillaryReference_syntheticCreatedInDefaultPartition() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		createPatient(withId("A"), withActiveTrue());

		Observation obs = new Observation();
		obs.setSubject(new Reference("Patient/A"));
		obs.addPerformer(new Reference("Organization?identifier=org-sys|org-new"));
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(obs);

		Bundle output = mySystemDao.transaction(newSrd(), bb.getBundleTyped());

		IIdType obsId = new IdType(output.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, obsId);

		Observation actualObs = myObservationDao.read(obsId, newSrd());
		IIdType orgId = new IdType(actualObs.getPerformerFirstRep().getReference()).toUnqualifiedVersionless();
		assertThat(orgId.getResourceType()).isEqualTo("Organization");
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, orgId);
	}

	@Test
	public void testSearch() throws IOException {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		Bundle input = loadResourceFromClasspath(Bundle.class, "/r4/load_bundle.json");
		Bundle outcome = mySystemDao.transaction(new SystemRequestDetails(), input);

		ListMultimap<String, String> resourceIds = outcome
			.getEntry()
			.stream()
			.collect(MultimapCollector.toMultimap(t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getResourceType(), t -> new IdType(t.getResponse().getLocation()).toUnqualifiedVersionless().getValue()));

		String patientId = resourceIds.get("Patient").get(0);

		logAllResources();
		Multimap<String, Integer> resourcesByType = runInTransaction(() -> {
			return myResourceTableDao.findAll().stream().collect(MultimapCollector.toMultimap(t -> t.getResourceType(), t -> t.getPartitionId().getPartitionId()));
		});

		assertThat(resourcesByType.get("Patient")).containsExactly(4267);
		assertThat(resourcesByType.get("ExplanationOfBenefit")).containsExactly(4267);
		assertThat(resourcesByType.get("Coverage")).containsExactly(4267);
		assertThat(resourcesByType.get("Organization")).containsExactly(-1, -1);
		assertThat(resourcesByType.get("Practitioner")).containsExactly(-1, -1, -1);

		// Try Searching
		SearchParameterMap map = new SearchParameterMap();
		map.add(ExplanationOfBenefit.SP_PATIENT, new ReferenceParam(patientId));
		map.addInclude(new Include("*"));
		myCaptureQueriesListener.clear();
		IBundleProvider result = myExplanationOfBenefitDao.search(map, newSrd());
		List<String> resultIds = toUnqualifiedVersionlessIdValues(result);
		assertThat(resultIds).as(resultIds.toString()).containsExactlyInAnyOrder(resourceIds.get("Coverage").get(0), resourceIds.get("Organization").get(0), resourceIds.get("ExplanationOfBenefit").get(0), resourceIds.get("Patient").get(0), resourceIds.get("Practitioner").get(0), resourceIds.get("Practitioner").get(1), resourceIds.get("Practitioner").get(2));

		myCaptureQueriesListener.logSelectQueries();

		List<SqlQuery> selectQueries = myCaptureQueriesListener.getSelectQueries();
		assertThat(selectQueries.get(0).getSql(true, false).toUpperCase(Locale.US)).matches("SELECT.*FROM HFJ_RES_LINK.*WHERE.*PARTITION_ID = '4267'.*");

	}


	@Test
	public void testHistory_Type() {
		myOrganizationDao.history(null, null, null, mySrd);
	}

	@Test
	public void testHistory_System() {
		mySystemDao.history(null, null, null, mySrd);
	}

	private Organization createOrganizationC() {
		Organization org = new Organization();
		org.setId("C");
		org.setName("Foo");
		myOrganizationDao.update(org, mySrd);
		return org;
	}

	private void createObservationB() {
		Observation obs = new Observation();
		obs.setId("B");
		obs.getSubject().setReference("Patient/A");
		myObservationDao.update(obs, mySrd);
	}

	private Patient createPatientA() {
		Patient patient = new Patient();
		patient.setId("Patient/A");
		patient.setActive(true);
		DaoMethodOutcome update = myPatientDao.update(patient, mySrd);
		return (Patient) update.getResource();
	}

	// Created by Claude Fable 5.2
	@Test
	public void testServerLevelMeta_returnsMetaInfoFromEveryPartition() {
		// Patient/A and Patient/B hash to different partitions, and Organization/C is stored in the default partition
		Patient patientA = new Patient();
		patientA.setId("Patient/A");
		patientA.getMeta().addTag("http://example.com/tag", "tag-a", null);
		myPatientDao.update(patientA, mySrd);

		Patient patientB = new Patient();
		patientB.setId("Patient/B");
		patientB.getMeta().addTag("http://example.com/tag", "tag-b", null);
		myPatientDao.update(patientB, mySrd);

		Organization organizationC = new Organization();
		organizationC.setId("Organization/C");
		organizationC.getMeta().addTag("http://example.com/tag", "tag-c", null);
		myOrganizationDao.update(organizationC, mySrd);

		Meta meta = myClient.meta().get(Meta.class).fromServer().execute();

		// A server-level request names no patient, which means no single partition can answer it
		assertThat(meta.getTag()).extracting(Coding::getCode).containsExactlyInAnyOrder("tag-a", "tag-b", "tag-c");
	}

	@Test
	void testPatientTypeEverything_returnsResourcesFromEveryPatientPartition() {
		// Arrange: Patient/A and Patient/B hash to different partitions, and each Observation is stored with its Patient
		createPatientA();

		Patient patientB = new Patient();
		patientB.setId("Patient/B");
		patientB.setActive(true);
		myPatientDao.update(patientB, mySrd);

		Observation observationA = new Observation();
		observationA.setId("Observation/OA");
		observationA.getSubject().setReference("Patient/A");
		myObservationDao.update(observationA, mySrd);

		Observation observationB = new Observation();
		observationB.setId("Observation/OB");
		observationB.getSubject().setReference("Patient/B");
		myObservationDao.update(observationB, mySrd);

		// Act: type-level $everything searches every partition
		Bundle everything = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(BundleUtil.toListOfResources(myFhirContext, everything))
			.extracting(resource -> resource.getIdElement().toUnqualifiedVersionless().getValue())
			.containsExactlyInAnyOrder("Patient/A", "Patient/B", "Observation/OA", "Observation/OB");
	}

	@Test
	void testPatientInstanceEverything_returnsReferencingResourceFromDefaultPartition() {
		// Arrange: a Provenance targeting two Patients is stored in the default partition
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());
		createObservation(withId("OA"), withSubject("Patient/A"));

		Provenance provenance = new Provenance();
		provenance.setId("Provenance/P");
		provenance.addTarget().setReference("Patient/A");
		provenance.addTarget().setReference("Patient/B");
		IIdType provenanceId = myProvenanceDao.update(provenance, newSrd()).getId();
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, provenanceId);

		// Act
		Bundle everything = myClient.operation()
			.onInstance(new IdType("Patient/A"))
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(BundleUtil.toListOfResources(myFhirContext, everything))
			.extracting(resource -> resource.getIdElement().toUnqualifiedVersionless().getValue())
			.containsExactlyInAnyOrder("Patient/A", "Provenance/P", "Observation/OA");
	}

	@Test
	void testPatientInstanceEverything_returnsReferencingResourceFromAnotherPatientPartition() {
		// Arrange: Patient B, stored in its own partition, links to Patient A
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createPatient(withId("A"), withActiveTrue());
		Patient patientB = new Patient();
		patientB.setId("Patient/B");
		patientB.addLink().setType(Patient.LinkType.REPLACES).setOther(new Reference("Patient/A"));
		myPatientDao.update(patientB, newSrd());

		// Act
		Bundle everything = myClient.operation()
			.onInstance(new IdType("Patient/A"))
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(BundleUtil.toListOfResources(myFhirContext, everything))
			.extracting(resource -> resource.getIdElement().toUnqualifiedVersionless().getValue())
			.containsExactlyInAnyOrder("Patient/A", "Patient/B");
	}

	@Test
	void testPatientInstanceEverything_returnsReferencingResourcesStoredByTransactionUnderNotAllowed() {
		// Arrange: a transaction stores references to Patient A from other partitions even under NOT_ALLOWED
		assertThat(myPartitionSettings.getAllowReferencesAcrossPartitions())
			.isEqualTo(PartitionSettings.CrossPartitionReferenceMode.NOT_ALLOWED);
		createPatient(withId("A"), withActiveTrue());
		createPatient(withId("B"), withActiveTrue());
		createObservation(withId("OA"), withSubject("Patient/A"));

		Provenance provenance = new Provenance();
		provenance.setId("Provenance/P");
		provenance.addTarget().setReference("Patient/A");
		provenance.addTarget().setReference("Patient/B");
		Patient patientB = new Patient();
		patientB.setId("Patient/B");
		patientB.addLink().setType(Patient.LinkType.REPLACES).setOther(new Reference("Patient/A"));
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionUpdateEntry(provenance);
		bb.addTransactionUpdateEntry(patientB);
		mySystemDao.transaction(newSrd(), bb.getBundleTyped());
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, new IdType("Provenance/P"));

		// Act
		Bundle everything = myClient.operation()
			.onInstance(new IdType("Patient/A"))
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();

		// Assert
		assertThat(BundleUtil.toListOfResources(myFhirContext, everything))
			.extracting(resource -> resource.getIdElement().toUnqualifiedVersionless().getValue())
			.containsExactlyInAnyOrder("Patient/A", "Observation/OA", "Provenance/P", "Patient/B");
	}

	@Test
	void testPatientTypeEverything_withDatabasePaging_returnsEveryResourceAcrossPages() {
		// Arrange: 80 resources and _count=10, so the later pages need a second batch of stored results
		myInterceptorRegistry.unregisterInterceptor(myForceOffsetSearchModeInterceptor);
		List<String> expectedIds = createPatientsWithOneObservationEach(40);

		// Act
		Bundle firstPage = myClient.operation()
			.onType(Patient.class)
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withParameter(Parameters.class, "_count", new IntegerType(10))
			.returnResourceType(Bundle.class)
			.execute();
		List<String> actualIds = fetchIdsFromAllPages(firstPage);

		// Assert
		assertThat(actualIds).containsExactlyInAnyOrderElementsOf(expectedIds);
	}

	@Test
	void testPatientInstanceEverything_withDatabasePaging_returnsEveryResourceAcrossPages() {
		// Arrange
		myInterceptorRegistry.unregisterInterceptor(myForceOffsetSearchModeInterceptor);
		List<String> expectedIds = new ArrayList<>();
		createPatient(withId("A"), withActiveTrue());
		expectedIds.add("Patient/A");
		for (int i = 0; i < 40; i++) {
			createObservation(withId("OA" + i), withSubject("Patient/A"));
			expectedIds.add("Observation/OA" + i);
		}

		// Act
		Bundle firstPage = myClient.operation()
			.onInstance(new IdType("Patient/A"))
			.named(JpaConstants.OPERATION_EVERYTHING)
			.withParameter(Parameters.class, "_count", new IntegerType(10))
			.returnResourceType(Bundle.class)
			.execute();
		List<String> actualIds = fetchIdsFromAllPages(firstPage);

		// Assert
		assertThat(actualIds).containsExactlyInAnyOrderElementsOf(expectedIds);
	}

	@Test
	void testSearchPatient_withDatabasePaging_returnsEveryPatientAcrossPages() {
		// Arrange
		myInterceptorRegistry.unregisterInterceptor(myForceOffsetSearchModeInterceptor);
		List<String> expectedIds = createPatientsWithOneObservationEach(40).stream()
			.filter(id -> id.startsWith("Patient/"))
			.toList();

		// Act
		Bundle firstPage = myClient.search()
			.byUrl("Patient?active=true&_count=10")
			.returnBundle(Bundle.class)
			.execute();
		List<String> actualIds = fetchIdsFromAllPages(firstPage);

		// Assert
		assertThat(actualIds).containsExactlyInAnyOrderElementsOf(expectedIds);
	}

	/**
	 * Creates Patients {@code P0..Pn}, each in the partition of its own ID, and one Observation per Patient.
	 *
	 * @return the IDs of the created resources
	 */
	private List<String> createPatientsWithOneObservationEach(int thePatientCount) {
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < thePatientCount; i++) {
			createPatient(withId("P" + i), withActiveTrue());
			createObservation(withId("O" + i), withSubject("Patient/P" + i));
			ids.add("Patient/P" + i);
			ids.add("Observation/O" + i);
		}
		return ids;
	}

	private List<String> fetchIdsFromAllPages(Bundle theFirstPage) {
		List<String> ids = new ArrayList<>();
		Bundle page = theFirstPage;
		while (true) {
			BundleUtil.toListOfResources(myFhirContext, page).stream()
				.map(resource -> resource.getIdElement().toUnqualifiedVersionless().getValue())
				.forEach(ids::add);
			if (page.getLink(Bundle.LINK_NEXT) == null) {
				return ids;
			}
			page = myClient.loadPage().next(page).execute();
		}
	}

	@Test
	public void testIdentifyForRead_serverOperation_returnsAllPartitions() {
		ReadPartitionIdRequestDetails readRequestDetails = ReadPartitionIdRequestDetails.forServerOperation(ProviderConstants.OPERATION_EXPORT);
		RequestPartitionId requestPartitionId = mySvc.identifyForRead(readRequestDetails, mySrd);
		assertEquals(requestPartitionId, RequestPartitionId.allPartitions());
		assertEquals(RestOperationTypeEnum.EXTENDED_OPERATION_SERVER, readRequestDetails.getRestOperationType());
	}

	@Test
	void testIdentifyForRead_everythingReferencingResources_returnsAllPartitions() {
		ReadPartitionIdRequestDetails readRequestDetails = ReadPartitionIdRequestDetails.forServerOperation(JpaConstants.OPERATION_EVERYTHING);

		RequestPartitionId requestPartitionId = mySvc.identifyForRead(readRequestDetails, mySrd);

		assertThat(requestPartitionId).isEqualTo(RequestPartitionId.allPartitions());
	}

	@Test
	public void testSystemBulkExport_withPatientIdPartitioningWithNoResourceType_usesNonPatientSpecificPartition() {
		HttpTestResponse postResponse = myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPORT)
			.withHeader(Constants.HEADER_PREFER, Constants.HEADER_PREFER_RESPOND_ASYNC)
			.method("POST")
			.assertStatus(202);
		assertThat(postResponse.getReasonPhrase()).isEqualTo("Accepted");
	}

	@Test
	public void testSystemBulkExport_withPatientIdPartitioningWithResourceType_exportUsesNonPatientSpecificPartition() {
		HttpTestResponse postResponse = myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPORT)
			.withHeader(Constants.HEADER_PREFER, Constants.HEADER_PREFER_RESPOND_ASYNC)
			.withHeader(JpaConstants.PARAM_EXPORT_TYPE, "Patient")
			.withHeader(JpaConstants.PARAM_EXPORT_TYPE_FILTER, "Patient?")
			.method("POST")
			.assertStatus(202);
		assertThat(postResponse.getReasonPhrase()).isEqualTo("Accepted");
	}

	@Test
	public void testSystemBulkExport_withPatientIdPartitioningWithResourceType_pollSuccessful() {
		final BulkExportJobParameters options = new BulkExportJobParameters();
		options.setExportStyle(BulkExportJobParameters.ExportStyle.SYSTEM);
		options.setOutputFormat(Constants.CT_FHIR_NDJSON);

		HttpTestResponse postResponse = myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPORT)
			.withHeader(Constants.HEADER_PREFER, Constants.HEADER_PREFER_RESPOND_ASYNC)
			.withHeader(JpaConstants.PARAM_EXPORT_TYPE, "Patient") // ignored when computing partition
			.withHeader(JpaConstants.PARAM_EXPORT_TYPE_FILTER, "Patient?")
			.method("POST")
			.assertStatus(202);
		assertThat(postResponse.getReasonPhrase()).isEqualTo("Accepted");

		String locationUrl = postResponse.getHeader(Constants.HEADER_CONTENT_LOCATION);
		assertThat(locationUrl).isNotNull();

		myServer.fhirRequestToUrl(locationUrl).get().assertStatus(202);
	}

	@Test
	public void testSystemOperation_withNoResourceType_success() {
		HttpTestResponse postResponse = myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPORT)
			.withHeader(Constants.HEADER_PREFER, Constants.HEADER_PREFER_RESPOND_ASYNC)
			.method("POST")
			.assertStatus(202);
		assertThat(postResponse.getReasonPhrase()).isEqualTo("Accepted");
	}

	/**
	 * A server-level request has no patient to pick a partition from, and a REST client can't name all partitions
	 * in this mode, so $expunge must cover every partition, as $export does.
	 */
	@Test
	void testExpunge_systemLevelDeletedResources_expungesPatientCompartments() {
		// setup
		myStorageSettings.setExpungeEnabled(true);
		createPatientA();
		createObservationB();
		IIdType observationId = new IdType("Observation/B");
		myObservationDao.delete(observationId, mySrd);
		Parameters input = new Parameters();
		input.addParameter(ProviderConstants.OPERATION_EXPUNGE_PARAM_EXPUNGE_DELETED_RESOURCES, true);

		// execute
		myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPUNGE).post(input).assertStatus(200);

		// verify
		assertThatThrownBy(() -> myObservationDao.read(observationId, mySrd))
			.isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void testExpunge_systemLevelExpungeEverything_expungesPatientCompartments() {
		// setup
		myStorageSettings.setExpungeEnabled(true);
		myStorageSettings.setAllowMultipleDelete(true);
		createPatientA();
		Parameters input = new Parameters();
		input.addParameter(ProviderConstants.OPERATION_EXPUNGE_PARAM_EXPUNGE_EVERYTHING, true);

		// execute
		myServer.fhirRequest("/" + ProviderConstants.OPERATION_EXPUNGE).post(input).assertStatus(200);

		// verify
		assertThatThrownBy(() -> myPatientDao.read(new IdType("Patient/A"), mySrd))
			.isInstanceOf(ResourceNotFoundException.class);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testSyntheaLoad(boolean theSplitTransaction) throws IOException {

		if (theSplitTransaction) {
			registerInterceptor(new MyTransactionSplitInterceptor());
		}

		// given
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		// Load the Synthea supporting bundles
		TransactionUtil.TransactionResponse hospitalParsedResponse;
		hospitalParsedResponse = performTransactionAndParseResponse(loadResourceFromClasspath(Bundle.class, "transaction-bundles/synthea/hospitalInformation1743689610792.json"));
		IIdType locationId = hospitalParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Location")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();
		TransactionUtil.TransactionResponse practitionerParsedResponse = performTransactionAndParseResponse(loadResourceFromClasspath(Bundle.class, "transaction-bundles/synthea/practitionerInformation1743689610792.json"));
		IIdType practitionerId = practitionerParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Practitioner")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();

		// when
		myCaptureQueriesListener.clear();
		TransactionUtil.TransactionResponse mainParsedResponse = performTransactionAndParseResponse(loadResourceFromClasspath(Bundle.class, "transaction-bundles/synthea/Sherise735_Zofia65_Swaniawski813_e0f7758e-a749-4357-858c-53e1db808e37.json"));

		// verify
		// This bundle contains 517 resources. The split path pays one extra select: references to
		// resources committed by an earlier sub-bundle must be identity-checked in the database.
		assertEquals(theSplitTransaction ? 27 : 26, myCaptureQueriesListener.countSelectQueries());
		// this is so high because we limit Hibernate to batches of 30 rows.
		if (theSplitTransaction) {
			assertEquals(326, myCaptureQueriesListener.getInsertQueries().size());
			assertEquals(9379, myCaptureQueriesListener.countInsertQueries());
			assertEquals(36, myCaptureQueriesListener.getUpdateQueries().size());
			assertEquals(1016, myCaptureQueriesListener.countUpdateQueries());
			assertEquals(0, myCaptureQueriesListener.countDeleteQueries());
			assertEquals(2, myCaptureQueriesListener.countCommits());
		} else {
			assertEquals(319, myCaptureQueriesListener.getInsertQueries().size());
			assertEquals(9379, myCaptureQueriesListener.countInsertQueries());
			assertEquals(35, myCaptureQueriesListener.getUpdateQueries().size());
			assertEquals(1016, myCaptureQueriesListener.countUpdateQueries());
			assertEquals(0, myCaptureQueriesListener.countDeleteQueries());
			assertEquals(1, myCaptureQueriesListener.countCommits());
		}

		IIdType patientId = mainParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Patient")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();
		IIdType encounterId = mainParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Encounter")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();
		IIdType observationId = mainParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Observation")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();
		IIdType medicationId = mainParsedResponse.getStorageOutcomes().stream().filter(t -> t.getTargetId().getResourceType().equals("Medication")).findFirst().orElseThrow().getTargetId().toUnqualifiedVersionless();

		int patientPartition = getResourcePartition(patientId);
		assertThat(patientPartition).isGreaterThan(0);
		assertResourceIsInPartition(patientPartition, encounterId);
		assertResourceIsInPartition(patientPartition, observationId);
		assertResourceIsInPartition(-1, medicationId);
		assertResourceIsInPartition(-1, locationId);
		assertResourceIsInPartition(-1, practitionerId);
	}

	private void assertResourceIsInPartition(int theExpectedPartitionId, IIdType theResourceId) {
		assert theResourceId != null;
		assert theResourceId.hasResourceType();
		assert theResourceId.hasIdPart();

		runInTransaction(() -> {
			ResourceTable table = myResourceTableDao.findByTypeAndFhirId(theResourceId.getResourceType(), theResourceId.getIdPart()).orElseThrow();
			assertEquals(theExpectedPartitionId, Objects.requireNonNull(table.getPartitionId().getPartitionId()).intValue());
		});
	}

	/**
	 * Extracts partition IDs from a PARTITION_ID IN (...) clause in a SQL string.
	 */
	private List<Integer> parseMultiplePartitionIdsFromSqlInClause(String theSql) {
		Matcher matcher = PARTITION_ID_IN_PATTERN.matcher(theSql);
		assertThat(matcher.find()).as("Expected PARTITION_ID IN (...) in SQL: " + theSql).isTrue();
		return Arrays.stream(matcher.group(1).split(","))
			.map(String::trim)
			.map(s -> s.replace("'", ""))
			.map(Integer::parseInt)
			.toList();
	}

	private int getResourcePartition(IIdType theResourceId) {
		return runInTransaction(() -> {
			ResourceTable entity = myResourceTableDao.findByTypeAndFhirId(theResourceId.getResourceType(), theResourceId.getIdPart()).orElseThrow();
			return entity.getPartitionId().getPartitionId();
		});
	}

	@Nonnull
	private TransactionUtil.TransactionResponse performTransactionAndParseResponse(Bundle request) {
		Bundle response = assertDoesNotThrow(() -> myServer.getFhirClient().transaction().withBundle(request).execute());
		return TransactionUtil.parseTransactionResponse(myFhirContext, request, response);
	}

	@Test
	void testIdReferenceToDefaultPartition_resolvesWithoutError() {
		// given
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		IIdType practitionerId = createPractitioner();
		Patient patient = buildResource(Patient.class,
			withReference("generalPractitioner", practitionerId));

		// when
		assertDoesNotThrow(() -> myServer.getFhirClient().create().resource(patient).execute());
	}


	@Test
	void testLoadBundle_resourceInCompartmentReferencesExistingNonCompartmentResource() {
		// given
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		IParser parser = myFhirContext.newJsonParser();

		// an organization
		IIdType orgId = createOrganization(withIdentifier("https://example.com/ns", "123"));
		logAllResources();

		// and a bundle with a Patient and linked Encounter
		Patient patient = buildResource(
			Patient.class,
			withIdentifier("https://example.com/ns", "456"));
		Encounter encounter = buildResource(
			Encounter.class,
			withSubject("urn:uuid:59cda086-4763-4ef0-8e36-8c90058686ea"),
			// that refers to the existing organization
			withReference("serviceProvider", orgId)
		);

		Bundle bundle = new BundleBuilder(myFhirContext)
			.addTransactionCreateEntry(patient, "urn:uuid:59cda086-4763-4ef0-8e36-8c90058686ea").andThen()
			.addTransactionCreateEntry(encounter).andThen()
			.getBundleTyped();

		// when processed
		// Warning: this is weird.
		// It works going through the server, but not through the dao without this parser dance.
		// The parser is stitching the resources into the references during parsing, and we need this to allow a server-assigned UUID.
		bundle = parser.parseResource(Bundle.class, parser.encodeResourceToString(bundle));
		Bundle outcomes = mySystemDao.transaction(mySrd, bundle);

		// then
		String patientId = outcomes.getEntry().get(0).getId();
		//
		Bundle search = myServer.getFhirClient().search().forResource("Encounter").where(Encounter.PATIENT.hasId(patientId)).and(Encounter.SERVICE_PROVIDER.hasId(orgId)).returnBundle(Bundle.class).execute();
		assertEquals(1, search.getEntry().size(), "we find the Encounter linked to the organization and the patient");
	}


	/**
	 * Searching for Organization via DAO with a SystemRequestDetails that has
	 * a blank tenant ID should work in PATIENT_ID partition mode (unnamed).
	 * The blank tenant ID should not bypass the interceptor chain and cause
	 * "Partition IDs have not been set".
	 */
	@Test
	public void testSearchOrganization_withBlankTenantId_shouldReturnDefaultPartition() {
		// Create an Organization in the default partition
		Organization org = new Organization();
		org.setId("Organization/ORG1");
		org.setName("Test Org");
		org.addIdentifier().setSystem("http://example.com").setValue("ORG1");
		myOrganizationDao.update(org, mySrd);

		// Search using a SystemRequestDetails with blank tenant ID
		SystemRequestDetails blankTenantRequest = new SystemRequestDetails();
		blankTenantRequest.setTenantId("");

		SearchParameterMap searchMap = new SearchParameterMap()
				.add(Organization.SP_IDENTIFIER, new TokenParam("http://example.com", "ORG1"))
				.setLoadSynchronous(true);

		// This should NOT throw "HAPI-2223: Partition IDs have not been set"
		IBundleProvider result = myOrganizationDao.search(searchMap, blankTenantRequest);
		assertThat(result.size()).isEqualTo(1);
	}


	@SafeVarargs
	static Consumer<Bundle> bundleAssert(int theExpectedSize, Consumer<Bundle> ...theOtherAssertions) {
		return theBundle -> {
			assertThat(theBundle.getEntry()).size().isEqualTo(theExpectedSize);
			for (Consumer<Bundle> theAssertion : theOtherAssertions) {
				theAssertion.accept(theBundle);
			}
		};
	}

	// -----------------------------------------------------------------------
	// Per-entry assertion infrastructure for testTransaction_allReferenceScenarios
	// (the ExpectedEntry model + factories live in PatientIdPartitionReferenceScenarios)
	// -----------------------------------------------------------------------

	/**
	 * Drives per-entry assertions for {@code testTransaction_allReferenceScenarios}.
	 * <ul>
	 *   <li>Entry count matches {@code theExpectedEntries.size()}</li>
	 *   <li>For each entry (in input order): resource type, HTTP status, OO code, partition</li>
	 * </ul>
	 */
	private void assertReferenceScenario(Bundle theResultBundle, List<ExpectedEntry> theExpectedEntries) {
		assertThat(theResultBundle.getEntry())
				.as("response entry count")
				.hasSize(theExpectedEntries.size());

		for (int i = 0; i < theExpectedEntries.size(); i++) {
			ExpectedEntry expected = theExpectedEntries.get(i);
			Bundle.BundleEntryResponseComponent response = theResultBundle.getEntry().get(i).getResponse();

			// Type: parse location to verify resource type
			String location = response.getLocation();
			assertThat(location).as("entry[%d] location must not be blank", i).isNotBlank();
			IIdType resourceId = new IdType(location).toUnqualifiedVersionless();
			assertThat(resourceId.getResourceType())
					.as("entry[%d] resource type (location=%s)", i, location)
					.isEqualTo(expected.resourceType());

			// HTTP status: created-class codes → 201, everything else → 200
			String expectedStatusPrefix = isCreatedOutcome(expected.outcome()) ? "201" : "200";
			assertThat(response.getStatus())
					.as("entry[%d] HTTP status for %s/%s", i, expected.resourceType(), expected.outcome())
					.startsWith(expectedStatusPrefix);

			// OperationOutcome: the primary issue must be indistinguishable from a natively produced one
			OperationOutcome oo = (OperationOutcome) response.getOutcome();
			assertThat(oo).as("entry[%d] must have an OperationOutcome", i).isNotNull();
			assertThat(oo.getIssue()).as("entry[%d] OO must have at least one issue", i).isNotEmpty();
			OperationOutcome.OperationOutcomeIssueComponent issue = oo.getIssueFirstRep();
			assertThat(issue.getSeverity())
					.as("entry[%d] issue severity", i)
					.isEqualTo(OperationOutcome.IssueSeverity.INFORMATION);
			assertThat(issue.getCode())
					.as("entry[%d] issue code", i)
					.isEqualTo(OperationOutcome.IssueType.INFORMATIONAL);
			Coding coding = issue.getDetails().getCodingFirstRep();
			assertThat(coding.getSystem())
					.as("entry[%d] StorageResponseCode system", i)
					.isEqualTo(expected.outcome().getSystem());
			assertThat(coding.getCode())
					.as("entry[%d] OperationOutcome StorageResponseCode for %s", i, expected.resourceType())
					.isEqualTo(expected.outcome().name());
			assertThat(coding.getDisplay())
					.as("entry[%d] StorageResponseCode display", i)
					.isEqualTo(expected.outcome().getDisplay());
			assertThat(issue.getDiagnostics())
					.as("entry[%d] diagnostics must name the versioned id, like a native outcome", i)
					.contains(new IdType(location).toUnqualified().getValue());
			assertThat(issue.getDiagnostics())
					.as("entry[%d] diagnostics must not leak unformatted message arguments", i)
					.doesNotContain("{0}")
					.doesNotContain("{1}");

			// Auto-created placeholder reporting
			List<OperationOutcome.OperationOutcomeIssueComponent> placeholderIssues = oo.getIssue().stream()
					.filter(t -> StorageResponseCodeEnum.AUTOMATICALLY_CREATED_PLACEHOLDER_RESOURCE
							.name()
							.equals(t.getDetails().getCodingFirstRep().getCode()))
					.toList();
			if (expected.createdPlaceholderType() == null) {
				assertThat(placeholderIssues)
						.as("entry[%d] must not report an auto-created placeholder", i)
						.isEmpty();
			} else {
				assertThat(placeholderIssues)
						.as("entry[%d] must report exactly one auto-created placeholder", i)
						.hasSize(1);
				IdType placeholderId = (IdType) placeholderIssues
						.get(0)
						.getExtensionByUrl(HapiExtensions.EXTENSION_PLACEHOLDER_ID)
						.getValue();
				assertThat(placeholderId.getResourceType())
						.as("entry[%d] placeholder type", i)
						.isEqualTo(expected.createdPlaceholderType());
				// The created placeholder must co-locate with the entry that referenced it.
				assertResourceIsInPartition(
						getResourcePartition(resourceId), placeholderId.toUnqualifiedVersionless());
				// A Patient placeholder is a compartment owner created under its own minted id, so it
				// must additionally land in that id's compartment (co-location alone would also pass
				// with both resources consistently misplaced).
				if ("Patient".equals(expected.createdPlaceholderType())) {
					assertResourceIsInPartition(
							PatientIdPartitionInterceptor.defaultPartitionAlgorithm(placeholderId.getIdPart()),
							placeholderId.toUnqualifiedVersionless());
				}
			}

			// Partition
			switch (expected.partitionExpectation()) {
				case EXACT -> assertResourceIsInPartition(expected.expectedPartition(), resourceId);
				case SAME_AS_ENTRY -> {
					String otherLocation = theResultBundle
							.getEntry()
							.get(expected.samePartitionAsEntryIndex())
							.getResponse()
							.getLocation();
					IIdType otherId = new IdType(otherLocation).toUnqualifiedVersionless();
					assertResourceIsInPartition(getResourcePartition(otherId), resourceId);
				}
				case OWN_ID -> assertResourceIsInPartition(
						PatientIdPartitionInterceptor.defaultPartitionAlgorithm(resourceId.getIdPart()), resourceId);
				case OWN_SUBJECT -> {
					IIdType subjectId = readStoredSubject(resourceId);
					assertThat(subjectId.getResourceType())
							.as("entry[%d] (%s) stored subject must reference a Patient", i, resourceId)
							.isEqualTo("Patient");
					assertResourceIsInPartition(
							PatientIdPartitionInterceptor.defaultPartitionAlgorithm(subjectId.getIdPart()), resourceId);
				}
			}
		}
	}




	@Test
	void testTransaction_organizationInlineMatchUrlUnmatched_placeholderInDefaultPartition() {
		setupOrganizationReferenceFixture();

		Observation obs = executeAndReadObservation(
			organizationBundle("Organization?identifier=org-sys|danglingOrg"));

		IIdType placeholderOrgId = new IdType(obs.getPerformerFirstRep().getReference());
		assertThat(placeholderOrgId.getResourceType()).isEqualTo("Organization");
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, placeholderOrgId);
		assertResourceIsInPartition(
			PatientIdPartitionInterceptor.defaultPartitionAlgorithm("pat1"),
			obs.getIdElement().toUnqualifiedVersionless());
		Organization placeholderOrg = myOrganizationDao.read(placeholderOrgId, mySrd);
		assertThat(placeholderOrg.getExtensionByUrl(HapiExtensions.EXT_RESOURCE_PLACEHOLDER)).isNotNull();
	}

	@Test
	void testTransaction_organizationInlineMatchUrlMatched_referencesExistingOrganization() {
		setupOrganizationReferenceFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Observation obs = executeAndReadObservation(
			organizationBundle("Organization?identifier=org-sys|existingOrg"));

		assertThat(obs.getPerformerFirstRep().getReference()).isEqualTo("Organization/orgFix");
		Map<String, Integer> expectedCounts = new HashMap<>(countsBeforeTransaction);
		expectedCounts.merge("Observation", 1, Integer::sum);
		assertThat(countResourcesByType()).isEqualTo(expectedCounts);
	}

	@Test
	void testTransaction_organizationDirectReferenceUnmatched_placeholderInDefaultPartition() {
		setupOrganizationReferenceFixture();

		Observation obs = executeAndReadObservation(organizationBundle("Organization/org-dangling"));

		assertThat(obs.getPerformerFirstRep().getReference()).isEqualTo("Organization/org-dangling");
		assertResourceIsInPartition(ALTERNATE_DEFAULT_ID, new IdType("Organization/org-dangling"));
		Organization placeholderOrg = myOrganizationDao.read(new IdType("Organization/org-dangling"), mySrd);
		assertThat(placeholderOrg.getExtensionByUrl(HapiExtensions.EXT_RESOURCE_PLACEHOLDER)).isNotNull();
	}

	// Created by Claude Fable 5
	private void setupOrganizationReferenceFixture() {
		setupReferenceScenarioFixture();
		myPartitionSettings.setAllPartitionSearchSupported(true);
		myPartitionSettings.setAllowReferencesAcrossPartitions(
			PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		createOrganization(withId("orgFix"), withIdentifier("org-sys", "existingOrg"));
	}

	// Created by Claude Fable 5
	private static String organizationBundle(String thePerformerReference) {
		return """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [ {
					"resource" : {
						"resourceType" : "Observation",
						"identifier" : [ { "system" : "observation-system", "value" : "obsWithOrgRef" } ],
						"subject" : { "reference" : "Patient/pat1" },
						"performer" : [ { "reference" : "%s" } ]
					},
					"request" : { "method" : "POST", "url" : "Observation" }
				} ]
			}
			"""
			.formatted(thePerformerReference);
	}

	// Created by Claude Fable 5
	private Observation executeAndReadObservation(String theBundleJson) {
		Bundle response = mySystemDao.transaction(
			mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, theBundleJson));
		assertThat(response.getEntry()).hasSize(1);
		return myObservationDao.read(
			new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless(), mySrd);
	}

	/** Reads the stored resource and returns its subject reference. */
	// Created by Claude Fable 5
	private IIdType readStoredSubject(IIdType theResourceId) {
		IBaseResource resource =
				myDaoRegistry.getResourceDao(theResourceId.getResourceType()).read(theResourceId, mySrd);
		IBaseReference subject =
				myFhirContext.newTerser().getSingleValueOrNull(resource, "subject", IBaseReference.class);
		assertThat(subject).as("%s must have a subject", theResourceId).isNotNull();
		return subject.getReferenceElement();
	}

	private static boolean isCreatedOutcome(StorageResponseCodeEnum theCode) {
		return switch (theCode) {
			case SUCCESSFUL_CREATE,
				 SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH,
				 SUCCESSFUL_UPDATE_AS_CREATE,
				 SUCCESSFUL_UPDATE_NO_CONDITIONAL_MATCH -> true;
			default -> false;
		};
	}

	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionReferenceScenarios.class)
	void testTransaction_allReferenceScenarios(
			boolean theSupportsAllPartitionSearch,
			String theComment,
			String theBundle,
			String theExplanation,
			List<ExpectedEntry> theExpectedEntries) {
		myPartitionSettings.setAllPartitionSearchSupported(theSupportsAllPartitionSearch);
		runReferenceScenario(theComment, theBundle, theExplanation, theExpectedEntries);
	}

	/**
	 * Without all-partition search support the transaction machinery cannot defer unroutable entries to an
	 * all-partitions write transaction ({@code BaseTransactionProcessor} gates the Msg-1321/1326 deferral on
	 * the flag), so scenarios that depend on pre-fetch resolution or hook-minted ids are rejected wholesale.
	 */
	// Created by Claude Fable 5
	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionReferenceScenarios.RejectedWithoutAllPartitionSearch.class)
	void testTransaction_allReferenceScenarios_rejectedWithoutAllPartitionSearch(
			String theComment, String theBundle, String theExplanation, String theExpectedError) {
		myPartitionSettings.setAllPartitionSearchSupported(false);
		setupReferenceScenarioFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, theBundle);
		ourLog.info("Test case: {}", theComment);
		ourLog.info("Scenario explanation (with all-partition search): {}", theExplanation);

		assertThatThrownBy(() -> mySystemDao.transaction(mySrd, requestBundle))
			.isInstanceOf(BaseServerResponseException.class)
			.hasMessage(theExpectedError);
		// Nothing from the rejected bundle persisted — only the fixture resources exist.
		assertThat(countResourcesByType()).isEqualTo(countsBeforeTransaction);
	}

	// Created by Claude Fable 5
	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionReferenceScenarios.RejectedWithAllPartitionSearch.class)
	void testTransaction_allReferenceScenarios_rejectedWithAllPartitionSearch(
			String theComment, String theBundle, String theExplanation, String theExpectedError) {
		myPartitionSettings.setAllPartitionSearchSupported(true);
		setupReferenceScenarioFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, theBundle);
		ourLog.info("Test case: {}", theComment);
		ourLog.info("Scenario explanation: {}", theExplanation);

		assertThatThrownBy(() -> mySystemDao.transaction(mySrd, requestBundle))
			.isInstanceOf(BaseServerResponseException.class)
			.hasMessage(theExpectedError);
		// Nothing from the rejected bundle persisted — only the fixture resources exist.
		assertThat(countResourcesByType()).isEqualTo(countsBeforeTransaction);
	}

	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionCrossPartitionScenarios.class)
	void testTransaction_crossPartitionReferenceScenarios(
			PartitionSettings.CrossPartitionReferenceMode theMode,
			String theComment,
			String theBundle,
			String theExplanation,
			List<ExpectedEntry> theExpectedEntries) {
		myPartitionSettings.setAllowReferencesAcrossPartitions(theMode);
		runReferenceScenario(theComment, theBundle, theExplanation, theExpectedEntries);
	}

	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionNormalizerOffScenarios.Accepted.class)
	void testTransaction_normalizerOffScenarios(
			String theComment, String theBundle, String theExplanation, List<ExpectedEntry> theExpectedEntries) {
		setupNormalizerOffFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, theBundle);
		ourLog.info("Test case: {}", theComment);
		ourLog.info("Scenario explanation: {}", theExplanation);

		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);
		ourLog.info("Response bundle:\n{}", myFhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(resultBundle));

		assertNotNull(resultBundle);
		assertReferenceScenario(resultBundle, theExpectedEntries);
		assertNoStrayResources(countsBeforeTransaction, theExpectedEntries);
	}

	@ParameterizedTest
	@ArgumentsSource(PatientIdPartitionNormalizerOffScenarios.Rejected.class)
	void testTransaction_normalizerOffScenarios_rejected(String theComment, String theBundle, String theExpectedError) {
		setupNormalizerOffFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, theBundle);
		ourLog.info("Test case: {}", theComment);

		// Prefix match: the 1094 path suffix depends on which reference search param is extracted first.
		assertThatThrownBy(() -> mySystemDao.transaction(mySrd, requestBundle))
			.isInstanceOf(BaseServerResponseException.class)
			.hasMessageStartingWith(theExpectedError);
		// Nothing from the failed bundle persisted — only the fixture resources exist.
		assertThat(countResourcesByType()).isEqualTo(countsBeforeTransaction);
	}

	// Created by Claude Fable 5
	@Test
	public void testTransaction_splitIntoSubTransactions_responseFinalizedFiresOnceWithAggregatedResponse() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		registerInterceptor(new MyTransactionSplitInterceptor());

		String practitionerFullUrl = IdType.newRandomUuid().getValue();
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionCreateEntry(
			buildPractitioner(withIdentifier("http://practitioner", "1")),
			practitionerFullUrl
		);
		bb.addTransactionCreateEntry(buildPatient(
			withIdentifier("http://patient", "1"),
			withReference("generalPractitioner", practitionerFullUrl)
		));

		AtomicInteger finalizedCount = new AtomicInteger();
		AtomicInteger assembledCount = new AtomicInteger();
		AtomicReference<IBaseBundle> finalizedBundle = new AtomicReference<>();
		IAnonymousInterceptor finalized = (thePointcut, theArgs) -> {
			finalizedCount.incrementAndGet();
			finalizedBundle.set(theArgs.get(TransactionResponseFinalizedDetails.class).getResponseBundle());
		};
		IAnonymousInterceptor assembled = (thePointcut, theArgs) -> assembledCount.incrementAndGet();
		myInterceptorRegistry.registerAnonymousInterceptor(Pointcut.STORAGE_TRANSACTION_RESPONSE_FINALIZED, finalized);
		myInterceptorRegistry.registerAnonymousInterceptor(Pointcut.STORAGE_TRANSACTION_RESPONSE_ASSEMBLED, assembled);
		try {
			Bundle response = mySystemDao.transaction(mySrd, bb.getBundleTyped());

			// The split interceptor slices the bundle into two sub-transactions (ancillary + patient),
			// each firing ASSEMBLED; FINALIZED fires once, with the aggregated response the caller receives.
			assertEquals(2, assembledCount.get());
			assertEquals(1, finalizedCount.get());
			assertThat(finalizedBundle.get()).isSameAs(response);
			assertThat(response.getEntry()).hasSize(2);
		} finally {
			myInterceptorRegistry.unregisterInterceptor(finalized);
			myInterceptorRegistry.unregisterInterceptor(assembled);
		}
	}

	// Created by Claude Fable 5
	@Test
	public void testBatch_entryWithUnresolvableInlineMatchUrl_notNormalized() {
		// The server processes each batch entry as its own single-entry "transaction" bundle. Those
		// server-constructed sub-requests must NOT be normalized (master parity): if the normalizer ran,
		// it would mint a synthetic conditional create for the match URL and the entry would succeed,
		// creating a patient the client never asked for.
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		Bundle batch = new Bundle();
		batch.setType(Bundle.BundleType.BATCH);
		Observation obs = new Observation();
		obs.getSubject().setReference("Patient?identifier=old-sys|no-such-patient");
		batch.addEntry().setResource(obs).getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Observation");

		Bundle response = mySystemDao.transaction(mySrd, batch);

		assertThat(response.getEntry()).hasSize(1);
		assertThat(response.getEntry().get(0).getResponse().getStatus()).startsWith("405");
		assertPatientCountInDatabase(0);
	}

	// Created by Claude Fable 5
	@Test
	void testBatch_createObservationWithDirectReference_routedToCompartment() {
		createPatient(withId("pat1"), withIdentifier("old-sys", "existingPat1Ident1"));

		Bundle batch = new Bundle();
		batch.setType(Bundle.BundleType.BATCH);
		Observation obs = new Observation();
		obs.getSubject().setReference("Patient/pat1");
		batch.addEntry().setResource(obs).getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Observation");

		Bundle response = mySystemDao.transaction(mySrd, batch);

		// Each batch entry runs as its own server-constructed sub-transaction; compartment routing still applies.
		assertThat(response.getEntry()).hasSize(1);
		assertThat(response.getEntry().get(0).getResponse().getStatus()).startsWith("201");
		IIdType obsId = new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless();
		assertResourceIsInPartition(getResourcePartition(new IdType("Patient/pat1")), obsId);
	}

	// Created by Claude Fable 5
	@Test
	void testTransaction_conditionalDeletePatient_deletesInCompartment() {
		createPatient(withId("A"), withIdentifier("http://acme", "A1"), withActiveTrue());

		String bundle = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{ "request" : { "method" : "DELETE", "url" : "Patient?identifier=http://acme|A1" } }
				]
			}
			""";
		Bundle response = mySystemDao.transaction(mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));

		assertThat(response.getEntry().get(0).getResponse().getStatus()).startsWith("204");
		assertGone("Patient/A");
	}

	// Created by Claude Fable 5
	@Test
	void testTransaction_patchEntryOnCompartmentResource() {
		createPatient(withId("A"), withActiveTrue());
		createObservation(withId("O"), withSubject("Patient/A"), withStatus("final"));

		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.insert()
			.path("Observation.identifier")
			.index(0)
			.value(new Identifier().setSystem("http://foo").setValue("123"));
		BundleBuilder bb = new BundleBuilder(myFhirContext);
		bb.addTransactionFhirPatchEntry(new IdType("Observation/O"), patchBuilder.build());

		mySystemDao.transaction(mySrd, bb.getBundleTyped());

		Observation actual = myObservationDao.read(new IdType("Observation/O"), mySrd);
		assertEquals("123", actual.getIdentifier().get(0).getValue());
		assertResourceIsInPartition(PATIENT_A_COMPARTMENT_ID, new IdType("Observation/O"));
	}

	/**
	 * Synthetic dedup keys on the raw match URL string, not on the patient it may describe: two distinct
	 * inline match URLs that a human would read as "the same new person" mint two synthetic conditional
	 * creates, so two patients are created and each observation follows its own.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_twoDistinctInlineMatchUrlsForSameNewPatient_createsTwoPatients() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsDistinctA"} ],
							"subject" : { "reference" : "Patient?identifier=sys-a|same-person" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}, {
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsDistinctB"} ],
							"subject" : { "reference" : "Patient?identifier=sys-b|same-person" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}
				]
			}
			""";
		Bundle response = mySystemDao.transaction(mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));

		assertReferenceScenario(response, List.of(
			inCompartmentOfOwnSubject("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE)
					.reportingCreatedPlaceholder("Patient"),
			inCompartmentOfOwnSubject("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE)
					.reportingCreatedPlaceholder("Patient")));
		assertPatientCountInDatabase(2);

		Observation obsA = myObservationDao.read(
			new IdType(response.getEntry().get(0).getResponse().getLocation()).toUnqualifiedVersionless(), mySrd);
		Observation obsB = myObservationDao.read(
			new IdType(response.getEntry().get(1).getResponse().getLocation()).toUnqualifiedVersionless(), mySrd);
		assertThat(obsA.getSubject().getReference()).isNotEqualTo(obsB.getSubject().getReference());
	}

	/**
	 * An unconditional in-bundle patient never shadows the store: the inline match URL resolves to the
	 * existing patient (the synthetic conditional create no-ops on it), the POST twin is created as a
	 * separate duplicate-identifier patient, and the observation follows the existing patient — the same
	 * linkage this bundle produces outside patient id partition mode.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_unconditionalTwinWithInlineMatchUrl_existingPatient_referencesExistingNotTwin() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		myPartitionSettings.setAllPartitionSearchSupported(true);
		createPatient(withId("pat1"), withIdentifier("old-sys", "existingPat1Ident1"));

		String bundle = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"resource" : {
							"resourceType" : "Patient",
							"identifier" : [ { "system" : "old-sys", "value" : "existingPat1Ident1"} ]
						},
						"request" : { "method" : "POST", "url" : "Patient"}
					}, {
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsShadow"} ],
							"subject" : { "reference" : "Patient?identifier=old-sys|existingPat1Ident1" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}
				]
			}
			""";
		Bundle response = mySystemDao.transaction(mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));

		assertReferenceScenario(response, List.of(
			inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE),
			inCompartmentOf("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE, "pat1")));
		assertPatientCountInDatabase(2);

		String newPatientId = new IdType(response.getEntry().get(0).getResponse().getLocation())
			.toUnqualifiedVersionless().getValue();
		Observation obs = myObservationDao.read(
			new IdType(response.getEntry().get(1).getResponse().getLocation()).toUnqualifiedVersionless(), mySrd);
		assertThat(obs.getSubject().getReference()).isEqualTo("Patient/pat1").isNotEqualTo(newPatientId);
	}

	/**
	 * A conditional Patient write whose match URL is non-token resolves in pre-fetch as "matched, id unknowable"
	 * ({@code PatientIdPartitionInterceptor}'s matched-without-reverse-mapped-id branch), so the hook leaves the
	 * entry untouched. The match URL is instead resolved when the write reaches the DAO, and the matched Patient
	 * is updated in place, in its own compartment.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_matchedNonTokenConditionalPatientUrl_updatesInPlace() {
		// setup
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		createPatient(withId("patSmith"), withFamily("Smith"));

		String alone = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"resource" : { "resourceType" : "Patient", "name" : [ { "family" : "Smith" } ] },
						"request" : { "method" : "PUT", "url" : "Patient?family=Smith" }
					}
				]
			}
			""";

		// execute
		Bundle aloneResponse = mySystemDao.transaction(
			mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, alone));

		// verify
		IIdType aloneId = new IdType(aloneResponse.getEntry().get(0).getResponse().getLocation())
			.toUnqualifiedVersionless();
		assertThat(aloneId.getValue()).isEqualTo("Patient/patSmith");
		assertPatientCountInDatabase(1);
		assertResourceIsInPartition(PatientIdPartitionInterceptor.defaultPartitionAlgorithm("patSmith"), aloneId);
	}

	/**
	 * Leaving a matched non-token conditional Patient entry untouched means the hook registers no id
	 * substitution for it. Another entry referencing that Patient by urn therefore keeps its placeholder subject
	 * and is rejected for having nothing that places it in a Patient compartment — whether the Patient entry is a
	 * conditional PUT or a conditional POST. Resolving the match at the DAO comes too late to help, since POSTs
	 * process before PUTs and the resolved id is never published to the bundle's reference substitutions.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_urnReferencerToNonTokenConditionalPatient_rejected() {
		// setup
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		createPatient(withId("patSmith"), withFamily("Smith"));

		String withUrnReferencer = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"fullUrl" : "urn:uuid:aaaa1111-1111-1111-1111-111111111111",
						"resource" : { "resourceType" : "Patient", "name" : [ { "family" : "Smith" } ] },
						"request" : { "method" : "PUT", "url" : "Patient?family=Smith" }
					}, {
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsWithUrnRef"} ],
							"subject" : { "reference" : "urn:uuid:aaaa1111-1111-1111-1111-111111111111" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}
				]
			}
			""";
		// execute & verify - the referenced Patient entry is a conditional PUT
		assertThatThrownBy(() -> mySystemDao.transaction(
				mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, withUrnReferencer)))
			.isInstanceOf(MethodNotAllowedException.class)
			.hasMessage("HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment");

		String ifNoneExistVariant = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"fullUrl" : "urn:uuid:cccc3333-3333-3333-3333-333333333333",
						"resource" : { "resourceType" : "Patient", "name" : [ { "family" : "Smith" } ] },
						"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?family=Smith" }
					}, {
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsWithUrnRef"} ],
							"subject" : { "reference" : "urn:uuid:cccc3333-3333-3333-3333-333333333333" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}
				]
			}
			""";
		// execute & verify - the referenced Patient entry is a conditional POST
		assertThatThrownBy(() -> mySystemDao.transaction(
				mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, ifNoneExistVariant)))
			.isInstanceOf(MethodNotAllowedException.class)
			.hasMessage("HAPI-1326: Resource of type Observation has no values placing it in the Patient compartment");

		// Rejections roll back cleanly: only the fixture patient exists.
		assertPatientCountInDatabase(1);
	}

	/**
	 * The unmatched counterpart works: pre-fetch reports "no match", so the hook's mint branch assigns a
	 * UUID, keeps the entry conditional, and substitutes the urn subject — the pair lands co-located.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_unmatchedNonTokenConditionalPatientUrl_createsViaMintedId() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle = """
			{ "resourceType" : "Bundle", "type" : "transaction",
				"entry" : [
					{
						"fullUrl" : "urn:uuid:bbbb2222-2222-2222-2222-222222222222",
						"resource" : { "resourceType" : "Patient", "name" : [ { "family" : "Nobody" } ] },
						"request" : { "method" : "PUT", "url" : "Patient?family=Nobody" }
					}, {
						"resource" : {
							"resourceType" : "Observation",
							"identifier" : [ { "system" : "observation-system", "value" : "obsWithUrnRef"} ],
							"subject" : { "reference" : "urn:uuid:bbbb2222-2222-2222-2222-222222222222" }
						},
						"request" : { "method" : "POST", "url" : "Observation"}
					}
				]
			}
			""";
		Bundle response = mySystemDao.transaction(mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));

		assertReferenceScenario(response, List.of(
			inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_UPDATE_NO_CONDITIONAL_MATCH),
			inSamePartitionAsEntry("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE, 0)));
	}






	/**
	 * Same fixture as {@link #runReferenceScenario} except {@code autoCreatePlaceholderReferenceTargets} stays
	 * {@code false}, which keeps the {@code TransactionBundleNormalizer} disabled. All-partition search is
	 * enabled because without the normalizer, inline match URLs resolve only through the pre-fetch search.
	 */
	// Created by Claude Fable 5
	private void setupNormalizerOffFixture() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(false);
		myPartitionSettings.setAllPartitionSearchSupported(true);
		PatientIdPartitionNormalizerOffScenarios.createTestFixture(this);
	}

	// Created by Claude Fable 5
	private void setupReferenceScenarioFixture() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		PatientIdPartitionReferenceScenarios.createTestFixture(this);
	}

	// Created by Claude Fable 5
	private void runReferenceScenario(
			String theComment, String theBundle, String theExplanation, List<ExpectedEntry> theExpectedEntries) {
		setupReferenceScenarioFixture();
		Map<String, Integer> countsBeforeTransaction = countResourcesByType();

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, theBundle);
		ourLog.info("Test case: {}", theComment);
		ourLog.info("Scenario explanation: {}", theExplanation);
		ourLog.info("Request bundle:\n{}", myFhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(requestBundle));

		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);
		ourLog.info("Response bundle:\n{}", myFhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(resultBundle));

		assertNotNull(resultBundle);
		assertReferenceScenario(resultBundle, theExpectedEntries);
		assertNoStrayResources(countsBeforeTransaction, theExpectedEntries);
	}

	/**
	 * Two conditional creates with the same match URL in one bundle: the duplicate is consolidated onto the first
	 * entry and silently dropped from the response — the canonical semantics of
	 * {@code BaseTransactionProcessor#consolidateDuplicateConditionals} (cf.
	 * {@code FhirSystemDaoR4Test#testTransactionWithDuplicateConditionalCreates}). Exactly one patient is created.
	 */
	@Test
	void testTransaction_duplicateConditionalCreateInBundle_dedup() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "duplicate"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|duplicate"}
						}, {
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "duplicate"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|duplicate"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);

		assertReferenceScenario(
				resultBundle,
				List.of(inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH)));
		assertPatientCountInDatabase(1);
	}

	/**
	 * Same as {@link #testTransaction_duplicateConditionalCreateInBundle_dedup} but with conditional PUTs: the
	 * duplicate consolidates onto the first entry, which creates the patient (update-no-conditional-match).
	 */
	@Test
	void testTransaction_duplicateConditionalUpdateInBundle_dedup() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "dup-put"} ]
							},
							"request" : { "method" : "PUT", "url" : "Patient?identifier=old-sys|dup-put"}
						}, {
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "dup-put"} ]
							},
							"request" : { "method" : "PUT", "url" : "Patient?identifier=old-sys|dup-put"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);

		assertReferenceScenario(
				resultBundle,
				List.of(inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_UPDATE_NO_CONDITIONAL_MATCH)));
		assertPatientCountInDatabase(1);

		// The restored message fills the match-URL slot the native message leaves as a literal "{1}"
		OperationOutcome oo =
				(OperationOutcome) resultBundle.getEntry().get(0).getResponse().getOutcome();
		assertThat(oo.getIssueFirstRep().getDiagnostics())
				.contains("Patient?identifier=old-sys|dup-put")
				.doesNotContain("{1}");
	}

	/**
	 * A conditional create and a conditional update sharing one match URL behave exactly as outside patient id
	 * partition mode (cf. {@code FhirSystemDaoR4Test#testTransaction_conditionalCreateAndConditionalUpdateOnSameMatchUrl_succeedsOnlyIfUpdateIsNoOp}):
	 * the create runs first, the update's match URL resolves to the patient the create just made. An identical
	 * update body no-ops against it and the transaction succeeds; a differing body means two writes match the
	 * one conditional URL, and the transaction is rejected with nothing persisted.
	 */
	// Created by Claude Fable 5
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testTransaction_mixedConditionalCreateAndUpdateOnSameMatchUrl_behavesLikeUnpartitionedMode(
			boolean theUpdateBodyDiffers) {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String updateBodyExtra = theUpdateBodyDiffers ? "\"active\" : true," : "";
		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "dup-mixed"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|dup-mixed"}
						}, {
							"resource" : {
								"resourceType" : "Patient",
								%s
								"identifier" : [ { "system" : "old-sys", "value" : "dup-mixed"} ]
							},
							"request" : { "method" : "PUT", "url" : "Patient?identifier=old-sys|dup-mixed"}
						}
					]
				}
				"""
						.formatted(updateBodyExtra);

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);

		if (theUpdateBodyDiffers) {
			assertThatThrownBy(() -> mySystemDao.transaction(mySrd, requestBundle))
					.isInstanceOf(InvalidRequestException.class)
					.hasMessage("HAPI-0542: Unable to process Transaction - Request would cause multiple resources to "
							+ "match URL: \"Patient?identifier=old-sys|dup-mixed\". Does transaction request contain duplicates?");
			assertPatientCountInDatabase(0);
		} else {
			Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);

			assertReferenceScenario(
					resultBundle,
					List.of(
							inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH),
							inSamePartitionAsEntry(
									"Patient",
									StorageResponseCodeEnum.SUCCESSFUL_UPDATE_WITH_CONDITIONAL_MATCH_NO_CHANGE,
									0)));
			assertPatientCountInDatabase(1);
		}
	}

	/**
	 * A NOT_FOUND-conditional patient create must leave an HFJ_RES_SEARCH_URL row for its match URL — the unique
	 * constraint on that row is what makes a concurrent transaction creating the same conditional URL collide
	 * instead of creating a duplicate patient (see {@code ResourceSearchUrlSvc#enforceMatchUrlResourceUniqueness}).
	 */
	@Test
	void testTransaction_conditionalCreatePatient_leavesSearchUrlRowForConcurrencyGuard() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "race-guard"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|race-guard"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);

		assertReferenceScenario(
				resultBundle,
				List.of(inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH)));
		assertPatientCountInDatabase(1);

		List<String> searchUrls = runInTransaction(() -> myResourceSearchUrlDao.findAll().stream()
				.map(ResourceSearchUrlEntity::getSearchUrl)
				.toList());
		assertThat(searchUrls)
				.as("conditional-create concurrency guard row")
				.containsExactly("Patient?identifier=old-sys%7Crace-guard");
	}

	/**
	 * With the match URL cache enabled, a repeat of a conditional-create bundle must still no-op to the patient
	 * the first run created: the pre-fetch cache-hit shortcut must record its resolution where the partition
	 * AFTER_PREFETCH hook's match reads it, which otherwise treats the known-matched URL as unresolved, mints a fresh
	 * id, and gets rejected at write time.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_conditionalCreateRepeatedWithMatchUrlCacheEnabled_noOpsToExistingPatient() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		myStorageSettings.setMatchUrlCacheEnabled(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"fullUrl" : "urn:uuid:c4c4e0f1-0000-0000-0000-000000000c4c",
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "cachedCondCreate"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|cachedCondCreate"}
						}, {
							"resource" : {
								"resourceType" : "Observation",
								"identifier" : [ { "system" : "observation-system", "value" : "obsWithUrnRef"} ],
								"subject" : { "reference" : "urn:uuid:c4c4e0f1-0000-0000-0000-000000000c4c" }
							},
							"request" : { "method" : "POST", "url" : "Observation"}
						}
					]
				}
				""";

		Bundle firstResponse = mySystemDao.transaction(
				mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));
		assertReferenceScenario(
				firstResponse,
				List.of(
						inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH),
						inSamePartitionAsEntry("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE, 0)));

		// The commit of the first transaction has populated the match URL cache; the repeat must NOP to the
		// same patient rather than minting a new id for a URL the cache already knows is matched.
		Bundle secondResponse = mySystemDao.transaction(
				mySrd, myFhirContext.newJsonParser().parseResource(Bundle.class, bundle));
		assertReferenceScenario(
				secondResponse,
				List.of(
						inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_WITH_CONDITIONAL_MATCH),
						inSamePartitionAsEntry("Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE, 0)));

		String firstPatientId = new IdType(
						firstResponse.getEntry().get(0).getResponse().getLocation())
				.toUnqualifiedVersionless()
				.getValue();
		String secondPatientId = new IdType(
						secondResponse.getEntry().get(0).getResponse().getLocation())
				.toUnqualifiedVersionless()
				.getValue();
		assertEquals(firstPatientId, secondPatientId);
		assertPatientCountInDatabase(1);
	}

	/**
	 * The concurrency-guard row must also be written for a conditional create whose ifNoneExist embeds another
	 * entry's placeholder fullUrl: once the placeholder resolves, the substituted URL — not the raw
	 * urn form — is what the guard row must record, since that is the URL a concurrent transaction would
	 * collide on.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_conditionalCreateWithPlaceholderInIfNoneExist_leavesSearchUrlRowForSubstitutedUrl() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"fullUrl" : "urn:uuid:b7c10c0c-0000-0000-0000-000000000c0c",
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "race-guard-urn"} ]
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|race-guard-urn"}
						}, {
							"resource" : {
								"resourceType" : "Observation",
								"identifier" : [ { "system" : "observation-system", "value" : "race-guard-obs"} ],
								"subject" : { "reference" : "urn:uuid:b7c10c0c-0000-0000-0000-000000000c0c" }
							},
							"request" : { "method" : "POST", "url" : "Observation", "ifNoneExist" : "Observation?identifier=observation-system|race-guard-obs&subject=urn:uuid:b7c10c0c-0000-0000-0000-000000000c0c"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle resultBundle = mySystemDao.transaction(mySrd, requestBundle);

		assertReferenceScenario(
				resultBundle,
				List.of(
						inCompartmentOfSelf("Patient", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH),
						inSamePartitionAsEntry(
								"Observation", StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH, 0)));

		String patientIdPart = new IdType(
						resultBundle.getEntry().get(0).getResponse().getLocation())
				.getIdPart();
		List<String> searchUrls = runInTransaction(() -> myResourceSearchUrlDao.findAll().stream()
				.map(ResourceSearchUrlEntity::getSearchUrl)
				.toList());
		assertThat(searchUrls)
				.as("conditional-create concurrency guard rows")
				.hasSize(2)
				.contains("Patient?identifier=old-sys%7Crace-guard-urn");
		assertThat(searchUrls)
				.filteredOn(t -> t.startsWith("Observation?"))
				.singleElement()
				.asString()
				.contains("race-guard-obs")
				.contains(patientIdPart)
				.doesNotContain("urn:");
	}

	@Test
	void testTransaction_rewrittenPatientOutcomeKeepsAutoCreatedPlaceholderIssue() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Patient",
								"identifier" : [ { "system" : "old-sys", "value" : "placeholder-keeper"} ],
								"managingOrganization" : { "reference" : "Organization/auto-created-org" }
							},
							"request" : { "method" : "POST", "url" : "Patient", "ifNoneExist" : "Patient?identifier=old-sys|placeholder-keeper"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle output = mySystemDao.transaction(mySrd, requestBundle);

		OperationOutcome oo =
				(OperationOutcome) output.getEntry().get(0).getResponse().getOutcome();
		assertThat(oo.getIssueFirstRep().getDetails().getCodingFirstRep().getCode())
				.isEqualTo(StorageResponseCodeEnum.SUCCESSFUL_CREATE_NO_CONDITIONAL_MATCH.name());

		// The native issue reporting the auto-created placeholder Organization must survive the restore
		assertThat(oo.getIssue()).as("restored outcome must keep the placeholder issue").hasSize(2);
		OperationOutcome.OperationOutcomeIssueComponent placeholderIssue =
				oo.getIssue().get(1);
		assertThat(placeholderIssue.getDetails().getCodingFirstRep().getCode())
				.isEqualTo(StorageResponseCodeEnum.AUTOMATICALLY_CREATED_PLACEHOLDER_RESOURCE.name());
		IdType placeholderId = (IdType) placeholderIssue
				.getExtensionByUrl(HapiExtensions.EXTENSION_PLACEHOLDER_ID)
				.getValue();
		assertThat(placeholderId.getValue()).contains("Organization/auto-created-org");
	}

	/**
	 * The normalizer's synthetic conditional create is placeholder auto-creation: when it actually creates
	 * the target, the client must be told, exactly as {@code DaoResourceLinkResolver} reports the
	 * placeholders it creates. The synthetic's own response entry is stripped, so the issue must land on
	 * the first referencing entry.
	 */
	// Created by Claude Fable 5
	@Test
	void testTransaction_createdSyntheticPlaceholder_reportedOnFirstReferencingEntry() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Encounter",
								"status" : "finished",
								"subject" : { "reference" : "Patient?identifier=old-sys|syntheticCreatePatient" }
							},
							"request" : { "method" : "POST", "url" : "Encounter"}
						}, {
							"resource" : {
								"resourceType" : "Observation",
								"identifier" : [ { "system" : "observation-system", "value" : "obsWithMatchUrlRef"} ],
								"subject" : { "reference" : "Patient?identifier=old-sys|syntheticCreatePatient" }
							},
							"request" : { "method" : "POST", "url" : "Observation"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle output = mySystemDao.transaction(mySrd, requestBundle);

		// The shared match URL minted one synthetic that created one patient: the first referencing entry
		// carries the placeholder issue, and later referencers are not separately notified.
		OperationOutcome encounterOutcome =
				(OperationOutcome) output.getEntry().get(0).getResponse().getOutcome();
		assertThat(encounterOutcome.getIssue())
				.as("first referencer reports the placeholder")
				.hasSize(2);
		OperationOutcome.OperationOutcomeIssueComponent placeholderIssue =
				encounterOutcome.getIssue().get(1);
		assertThat(placeholderIssue.getDetails().getCodingFirstRep().getCode())
				.isEqualTo(StorageResponseCodeEnum.AUTOMATICALLY_CREATED_PLACEHOLDER_RESOURCE.name());
		IdType placeholderId = (IdType) placeholderIssue
				.getExtensionByUrl(HapiExtensions.EXTENSION_PLACEHOLDER_ID)
				.getValue();
		assertThat(placeholderId.getValue()).contains("Patient/");

		OperationOutcome observationOutcome =
				(OperationOutcome) output.getEntry().get(1).getResponse().getOutcome();
		assertThat(observationOutcome.getIssue())
				.as("later referencers are not separately notified")
				.hasSize(1);
	}

	// Created by Claude Fable 5
	@Test
	void testTransaction_matchedSyntheticPlaceholder_noPlaceholderIssue() {
		myStorageSettings.setResourceServerIdStrategy(JpaStorageSettings.IdStrategyEnum.UUID);
		myStorageSettings.setAutoCreatePlaceholderReferenceTargets(true);
		createPatient(withId("pat1"), withIdentifier("old-sys", "existingPat1Ident1"));

		String bundle =
				"""
				{ "resourceType" : "Bundle", "type" : "transaction",
					"entry" : [
						{
							"resource" : {
								"resourceType" : "Observation",
								"identifier" : [ { "system" : "observation-system", "value" : "obsWithMatchUrlRef"} ],
								"subject" : { "reference" : "Patient?identifier=old-sys|existingPat1Ident1" }
							},
							"request" : { "method" : "POST", "url" : "Observation"}
						}
					]
				}
				""";

		Bundle requestBundle = myFhirContext.newJsonParser().parseResource(Bundle.class, bundle);
		Bundle output = mySystemDao.transaction(mySrd, requestBundle);

		// The synthetic matched the existing patient — nothing was created, so nothing is reported.
		OperationOutcome oo = (OperationOutcome) output.getEntry().get(0).getResponse().getOutcome();
		assertThat(oo.getIssue()).hasSize(1);
	}

	private void assertPatientCountInDatabase(int theExpectedCount) {
		List<String> patientIds = runInTransaction(() -> myResourceTableDao.findAll().stream()
				.filter(t -> "Patient".equals(t.getResourceType()))
				.map(t -> t.getIdDt().toUnqualifiedVersionless().getValue())
				.toList());
		assertThat(patientIds).as("patients in database").hasSize(theExpectedCount);
	}

	// Created by Claude Fable 5
	private Map<String, Integer> countResourcesByType() {
		return runInTransaction(() -> myResourceTableDao.findAll().stream()
				.filter(t -> t.getDeleted() == null)
				.collect(Collectors.groupingBy(ResourceTable::getResourceType, Collectors.summingInt(t -> 1))));
	}

	/**
	 * Every resource in the database must be a fixture resource or a creation the scenario declares: one per
	 * created-outcome entry, plus one per reported auto-created placeholder.
	 */
	// Created by Claude Fable 5
	private void assertNoStrayResources(
			Map<String, Integer> theCountsBeforeTransaction, List<ExpectedEntry> theExpectedEntries) {
		Map<String, Integer> expectedCounts = new HashMap<>(theCountsBeforeTransaction);
		for (ExpectedEntry entry : theExpectedEntries) {
			if (isCreatedOutcome(entry.outcome())) {
				expectedCounts.merge(entry.resourceType(), 1, Integer::sum);
			}
			if (entry.createdPlaceholderType() != null) {
				expectedCounts.merge(entry.createdPlaceholderType(), 1, Integer::sum);
			}
		}
		assertThat(countResourcesByType()).as("resource counts by type").isEqualTo(expectedCounts);
	}

	@Interceptor
	public class MyTransactionSplitInterceptor {

		@Hook(Pointcut.STORAGE_TRANSACTION_PRE_PARTITION)
		public TransactionPrePartitionResponse transactionPartition(IBaseBundle theInput) {
			List<IBaseBundle> bundles = new ArrayList<>();
			FhirTerser terser = myFhirContext.newTerser();

			Bundle patientBundle = new Bundle();
			patientBundle.setType(Bundle.BundleType.TRANSACTION);
			Bundle nonPatientBundle = new Bundle();
			nonPatientBundle.setType(Bundle.BundleType.TRANSACTION);

			List<Bundle.BundleEntryComponent> entries = terser.getValues(theInput, "entry", Bundle.BundleEntryComponent.class);
			for (Bundle.BundleEntryComponent entry : entries) {
				Resource resource = entry.getResource();
				switch (resource.getResourceType()) {
					case Medication, Practitioner, Location -> {
						nonPatientBundle.addEntry(entry);
					}
					default -> {
						patientBundle.addEntry(entry);
					}
				}
			}

			if (!nonPatientBundle.getEntry().isEmpty()) {
				bundles.add(nonPatientBundle);
			}
			if (!patientBundle.getEntry().isEmpty()) {
				bundles.add(patientBundle);
			}

			return new TransactionPrePartitionResponse().setSplitBundles(bundles);
		}

	}

	@Configuration
	public static class TestConfig{

		@Bean
		public IMdmSettings mdmSettings(){
			MdmSettings settings = new MdmSettings(null);
			settings.setSearchAllPartitionForMatch(true);
			return settings;
		}
	}

}
