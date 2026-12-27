package ca.uhn.fhir.jpa.dao.r5.dbpartitionmode;

import ca.uhn.fhir.batch2.api.IJobDataSink;
import ca.uhn.fhir.batch2.api.IJobStepExecutionServices;
import ca.uhn.fhir.batch2.api.IJobStepWorker;
import ca.uhn.fhir.batch2.api.StepExecutionDetails;
import ca.uhn.fhir.batch2.jobs.chunk.TypedPidJson;
import ca.uhn.fhir.batch2.jobs.export.models.BulkExportBinaryFileId;
import ca.uhn.fhir.batch2.jobs.export.models.ResourceIdList;
import ca.uhn.fhir.batch2.jobs.export.v2.ExpandResourceAndWriteBinaryV2Step;
import ca.uhn.fhir.batch2.jobs.export.v3.ExpandResourceAndWriteBinaryStep;
import ca.uhn.fhir.batch2.jobs.expunge.DeleteExpungeAppCtx;
import ca.uhn.fhir.batch2.jobs.expunge.DeleteExpungeJobParameters;
import ca.uhn.fhir.batch2.jobs.parameters.PartitionedUrl;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.batch2.model.WorkChunk;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.model.DaoMethodOutcome;
import ca.uhn.fhir.jpa.api.svc.IIdHelperService;
import ca.uhn.fhir.jpa.api.svc.ResolveIdentityMode;
import ca.uhn.fhir.jpa.batch.models.Batch2JobStartResponse;
import ca.uhn.fhir.jpa.bulk.export.api.IBulkExportProcessor;
import ca.uhn.fhir.jpa.bulk.export.model.ExportPIDIteratorParameters;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.term.TerminologyTestHelper;
import ca.uhn.fhir.jpa.term.ZipCollectionBuilder;
import ca.uhn.fhir.jpa.util.DialectSvc;
import ca.uhn.fhir.jpa.util.TestPartitionSelectorInterceptor;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.bulk.BulkExportJobParameters;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.util.BundleBuilder;
import ca.uhn.fhir.util.ClasspathUtil;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.CodeSystem;
import org.hl7.fhir.r5.model.Enumerations;
import org.hl7.fhir.r5.model.IdType;
import org.hl7.fhir.r5.model.Patient;
import org.hl7.fhir.r5.model.Reference;
import org.hl7.fhir.r5.model.SearchParameter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static ca.uhn.fhir.batch2.jobs.termcodesystem.TermCodeSystemJobConfig.TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME;
import static ca.uhn.fhir.storage.test.CircularQueueCaptureQueriesListenerAssertions.onCurrentThread;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * This is a test verifying that we emit the right SQL when operating in database
 * partitioning mode - Partition IDs are a part of the PKs of entities, and are
 * used in joins etc.
 */
@ExtendWith(PartitionIdJoinCheckerExtension.class)
@TestPropertySource(properties = {
	JpaConstants.HAPI_DATABASE_PARTITION_MODE + "=true"
})
public class DbpmEnabledTest extends BaseDbpmResourceProviderR5Test {

	@Autowired
	private IIdHelperService<JpaPid> myIdHelperService;
	@Autowired
	private TerminologyTestHelper myTerminologyTestHelper;
	@Autowired
	private ExpandResourceAndWriteBinaryV2Step myExpandResourceAndWriteBinaryV2Step;
	@Autowired
	private IBulkExportProcessor<JpaPid> myBulkExportProcessor;
	@Autowired
	@Qualifier("bulkExportV3ExpandResourceAndWriteBinaryStep")
	private ExpandResourceAndWriteBinaryStep myExpandResourceAndWriteBinaryV3Step;


	@Override
	@BeforeEach
	public void before() throws Exception {
		super.before();
		myPartitionSettings.setDatabasePartitionMode(true);
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setDefaultPartitionId(0);

		registerPartitionInterceptorAndCreatePartitions();
		initResourceTypeCacheFromConfig();
	}

	@Override
	@AfterEach
	public void after() throws Exception {
		super.after();
		DialectSvc.setForceMsSqlMode(false);
	}



