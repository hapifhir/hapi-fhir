package ca.uhn.fhir.jpa.dao.r4;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.entity.PartitionEntity;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.config.PartitionSettings.CrossPartitionReferenceMode;
import ca.uhn.fhir.jpa.partition.IPartitionLookupSvc;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.test.BaseJpaR4Test;
import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Measure;
import org.hl7.fhir.r4.model.MeasureReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

public class PartitioningIncludeR4Test extends BaseJpaR4Test {
	private static final int PART_A_ID = 1;
	private static final int PART_C_ID = 2;
	private static final int PART_D_ID = 3;
	private static final String PART_A = "PART-A";
	private static final String PART_C = "PART-C";
	private static final String PART_D = "PART-D";
	private static final String MEASURE_URL = "http://example.com/Measure/shared";

	@Autowired
	private IPartitionLookupSvc myPartitionLookupSvc;

	private final CallerInterceptor myCaller = new CallerInterceptor();

	@Override
	@BeforeEach
	protected void before() throws Exception {
		super.before();
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionLookupSvc.createPartition(new PartitionEntity().setId(PART_A_ID).setName(PART_A), null);
		myPartitionLookupSvc.createPartition(new PartitionEntity().setId(PART_C_ID).setName(PART_C), null);
		myPartitionLookupSvc.createPartition(new PartitionEntity().setId(PART_D_ID).setName(PART_D), null);
		mySrdInterceptorService.registerInterceptor(myCaller);
	}

	@AfterEach
	void resetSettings() {
		mySrdInterceptorService.unregisterInterceptor(myCaller);
		PartitionSettings defaults = new PartitionSettings();
		myPartitionSettings.setPartitioningEnabled(defaults.isPartitioningEnabled());
		myPartitionSettings.setAllowReferencesAcrossPartitions(defaults.getAllowReferencesAcrossPartitions());
		myPartitionSettings.setDefaultPartitionId(defaults.getDefaultPartitionId());
		myStorageSettings.setMaximumIncludesToLoadPerPage(new JpaStorageSettings().getMaximumIncludesToLoadPerPage());
	}

	@Test
	void revinclude_crossPartitionAllowed_returnsOnlyPermittedPartitions() {
		allowCrossPartitionReferences();
		IIdType patientA = createPatientIn(PART_A_ID);
		IIdType obsA = createObservationIn(PART_A_ID, patientA);
		IIdType obsC = createObservationIn(PART_C_ID, patientA);
		IIdType obsD = createObservationIn(PART_D_ID, patientA);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addRevInclude(new Include("Observation:subject"));
		Set<String> ids = searchIds(myPatientDao, map);

		assertThat(ids).containsExactlyInAnyOrder(unqualified(patientA), unqualified(obsA), unqualified(obsC));
		assertThat(ids).doesNotContain(unqualified(obsD));
	}