	/**
	 * A Group export finds the Organizations its member Patients reference with
	 * <code>Organization?_has:Patient:organization:_id=...</code>, run in the partition of the
	 * Patients' work package. With cross-partition references allowed, the Organization can be
	 * in another partition and must still be exported.
	 */
	@Test
	void testGroupBulkExport_ForwardReferenceTargetInOtherPartition() {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		try {
			myPartitionSelectorInterceptor.setPartitionIdForResourceType("Patient", PARTITION_1);
			myPartitionSelectorInterceptor.setPartitionIdForResourceType("Organization", PARTITION_2);
			createOrganization(withId("O1"));
			createPatient(withId("P1"), withReference("managingOrganization", "Organization/O1"));
			long o1 = resourcePid(PARTITION_2, "Organization", "O1");

			ExportPIDIteratorParameters parameters = new ExportPIDIteratorParameters();
			parameters.setRequestDetails(new SystemRequestDetails());
			parameters.setExportStyle(BulkExportJobParameters.ExportStyle.GROUP);
			parameters.setGroupId("Group/G1");
			parameters.setPatientIds(List.of("Patient/P1"));
			parameters.setPartitionId(RequestPartitionId.fromPartitionId(PARTITION_1));
			parameters.setResourceType("Organization");
			parameters.setRequestedResourceTypes(List.of("Patient", "Organization"));
			parameters.setFilters(List.of());

			// Test
			List<JpaPid> pids = new ArrayList<>();
			myBulkExportProcessor.getResourcePidIterator(parameters).forEachRemaining(pids::add);

			// Verify
			assertThat(pids).extracting(t -> t.getId()).containsExactly(o1);
		} finally {
			myPartitionSettings.setAllowReferencesAcrossPartitions(new PartitionSettings().getAllowReferencesAcrossPartitions());
		}
	}

	@Test
	public void testUploadIcd10cm() throws IOException {
		ZipCollectionBuilder files = new ZipCollectionBuilder(true);

		String packageBytes = ClasspathUtil.loadResource("/icd/icd10cm_tabular_2021.xml");
		files.addFileText(packageBytes, "icd10cm.xml");

		String jobId = myTerminologyTestHelper.startImportIcdCmJobAndWaitForCompletion("2021", files);

		JobInstance jobInstance = myJobCoordinator.getInstance(jobId);
		assertEquals(178, jobInstance.getCombinedRecordsProcessed());
	}

	@Test
	public void testIdHelperSvc_resolveResourceIdentityPid() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		myPartitionSelectorInterceptor.withNextPartition(1, () -> {
			createPatient(withId("A"));
		});

		// Read in the wrong partition
		runInTransaction(() -> assertThatThrownBy(() -> myIdHelperService.resolveResourceIdentityPid(RequestPartitionId.fromPartitionId(2), "Patient", "A", ResolveIdentityMode.includeDeleted().cacheOk())))
			.isInstanceOf(ResourceNotFoundException.class);

		// Read in the correct partition
		runInTransaction(() -> assertNotNull(myIdHelperService.resolveResourceIdentityPid(RequestPartitionId.fromPartitionId(1), "Patient", "A", ResolveIdentityMode.includeDeleted().cacheOk())));