	@Test
	void include_crossPartitionAllowed_returnsOnlyPermittedTargets() {
		allowCrossPartitionReferences();
		IIdType patientA = createPatientIn(PART_A_ID);
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		IIdType obsToA = createObservationIn(PART_A_ID, patientA);
		IIdType obsToC = createObservationIn(PART_A_ID, patientC);
		IIdType obsToD = createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));
		Set<String> ids = searchIds(myObservationDao, map);

		assertThat(ids)
				.containsExactlyInAnyOrder(
						unqualified(obsToA),
						unqualified(obsToC),
						unqualified(obsToD),
						unqualified(patientA),
						unqualified(patientC));
	}

	@Test
	void include_linkWithoutTargetPartitionColumn_isDecidedByTargetRow() {
		allowCrossPartitionReferences();
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		createObservationIn(PART_A_ID, patientC);
		createObservationIn(PART_A_ID, patientD);
		runInTransaction(() -> myEntityManager
				.createNativeQuery("UPDATE HFJ_RES_LINK SET TARGET_RES_PARTITION_ID = NULL")
				.executeUpdate());

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));
		Set<String> ids = searchIds(myObservationDao, map);

		assertThat(ids).contains(unqualified(patientC)).doesNotContain(unqualified(patientD));
	}

	@Test
	void canonicalInclude_notAllowed_returnsOnlyPermittedPartitions() {
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType measureC = createMeasureIn(PART_C_ID);
		IIdType measureD = createMeasureIn(PART_D_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("MeasureReport:measure"));
		Set<String> ids = searchIds(measureReportDao(), map);

		assertThat(ids)
				.containsExactlyInAnyOrder(unqualified(reportA), unqualified(measureA), unqualified(measureC));
		assertThat(ids).doesNotContain(unqualified(measureD));
	}

	@Test
	void canonicalInclude_notAllowed_withoutPermittedHook_keepsSharedTargetInDefault() {
		IIdType sharedMeasure = createMeasureInDefault();
		IIdType reportA = createMeasureReportIn(PART_A_ID);

		callerTargets(PART_A_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("MeasureReport:measure"));

		assertThat(searchIds(measureReportDao(), map))
				.containsExactlyInAnyOrder(unqualified(reportA), unqualified(sharedMeasure));
	}

	@Test
	void canonicalRevinclude_notAllowed_returnsOnlyPermittedPartitions() {
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);
		IIdType reportC = createMeasureReportIn(PART_C_ID);
		IIdType reportD = createMeasureReportIn(PART_D_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addRevInclude(new Include("MeasureReport:measure"));
		Set<String> ids = searchIds(measureDao(), map);

		assertThat(ids).containsExactlyInAnyOrder(unqualified(measureA), unqualified(reportA), unqualified(reportC));
		assertThat(ids).doesNotContain(unqualified(reportD));
	}

	@Test
	void canonicalInclude_crossPartitionAllowed_returnsOnlyPermittedPartitions() {
		allowCrossPartitionReferences();
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType measureC = createMeasureIn(PART_C_ID);
		IIdType measureD = createMeasureIn(PART_D_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("MeasureReport:measure"));
		Set<String> ids = searchIds(measureReportDao(), map);

		assertThat(ids).containsExactlyInAnyOrder(unqualified(reportA), unqualified(measureA), unqualified(measureC));
		assertThat(ids).doesNotContain(unqualified(measureD));
	}

	@Test
	void canonicalRevinclude_crossPartitionAllowed_returnsOnlyPermittedPartitions() {
		allowCrossPartitionReferences();
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);
		IIdType reportC = createMeasureReportIn(PART_C_ID);
		IIdType reportD = createMeasureReportIn(PART_D_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addRevInclude(new Include("MeasureReport:measure"));
		Set<String> ids = searchIds(measureDao(), map);

		assertThat(ids).containsExactlyInAnyOrder(unqualified(measureA), unqualified(reportA), unqualified(reportC));
		assertThat(ids).doesNotContain(unqualified(reportD));
	}

	@Test
	void includeAll_canonical_notAllowed_returnsOnlyPermittedPartitions() {
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType measureC = createMeasureIn(PART_C_ID);
		IIdType measureD = createMeasureIn(PART_D_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("*"));
		Set<String> ids = searchIds(measureReportDao(), map);

		assertThat(ids)
				.containsExactlyInAnyOrder(unqualified(reportA), unqualified(measureA), unqualified(measureC));
		assertThat(ids).doesNotContain(unqualified(measureD));
	}

	@Test
	void includeAll_canonical_crossPartitionAllowed_returnsOnlyPermittedPartitions() {
		allowCrossPartitionReferences();
		IIdType measureA = createMeasureIn(PART_A_ID);
		IIdType measureC = createMeasureIn(PART_C_ID);
		IIdType measureD = createMeasureIn(PART_D_ID);
		IIdType reportA = createMeasureReportIn(PART_A_ID);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("*"));
		Set<String> ids = searchIds(measureReportDao(), map);

		assertThat(ids).containsExactlyInAnyOrder(unqualified(reportA), unqualified(measureA), unqualified(measureC));
		assertThat(ids).doesNotContain(unqualified(measureD));
	}

	@Test
	void includeAll_local_crossPartitionAllowed_returnsOnlyPermittedTargets() {
		allowCrossPartitionReferences();
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		createObservationIn(PART_A_ID, patientC);
		createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("*"));
		Set<String> ids = searchIds(myObservationDao, map);

		assertThat(ids).contains(unqualified(patientC)).doesNotContain(unqualified(patientD));
	}

	@Test
	void revincludeAll_local_crossPartitionAllowed_returnsOnlyPermittedSources() {
		allowCrossPartitionReferences();
		IIdType patientA = createPatientIn(PART_A_ID);
		IIdType obsC = createObservationIn(PART_C_ID, patientA);
		IIdType obsD = createObservationIn(PART_D_ID, patientA);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addRevInclude(new Include("*"));
		Set<String> ids = searchIds(myPatientDao, map);

		assertThat(ids).contains(unqualified(obsC)).doesNotContain(unqualified(obsD));
	}

	@Test
	void iterate_neverWalksFromUnpermittedResource() {
		allowCrossPartitionReferences();
		IIdType orgA = createOrganizationIn(PART_A_ID);
		IIdType patientD = createPatientIn(PART_D_ID, orgA);
		IIdType obsA = createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));
		map.addInclude(new Include("Patient:organization").setRecurse(true));
		Set<String> ids = searchIds(myObservationDao, map);

		assertThat(ids).containsExactly(unqualified(obsA));
	}

	@Test
	void revinclude_laterPageLoadedFromSearchCache_returnsOnlyPermittedPartitions() {
		allowCrossPartitionReferences();
		for (int i = 0; i < 4; i++) {
			IIdType patient = createPatientIn(PART_A_ID);
			createObservationIn(PART_C_ID, patient);
			createObservationIn(PART_D_ID, patient);
		}

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = new SearchParameterMap();
		map.addRevInclude(new Include("Observation:subject"));
		map.setCount(2);
		IBundleProvider firstPage = myPatientDao.search(map, mySrd);
		firstPage.getResources(0, 2);

		IBundleProvider secondPage = myPagingProvider.retrieveResultList(mySrd, firstPage.getUuid());
		List<IBaseResource> resources = secondPage.getResources(2, 4);

		assertThat(resources).isNotEmpty();
		assertThat(partitionIdsOf(resources)).containsOnly(PART_A_ID, PART_C_ID);
	}

	@Test
	void include_nonPartitionableTargetInDefault_requiresDefaultPermission() {
		Questionnaire questionnaire = new Questionnaire();
		questionnaire.setUrl("http://example.com/Questionnaire/q");
		questionnaire.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings));
		IIdType questionnaireId = myQuestionnaireDao.create(questionnaire, mySrd).getId();
		QuestionnaireResponse response = new QuestionnaireResponse();
		response.setQuestionnaire(questionnaire.getUrl());
		response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.COMPLETED);
		callerTargets(PART_A_ID);
		myQuestionnaireResponseDao.create(response, mySrd);

		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("QuestionnaireResponse:questionnaire"));

		callerTargets(PART_A_ID).permittedIds(PART_A_ID);
		assertThat(searchIds(myQuestionnaireResponseDao, map)).doesNotContain(unqualified(questionnaireId));

		callerTargets(PART_A_ID).permitted(RequestPartitionId.fromPartitionIds(PART_A_ID, null));
		assertThat(searchIds(myQuestionnaireResponseDao, map)).contains(unqualified(questionnaireId));
	}

	@Test
	void revinclude_defaultOnlyCaller_getsNoTenantSources() {
		Questionnaire questionnaire = new Questionnaire();
		questionnaire.setUrl("http://example.com/Questionnaire/q");
		questionnaire.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings));
		IIdType questionnaireId = myQuestionnaireDao.create(questionnaire, mySrd).getId();
		QuestionnaireResponse response = new QuestionnaireResponse();
		response.setQuestionnaire(questionnaire.getUrl());
		response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.COMPLETED);
		callerTargets(PART_A_ID);
		IIdType responseId = myQuestionnaireResponseDao.create(response, mySrd).getId();

		allowCrossPartitionReferences();
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings)).permitted(RequestPartitionId.defaultPartition(myPartitionSettings));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addRevInclude(new Include("QuestionnaireResponse:questionnaire"));

		assertThat(searchIds(myQuestionnaireDao, map)).containsExactly(unqualified(questionnaireId));
	}

	@Test
	void include_defaultPartitionWithoutId_isKeptForDefaultHolder() {
		allowCrossPartitionReferences();
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings));
		IIdType patientDefault = myPatientDao.create(new Patient(), mySrd).getId();
		createObservationIn(PART_A_ID, patientDefault);

		callerTargets(PART_A_ID).permitted(RequestPartitionId.fromPartitionNames(PART_A, "DEFAULT"));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map)).contains(unqualified(patientDefault));
	}

	@Test
	void include_defaultPartitionPermittedByNullName_isKept() {
		allowCrossPartitionReferences();
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings));
		IIdType patientDefault = myPatientDao.create(new Patient(), mySrd).getId();
		IIdType patientC = createPatientIn(PART_C_ID);
		createObservationIn(PART_A_ID, patientDefault);
		createObservationIn(PART_A_ID, patientC);

		callerTargets(PART_A_ID).permitted(RequestPartitionId.fromPartitionNames(Arrays.asList(PART_A, null)));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map))
				.contains(unqualified(patientDefault))
				.doesNotContain(unqualified(patientC));
	}

	@Test
	void include_permittedHookReturnsNull_isUnrestricted() {
		allowCrossPartitionReferences();
		IIdType patientD = createPatientIn(PART_D_ID);
		createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permitted(null);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map)).contains(unqualified(patientD));
	}

	@Test
	void include_permittedAllPartitionsWithIds_isLimitedToThoseIds() {
		allowCrossPartitionReferences();
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		IIdType obsToC = createObservationIn(PART_A_ID, patientC);
		IIdType obsToD = createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permitted(RequestPartitionId.allPartitionsWithPartitionIds(List.of(PART_A_ID, PART_C_ID)));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map))
				.containsExactlyInAnyOrder(unqualified(obsToC), unqualified(obsToD), unqualified(patientC));
	}

	@Test
	void include_permittedPartitionThatDoesNotExist_grantsNothing() {
		allowCrossPartitionReferences();
		IIdType patientA = createPatientIn(PART_A_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		IIdType obsToA = createObservationIn(PART_A_ID, patientA);
		IIdType obsToD = createObservationIn(PART_A_ID, patientD);

		callerTargets(PART_A_ID).permitted(RequestPartitionId.fromPartitionNames(PART_A, "NO-SUCH-PARTITION"));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map))
				.containsExactlyInAnyOrder(unqualified(obsToA), unqualified(obsToD), unqualified(patientA));
	}

	@Test
	void revinclude_includeLimit_isFilledFromPermittedRows() {
		allowCrossPartitionReferences();
		myStorageSettings.setMaximumIncludesToLoadPerPage(2);
		IIdType patientA = createPatientIn(PART_A_ID);
		for (int i = 0; i < 3; i++) {
			createObservationIn(PART_D_ID, patientA);
		}
		createObservationIn(PART_C_ID, patientA);
		createObservationIn(PART_C_ID, patientA);

		callerTargets(PART_A_ID).permittedIds(PART_A_ID, PART_C_ID);
		SearchParameterMap map = new SearchParameterMap();
		map.addRevInclude(new Include("Observation:subject"));
		IBundleProvider results = myPatientDao.search(map, mySrd);
		List<IBaseResource> resources = results.getResources(0, 10);

		assertThat(partitionIdsOf(resources)).containsOnly(PART_A_ID, PART_C_ID);
		assertThat(resources).hasSize(3);
	}

	@Test
	void include_searchPartitionNotPermittedByHook_isStillReadable() {
		allowCrossPartitionReferences();
		IIdType patientA = createPatientIn(PART_A_ID);
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType obsToA = createObservationIn(PART_A_ID, patientA);
		IIdType obsToC = createObservationIn(PART_A_ID, patientC);

		callerTargets(PART_A_ID).permittedIds(PART_D_ID);
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));

		assertThat(searchIds(myObservationDao, map))
				.containsExactlyInAnyOrder(unqualified(obsToA), unqualified(obsToC), unqualified(patientA));
	}

	@Test
	void include_permittedPartitionListLongerThanOneInList_isApplied() {
		allowCrossPartitionReferences();
		IIdType patientC = createPatientIn(PART_C_ID);
		IIdType patientD = createPatientIn(PART_D_ID);
		IIdType obsToC = createObservationIn(PART_A_ID, patientC);
		IIdType obsToD = createObservationIn(PART_A_ID, patientD);

		List<Integer> permitted = new ArrayList<>(IntStream.rangeClosed(1000, 3500).boxed().toList());
		permitted.add(PART_C_ID);
		callerTargets(PART_A_ID).permitted(RequestPartitionId.fromPartitionIds(permitted));
		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.addInclude(new Include("Observation:subject"));
		map.addInclude(new Include("*"));

		assertThat(searchIds(myObservationDao, map))
				.containsExactlyInAnyOrder(unqualified(obsToC), unqualified(obsToD), unqualified(patientC));
	}

	private void allowCrossPartitionReferences() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
	}

	private CallerInterceptor callerTargets(int thePartitionId) {
		return myCaller.targets(RequestPartitionId.fromPartitionId(thePartitionId));
	}

	private IIdType createPatientIn(int thePartitionId) {
		return createPatientIn(thePartitionId, null);
	}

	private IIdType createPatientIn(int thePartitionId, IIdType theOrganization) {
		Patient patient = new Patient();
		if (theOrganization != null) {
			patient.getManagingOrganization().setReference(theOrganization.toUnqualifiedVersionless().getValue());
		}
		callerTargets(thePartitionId);
		return myPatientDao.create(patient, mySrd).getId().toUnqualifiedVersionless();
	}

	private IIdType createOrganizationIn(int thePartitionId) {
		callerTargets(thePartitionId);
		return myOrganizationDao.create(new Organization(), mySrd).getId().toUnqualifiedVersionless();
	}

	private IIdType createObservationIn(int thePartitionId, IIdType theSubject) {
		Observation observation = new Observation();
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.getSubject().setReference(theSubject.toUnqualifiedVersionless().getValue());
		callerTargets(thePartitionId);
		return myObservationDao.create(observation, mySrd).getId().toUnqualifiedVersionless();
	}

	private IIdType createMeasureIn(int thePartitionId) {
		Measure measure = new Measure();
		measure.setUrl(MEASURE_URL);
		measure.setStatus(Enumerations.PublicationStatus.ACTIVE);
		callerTargets(thePartitionId);
		return measureDao().create(measure, mySrd).getId().toUnqualifiedVersionless();
	}

	private IIdType createMeasureInDefault() {
		Measure measure = new Measure();
		measure.setUrl(MEASURE_URL);
		measure.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myCaller.targets(RequestPartitionId.defaultPartition(myPartitionSettings));
		return measureDao().create(measure, mySrd).getId().toUnqualifiedVersionless();
	}

	private IIdType createMeasureReportIn(int thePartitionId) {
		MeasureReport report = new MeasureReport();
		report.setMeasure(MEASURE_URL);
		report.setStatus(MeasureReport.MeasureReportStatus.COMPLETE);
		report.setType(MeasureReport.MeasureReportType.INDIVIDUAL);
		callerTargets(thePartitionId);
		return measureReportDao().create(report, mySrd).getId().toUnqualifiedVersionless();
	}

	@SuppressWarnings("unchecked")
	private IFhirResourceDao<Measure> measureDao() {
		return myDaoRegistry.getResourceDao(Measure.class);
	}

	@SuppressWarnings("unchecked")
	private IFhirResourceDao<MeasureReport> measureReportDao() {
		return myDaoRegistry.getResourceDao(MeasureReport.class);
	}

	private Set<String> searchIds(IFhirResourceDao<?> theDao, SearchParameterMap theMap) {
		return toUnqualifiedVersionlessIdValues(theDao.search(theMap, mySrd)).stream()
				.collect(Collectors.toSet());
	}

	private static String unqualified(IIdType theId) {
		return theId.toUnqualifiedVersionless().getValue();
	}

	private static Set<Integer> partitionIdsOf(List<IBaseResource> theResources) {
		return theResources.stream()
				.map(t -> ((RequestPartitionId) t.getUserData(Constants.RESOURCE_PARTITION_ID))
						.getFirstPartitionIdOrNull())
				.collect(Collectors.toSet());
	}

	@Interceptor
	public static class CallerInterceptor {
		private RequestPartitionId myTarget;
		private RequestPartitionId myPermitted;

		CallerInterceptor targets(RequestPartitionId theTarget) {
			myTarget = theTarget;
			return this;
		}

		CallerInterceptor permitted(RequestPartitionId thePermitted) {
			myPermitted = thePermitted;
			return this;
		}

		CallerInterceptor permittedIds(Integer... thePartitionIds) {
			return permitted(RequestPartitionId.fromPartitionIds(thePartitionIds));
		}

		@Hook(Pointcut.STORAGE_PARTITION_IDENTIFY_ANY)
		public RequestPartitionId identify() {
			return myTarget;
		}

		@Hook(Pointcut.STORAGE_PARTITION_IDENTIFY_PERMITTED_READ)
		public RequestPartitionId permittedRead() {
			return myPermitted;
		}
	}
}