		// Read in the wrong partition again, make sure caches don't prevent the right response
		runInTransaction(() -> assertThatThrownBy(() -> myIdHelperService.resolveResourceIdentityPid(RequestPartitionId.fromPartitionId(2), "Patient", "A", ResolveIdentityMode.includeDeleted().cacheOk())))
			.isInstanceOf(ResourceNotFoundException.class);
	}


	/**
	 * @see ca.uhn.fhir.jpa.search.builder.SearchBuilder#loadCurrentResourceVersionsForMsSqlDbpm(List)
	 */
	@Test
	void testSearch_MsSqlResourceLoading() {
		DialectSvc.setForceMsSqlMode(true);
		try {
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(1));
			createPatient(withId("A1"), withFamily("A1"));
			createPatient(withId("B1"), withFamily("B1"));
			createPatient(withId("C1"), withFamily("C1"));
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(2));
			createPatient(withId("A2"), withFamily("A2"));
			createPatient(withId("B2"), withFamily("B2"));
			createPatient(withId("C2"), withFamily("C2"));

			logAllResources();

			// Test
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionIds(1, 2));
			myCaptureQueriesListener.clear();
			List<String> actual = toUnqualifiedVersionlessIdValues(myPatientDao.search(SearchParameterMap.newSynchronous(), newSrd()));

			// Verify
			myCaptureQueriesListener.logSelectQueries();
			assertThat(actual).containsExactlyInAnyOrder("Patient/A1", "Patient/B1", "Patient/C1", "Patient/A2", "Patient/B2", "Patient/C2");

			assertThat(myCaptureQueriesListener).has(
				onCurrentThread()
					// If the variable names in this fragment ever change, make sure they are equivalently changed
					// below. We'll be functionally correct if we do a WHERE on the HFJ_RES_VER table and tests will pass,
					// but it's slower at scale than if we do a WHERE on the HFJ_RESOURCE table
					.selectSqlAtIndex(1).withoutInlinedParams().contains(" from HFJ_RES_VER rht1_0 join HFJ_RESOURCE mrt1_0")
					.selectSqlAtIndex(1).withoutInlinedParams().contains(" where mrt1_0.RES_VER=rht1_0.RES_VER and (mrt1_0.PARTITION_ID=? and mrt1_0.RES_ID in (?,?,?,?,?,?,?) or mrt1_0.PARTITION_ID=? and mrt1_0.RES_ID in (?,?,?))")
					.selectSqlAtIndex(1).countInstancesIgnoreCase(1, "JOIN")
					.selectCount(2)
			);
		} finally {
			DialectSvc.setForceMsSqlMode(false);
		}
	}


	/**
	 * SQL Server does not support row-value constructors in IN predicates, so on that
	 * platform the delete-expunge DELETE statements group the PIDs by partition instead
	 * of using the <code>(PARTITION_ID,RES_ID) IN ((1,2),...)</code> form.
	 *
	 * @see ca.uhn.fhir.jpa.delete.batch2.DeleteExpungeSqlBuilder
	 */
	@Test
	void testDeleteExpunge_MsSql() {
		DialectSvc.setForceMsSqlMode(true);
		try {
			// Setup
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(1));
			createPatient(withId("A1"), withFamily("A1"));
			createPatient(withId("B1"), withFamily("B1"));
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(2));
			createPatient(withId("A2"), withFamily("A2"));

			DeleteExpungeJobParameters jobParameters = new DeleteExpungeJobParameters();
			jobParameters.addPartitionedUrl(new PartitionedUrl()
				.setUrl("Patient?_id=A1,B1")
				.setRequestPartitionId(RequestPartitionId.fromPartitionId(1)));
			jobParameters.addPartitionedUrl(new PartitionedUrl()
				.setUrl("Patient?_id=A2")
				.setRequestPartitionId(RequestPartitionId.fromPartitionId(2)));

			JobInstanceStartRequest startRequest = new JobInstanceStartRequest();
			startRequest.setParameters(jobParameters);
			startRequest.setJobDefinitionId(DeleteExpungeAppCtx.JOB_DELETE_EXPUNGE);

			// Test
			myCaptureQueriesListener.clear();
			Batch2JobStartResponse startResponse = myJobCoordinator.startInstance(new SystemRequestDetails(), startRequest);
			JobInstance jobInstance = myBatch2JobHelper.awaitJobCompletion(startResponse);

			// Verify
			assertEquals(3, jobInstance.getCombinedRecordsProcessed());

			// The raw delete-expunge statements must use the grouped-OR form, not a row-value constructor
			List<String> deleteExpungeSql = myCaptureQueriesListener.getDeleteQueries().stream()
				.map(t -> t.getSql(true, false))
				.filter(t -> t.startsWith("DELETE FROM HFJ_"))
				.toList();
			assertThat(deleteExpungeSql).isNotEmpty();
			assertThat(deleteExpungeSql).allSatisfy(sql -> assertThat(sql).doesNotContain("(PARTITION_ID,RES_ID) IN"));
			assertThat(deleteExpungeSql).anySatisfy(sql -> assertThat(sql)
				.matches("DELETE FROM HFJ_RESOURCE WHERE \\(PARTITION_ID = \\d+ AND RES_ID IN \\([\\d,]+\\)\\)"));

			// The resources are expunged from both partitions
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(1));
			assertThat(toUnqualifiedVersionlessIdValues(myPatientDao.search(SearchParameterMap.newSynchronous(), newSrd()))).isEmpty();
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionId(2));
			assertThat(toUnqualifiedVersionlessIdValues(myPatientDao.search(SearchParameterMap.newSynchronous(), newSrd()))).isEmpty();
		} finally {
			DialectSvc.setForceMsSqlMode(false);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testRefreshSearchParameterCache(boolean theMssqlMode) {
		// Setup
		DialectSvc.setForceMsSqlMode(theMssqlMode);

		myPartitionSelectorInterceptor.setPartitionIdForResourceType("*", 1);
		requireNonNull(myValidationSupport.fetchAllSearchParameters()).subList(0, 20).forEach(
			sp->mySearchParameterDao.update((SearchParameter) sp, newSrd())
		);

		// Test
		myCaptureQueriesListener.clear();
		mySearchParamRegistry.forceRefresh();
		myCaptureQueriesListener.logSelectQueries();

		assertThat(myCaptureQueriesListener).has(
			onCurrentThread()
				.selectCount(4)
				.selectSqlAtIndex(0).startsWith("SELECT t0.PARTITION_ID,t0.RES_ID FROM HFJ_RESOURCE t0 WHERE (((t0.RES_TYPE = 'SearchParameter') AND (t0.RES_DELETED_AT IS NULL)) AND (t0.PARTITION_ID = '0'))")
				.selectSqlAtIndex(2).startsWith("SELECT t0.PARTITION_ID,t0.RES_ID FROM HFJ_RESOURCE t0 WHERE (((t0.RES_TYPE = 'SearchParameter') AND (t0.RES_DELETED_AT IS NULL)) AND (t0.PARTITION_ID = '0'))")
		);

		if (theMssqlMode) {
			assertThat(myCaptureQueriesListener).has(
				onCurrentThread()
					.selectSqlAtIndex(1).withoutInlinedParams().endsWith(" where rt1_0.PARTITION_ID=? and rt1_0.RES_ID in (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
					.selectSqlAtIndex(3).withoutInlinedParams().endsWith(" where mrt1_0.RES_VER=rht1_0.RES_VER and (mrt1_0.PARTITION_ID=? and mrt1_0.RES_ID in (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?))")
			);
		} else {
			assertThat(myCaptureQueriesListener).has(
				onCurrentThread()
					.selectSqlAtIndex(1).withoutInlinedParams().endsWith(" where (rt1_0.RES_ID,rt1_0.PARTITION_ID) in ((?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?))")
					.selectSqlAtIndex(3).withoutInlinedParams().endsWith(" where (mrt1_0.RES_ID,mrt1_0.PARTITION_ID) in ((?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?),(?,?)) and mrt1_0.RES_VER=rht1_0.RES_VER")
			);
		}
	}

	/**
	 * Updating a resource re-resolves the FHIR IDs of its existing reference targets
	 * through {@link IIdHelperService#translatePidsToForcedIds(java.util.Set)}.
	 */
	@Test
	void testUpdate_ExistingReferenceTargetLookupGroupsByPartition() {
		// Setup
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);
		try {
			myPartitionSelectorInterceptor.setPartitionIdForResourceType("Patient", PARTITION_1);
			myPartitionSelectorInterceptor.setPartitionIdForResourceType("Organization", PARTITION_1);
			myPartitionSelectorInterceptor.setPartitionIdForResourceType("Practitioner", PARTITION_2);
			createOrganization(withId("O1"));
			createOrganization(withId("O2"));
			createPractitioner(withId("PR1"));
			long o1 = resourcePid(PARTITION_1, "Organization", "O1");
			long o2 = resourcePid(PARTITION_1, "Organization", "O2");
			long pr1 = resourcePid(PARTITION_2, "Practitioner", "PR1");

			Patient patient = new Patient();
			patient.setId("Patient/P");
			patient.addName().setFamily("Before");
			patient.addGeneralPractitioner(new Reference("Organization/O1"));
			patient.addGeneralPractitioner(new Reference("Organization/O2"));
			patient.addGeneralPractitioner(new Reference("Practitioner/PR1"));
			myPatientDao.update(patient, newSrd());

			myMemoryCacheService.invalidateAllCaches();

			// Test
			patient.getNameFirstRep().setFamily("After");
			myCaptureQueriesListener.clear();
			DaoMethodOutcome outcome = myPatientDao.update(patient, newSrd());

			// Verify
			myCaptureQueriesListener.logSelectQueries();
			assertThat(outcome.getId().getVersionIdPart()).isEqualTo("2");
			Patient actual = myPatientDao.read(new IdType("Patient/P"), newSrd());
			assertThat(actual.getGeneralPractitioner()).extracting(Reference::getReference)
				.containsExactly("Organization/O1", "Organization/O2", "Practitioner/PR1");
			assertThat(selectSqlFromClauses()).contains("""
				from
				    HFJ_RESOURCE rt1_0
				where
				    (
				        (
				            rt1_0.PARTITION_ID='1'
				            and rt1_0.RES_ID in (%s)
				        )
				        or (
				            rt1_0.PARTITION_ID='2'
				            and rt1_0.RES_ID in (%s)
				        )
				    )""".formatted(inList(o1, o2), inList(pr1)));
		} finally {
			myPartitionSettings.setAllowReferencesAcrossPartitions(new PartitionSettings().getAllowReferencesAcrossPartitions());
		}
	}

	/**
	 * Transaction pre-fetch loads the bodies of the resources being updated and the
	 * versions of conditional-create matches in bulk.
	 *
	 * @see ca.uhn.fhir.jpa.dao.BaseHapiFhirSystemDao#preFetchResources(List, boolean)
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testTransaction_PreFetchGroupsByPartition(boolean theMassIngestionMode) {
		// Setup
		myPartitionSelectorInterceptor.setPartitionIdForResourceType(TestPartitionSelectorInterceptor.RESOURCE_TYPE_ALL, PARTITION_1);
		myPartitionSelectorInterceptor.setPartitionIdForResourceType("Organization", PARTITION_2);
		createPatient(withId("P1"), withFamily("P1"));
		createPatient(withId("P2"), withFamily("P2"));
		createOrganization(withId("O1"), withIdentifier("http://sys", "O1"));
		createOrganization(withId("O2"), withIdentifier("http://sys", "O2"));
		String patientPids = inList(resourcePid(PARTITION_1, "Patient", "P1"), resourcePid(PARTITION_1, "Patient", "P2"));
		String organizationPids = inList(resourcePid(PARTITION_2, "Organization", "O1"), resourcePid(PARTITION_2, "Organization", "O2"));

		myMemoryCacheService.invalidateAllCaches();
		myStorageSettings.setMassIngestionMode(theMassIngestionMode);
		try {
			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionUpdateEntry(buildPatient(withId("P1"), withFamily("P1-updated")));
			bb.addTransactionUpdateEntry(buildPatient(withId("P2"), withFamily("P2-updated")));
			bb.addTransactionCreateEntry(buildOrganization(withIdentifier("http://sys", "O1")))
				.conditional("Organization?identifier=http://sys|O1");
			bb.addTransactionCreateEntry(buildOrganization(withIdentifier("http://sys", "O2")))
				.conditional("Organization?identifier=http://sys|O2");

			// Test
			myCaptureQueriesListener.clear();
			Bundle response = mySystemDao.transaction(newSrd(), bb.getBundleTyped());

			// Verify
			myCaptureQueriesListener.logSelectQueries();
			assertThat(response.getEntry()).extracting(t -> t.getResponse().getLocation())
				.containsExactly("Patient/P1/_history/2", "Patient/P2/_history/2", "Organization/O1/_history/1", "Organization/O2/_history/1");
			List<String> sql = selectSqlFromClauses();
			if (!theMassIngestionMode) {
				// The updated patients with their current versions
				assertThat(sql).contains("""
					from
					    HFJ_RESOURCE rt1_0
					left join
					    HFJ_RES_VER rht1_0
					        on rt1_0.RES_VER=rht1_0.RES_VER
					        and (rt1_0.RES_ID, rt1_0.PARTITION_ID)=(rht1_0.RES_ID, rht1_0.PARTITION_ID)
					where
					    (
					        (
					            rt1_0.PARTITION_ID='1'
					            and rt1_0.RES_ID in (%s)
					        )
					    )""".formatted(patientPids));
			}
			// The token indexes of the updated patients
			assertThat(sql).contains("""
				from
				    HFJ_RESOURCE rt1_0
				left join
				    HFJ_SPIDX_TOKEN mpt1_0
				        on rt1_0.RES_ID=mpt1_0.RES_ID
				        and rt1_0.PARTITION_ID=mpt1_0.PARTITION_ID
				where
				    (
				        (
				            rt1_0.PARTITION_ID='1'
				            and rt1_0.RES_ID in (%s)
				        )
				    )""".formatted(patientPids));
			// The versions of the conditional-create matches
			assertThat(sql).contains("""
				from
				    HFJ_RESOURCE rt1_0
				where
				    (
				        (
				            rt1_0.PARTITION_ID='2'
				            and rt1_0.RES_ID in (%s)
				        )
				    )""".formatted(organizationPids));
		} finally {
			myStorageSettings.setMassIngestionMode(new JpaStorageSettings().isMassIngestionMode());
		}
	}

	/**
	 * Loading search results reads the tags of the whole page in one statement.
	 *
	 * @see ca.uhn.fhir.jpa.dao.ResourceMetadataExtractorSvcImpl#getTagsBatch(java.util.Collection)
	 */
	@ParameterizedTest
	@EnumSource(value = JpaStorageSettings.TagStorageModeEnum.class, names = {"NON_VERSIONED", "VERSIONED"})
	void testSearch_TagLoadingGroupsByPartition(JpaStorageSettings.TagStorageModeEnum theTagStorageMode) {
		// Setup
		myStorageSettings.setTagStorageMode(theTagStorageMode);
		try {
			myPartitionSelectorInterceptor.withNextPartition(PARTITION_1, () -> {
				createPatient(withId("A1"), withTag("http://tag", "A1"));
				createPatient(withId("B1"), withTag("http://tag", "B1"));
				createPatient(withId("C1"), withTag("http://tag", "C1"));
			});
			myPartitionSelectorInterceptor.withNextPartition(PARTITION_2, () -> {
				createPatient(withId("A2"), withTag("http://tag", "A2"));
				createPatient(withId("B2"), withTag("http://tag", "B2"));
			});
			long[] partition1Pids = {resourcePid(PARTITION_1, "Patient", "A1"), resourcePid(PARTITION_1, "Patient", "B1"), resourcePid(PARTITION_1, "Patient", "C1")};
			long[] partition2Pids = {resourcePid(PARTITION_2, "Patient", "A2"), resourcePid(PARTITION_2, "Patient", "B2")};

			// Test
			myPartitionSelectorInterceptor.setNextPartition(RequestPartitionId.fromPartitionIds(PARTITION_1, PARTITION_2));
			myCaptureQueriesListener.clear();
			List<IBaseResource> actual = myPatientDao.search(SearchParameterMap.newSynchronous(), newSrd()).getAllResources();

			// Verify
			myCaptureQueriesListener.logSelectQueries();
			assertThat(actual).extracting(t -> t.getIdElement().getIdPart() + "=" + t.getMeta().getTag().get(0).getCode())
				.containsExactlyInAnyOrder("A1=A1", "B1=B1", "C1=C1", "A2=A2", "B2=B2");
			if (theTagStorageMode == JpaStorageSettings.TagStorageModeEnum.NON_VERSIONED) {
				assertThat(selectSqlFromClauses()).contains("""
					from
					    HFJ_RES_TAG rt1_0
					left join
					    HFJ_TAG_DEF mt1_0
					        on mt1_0.TAG_ID=rt1_0.TAG_ID
					where
					    (
					        (
					            rt1_0.PARTITION_ID='1'
					            and rt1_0.RES_ID in (%s)
					        )
					        or (
					            rt1_0.PARTITION_ID='2'
					            and rt1_0.RES_ID in (%s)
					        )
					    )""".formatted(inList(partition1Pids), inList(partition2Pids)));
			} else {
				// Versioned tags are keyed by the PID of the current version
				assertThat(selectSqlFromClauses()).contains("""
					from
					    HFJ_HISTORY_TAG rht1_0
					left join
					    HFJ_TAG_DEF mt1_0
					        on mt1_0.TAG_ID=rht1_0.TAG_ID
					where
					    (
					        (
					            rht1_0.PARTITION_ID='1'
					            and rht1_0.RES_VER_PID in (%s)
					        )
					        or (
					            rht1_0.PARTITION_ID='2'
					            and rht1_0.RES_VER_PID in (%s)
					        )
					    )""".formatted(inList(currentVersionPids(partition1Pids)), inList(currentVersionPids(partition2Pids))));
			}
		} finally {
			myStorageSettings.setTagStorageMode(new JpaStorageSettings().getTagStorageMode());
		}
	}

	/**
	 * The bulk export expand step translates the exported PIDs to FHIR IDs and loads
	 * the resources with their tags.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"V2", "V3"})
	void testBulkExportExpandStep_GroupsByPartition(String theStepVersion) {
		// Setup: NON_VERSIONED is the Smile CDR default, VERSIONED is covered by testSearch_TagLoadingGroupsByPartition
		myStorageSettings.setTagStorageMode(JpaStorageSettings.TagStorageModeEnum.NON_VERSIONED);
		try {
			myPartitionSelectorInterceptor.setPartitionIdForResourceType(TestPartitionSelectorInterceptor.RESOURCE_TYPE_ALL, PARTITION_1);
			createPatient(withId("A"), withTag("http://tag", "A"));
			createPatient(withId("B"), withTag("http://tag", "B"));
			createPatient(withId("C"), withTag("http://tag", "C"));

			List<TypedPidJson> ids = runInTransaction(() -> myResourceTableDao.findAll().stream()
				.filter(t -> "Patient".equals(t.getResourceType()))
				.map(t -> new TypedPidJson("Patient", t.getPartitionId().getPartitionId(), t.getId().getId().toString()))
				.toList());
			String patientPids = inList(ids.stream().mapToLong(t -> Long.parseLong(t.getPid())).toArray());
			ResourceIdList resourceIdList = new ResourceIdList();
			resourceIdList.setResourceType("Patient");
			resourceIdList.setIds(ids);

			BulkExportJobParameters parameters = new BulkExportJobParameters();
			StepExecutionDetails<BulkExportJobParameters, ResourceIdList> details = new StepExecutionDetails<>(
				parameters, resourceIdList, new JobInstance(), new WorkChunk().setId("chunk"), mock(IJobStepExecutionServices.class));
			@SuppressWarnings("unchecked")
			IJobDataSink<BulkExportBinaryFileId> sink = mock(IJobDataSink.class);
			IJobStepWorker<BulkExportJobParameters, ResourceIdList, BulkExportBinaryFileId> step =
				"V2".equals(theStepVersion) ? myExpandResourceAndWriteBinaryV2Step : myExpandResourceAndWriteBinaryV3Step;

			myMemoryCacheService.invalidateAllCaches();

			// Test
			myCaptureQueriesListener.clear();
			step.run(details, sink);

			// Verify
			myCaptureQueriesListener.logSelectQueries();
			verify(sink, atLeastOnce()).accept(any(BulkExportBinaryFileId.class));
			List<String> sql = selectSqlFromClauses();
			// The FHIR IDs of the exported PIDs
			assertThat(sql).contains("""
				from
				    HFJ_RESOURCE rt1_0
				where
				    (
				        (
				            rt1_0.PARTITION_ID='1'
				            and rt1_0.RES_ID in (%s)
				        )
				    )""".formatted(patientPids));
			// The tags of the exported resources
			assertThat(sql).contains("""
				from
				    HFJ_RES_TAG rt1_0
				left join
				    HFJ_TAG_DEF mt1_0
				        on mt1_0.TAG_ID=rt1_0.TAG_ID
				where
				    (
				        (
				            rt1_0.PARTITION_ID='1'
				            and rt1_0.RES_ID in (%s)
				        )
				    )""".formatted(patientPids));
		} finally {
			myStorageSettings.setTagStorageMode(new JpaStorageSettings().getTagStorageMode());
		}
	}

	/**
	 * The <code>from</code> clause onward of each select on the current thread, formatted and with the
	 * parameters inlined. The select list is left out because it changes whenever an entity gains a column.
	 */
	private List<String> selectSqlFromClauses() {
		return myCaptureQueriesListener.getSelectQueriesForCurrentThread().stream()
			.map(t -> t.getSql(true, true))
			.map(t -> t.substring(t.indexOf("\n    from\n") + 1).stripIndent().strip())
			.toList();
	}

	private long resourcePid(int thePartitionId, String theResourceType, String theId) {
		return runInTransaction(() -> myIdHelperService.resolveResourceIdentityPid(
			RequestPartitionId.fromPartitionId(thePartitionId), theResourceType, theId, ResolveIdentityMode.includeDeleted().cacheOk()).getId());
	}

	private long[] currentVersionPids(long[] theResourcePids) {
		return runInTransaction(() -> Arrays.stream(theResourcePids)
			.map(pid -> myResourceHistoryTableDao.findAll().stream()
				.filter(t -> t.getResourceId().getId() == pid)
				.findFirst()
				.orElseThrow()
				.getId()
				.getId())
			.toArray());
	}

	/**
	 * @return the PIDs as they appear in an inlined <code>IN</code> list, sorted, e.g. <code>'1', '2'</code>
	 */
	private static String inList(long... thePids) {
		return Arrays.stream(thePids).sorted().mapToObj(t -> "'" + t + "'").collect(Collectors.joining(", "));
	}




	/**
	 * Citus distributes every table on {@code PARTITION_ID}, and rejects {@code FOR UPDATE} on a query that does not
	 * name a single partition.
	 */
	@Test
	void resumeCodeSystemDeletions_locksTheVersionRowByItsPartition() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl("http://example.com/cs");
		codeSystem.setVersion("1");
		codeSystem.setContent(Enumerations.CodeSystemContentMode.COMPLETE);
		codeSystem.addConcept().setCode("A");
		myCodeSystemDao.create(codeSystem, mySrd);
		runInTransaction(() -> myTermCodeSystemVersionDao.findAll().forEach(version -> {
			version.setCodeSystemVersionId("DELETED_" + UUID.randomUUID());
			myTermCodeSystemVersionDao.save(version);
		}));
		myCaptureQueriesListener.clear();

		myTermDeferredStorageSvc.resumeCodeSystemDeletions();

		List<String> lockingWhereClauses = myCaptureQueriesListener.getSelectQueries().stream()
			.map(query -> query.getSql(false, false).toLowerCase())
			.filter(sql -> sql.contains(" from trm_codesystem_ver ") && sql.contains(" for update"))
			.map(sql -> sql.substring(sql.indexOf(" where ")))
			.toList();
		assertThat(lockingWhereClauses).singleElement().asString().contains("partition_id");
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME);
	}

	@Nested
	public class MyTestDefinitions extends TestDefinitions {
		MyTestDefinitions() {
			super(DbpmEnabledTest.this, myPartitionSelectorInterceptor, true, true);
		}
	}


}
