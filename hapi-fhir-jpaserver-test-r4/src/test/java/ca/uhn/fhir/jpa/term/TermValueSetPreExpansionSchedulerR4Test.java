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

import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.batch2.model.StatusEnum;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.custom.ImportCustomTerminologyJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.sched.ISchedulerService;
import ca.uhn.fhir.jpa.model.sched.ScheduledJobDefinition;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.util.Batch2JobDefinitionConstants;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.time.DateUtils;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Tests which ValueSets a pass of {@link TermValueSetPreExpansionScheduler} starts a pre-expansion job for. The
 * scheduler is off in tests, so each test runs the pass itself.
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionSchedulerR4Test extends BaseTermR4Test {

	@Autowired
	private TermValueSetPreExpansionScheduler myScheduler;

	@AfterEach
	void restoreSettings() {
		JpaStorageSettings defaults = new JpaStorageSettings();
		myStorageSettings.setPreExpandValueSets(defaults.isPreExpandValueSets());
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		myScheduler.setMaxRunningJobsForUnitTest(TermValueSetPreExpansionScheduler.MAX_RUNNING_JOBS);
		myScheduler.setPageSizeForUnitTest(100);
		myBatch2JobHelper.enableMaintenanceRunner(true);
	}

	@Test
	void startPreExpansionJobs_codeSystemStoreResetTheExpansion_startsOneJobThatExpandsTheNewCodes() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet pre-expanded with A, whose CodeSystem is then updated to hold only B
		CodeSystem codeSystem = newCodeSystemHolding(CS_URL, "A");
		codeSystem.setId("cs-reset-by-store");
		myCodeSystemDao.update(codeSystem, mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		codeSystem.getConcept().clear();
		codeSystem.addConcept().setCode("B").setDisplay("Code B");
		myCodeSystemDao.update(codeSystem, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
		int jobCountBefore = preExpansionJobs().size();

		// When a pass runs, and runs again once its job has ended
		int started = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedBySecondPass = myScheduler.startPreExpansionJobs();

		// Then the first pass starts one job, which stores B, and the second starts none
		assertThat(started).isEqualTo(1);
		assertThat(startedBySecondPass).isZero();
		assertThat(preExpansionJobs()).hasSize(jobCountBefore + 1);
		TermValueSet termValueSet = findTermValueSet(VS_URL, null);
		assertThat(termValueSet.getExpansionStatus()).isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(storedExpansionCodes(VS_URL)).containsExactly("B");
	}

	@Test
	void startPreExpansionJobs_failedValueSetResetByCodeSystemCreate_expandsItAndClearsTheError() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet whose pre-expansion failed because its CodeSystem was missing, and which the creation of
		// that CodeSystem then reset
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the ValueSet is expanded with A and its error is cleared
		assertThat(started).isEqualTo(1);
		TermValueSet termValueSet = findTermValueSet(VS_URL, null);
		assertThat(termValueSet.getExpansionStatus()).isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(termValueSet.getExpansionError()).isNull();
		assertThat(storedExpansionCodes(VS_URL)).containsExactly("A");
	}

	/**
	 * A failed ValueSet is retried only once something it uses changes, so that one that can never expand is not
	 * retried by every pass.
	 */
	@Test
	void startPreExpansionJobs_failedValueSet_startsNoJob() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet whose pre-expansion failed because its CodeSystem is missing
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		int jobCountBefore = preExpansionJobs().size();

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts no job and the ValueSet stays failed
		assertThat(started).isZero();
		assertThat(preExpansionJobs()).hasSize(jobCountBefore);
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
	}

	/**
	 * Two versions of one ValueSet URL, so that a job for one version is not taken for a job for the other.
	 */
	@Test
	void startPreExpansionJobs_oneVersionHasAJobRunning_startsAJobOnlyForTheOtherVersion() {
		myStorageSettings.setPreExpandValueSets(true);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given version 1 stored while no job was started for it, and version 2 stored with its job not run yet
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, "1"), mySrd);
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		myBatch2JobHelper.enableMaintenanceRunner(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, "2"), mySrd);
		assertThat(preExpansionJobs()).hasSize(1);

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts a job for version 1 only
		assertThat(started).isEqualTo(1);
		assertThat(preExpansionJobs())
			.extracting(job -> job.getParameters(PreExpandValueSetParameters.class).getVersion())
			.containsExactlyInAnyOrder("1", "2");
		myBatch2JobHelper.enableMaintenanceRunner(true);
		myBatch2JobHelper.awaitNoJobsRunning();
		assertThat(findTermValueSet(VS_URL, "1").getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		assertThat(findTermValueSet(VS_URL, "2").getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
	}

	@Test
	void startPreExpansionJobs_moreValueSetsThanTheMaximum_startsTheMaximumOldestFirst() {
		myStorageSettings.setPreExpandValueSets(true);
		myScheduler.setMaxRunningJobsForUnitTest(2);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given three ValueSets stored while no job was started for them
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		List<String> urls = List.of(VS_URL, VS_URL_2, VS_URL + "3");
		for (String url : urls) {
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(url, null), mySrd);
		}
		myStorageSettings.setEnableTaskPreExpandValueSets(true);

		// When a pass runs, and runs again once its jobs have ended
		int started = myScheduler.startPreExpansionJobs();
		List<String> urlsStartedFirst = preExpansionJobs().stream()
			.map(job -> job.getParameters(PreExpandValueSetParameters.class).getUrl())
			.toList();
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedBySecondPass = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the first pass starts jobs for the two oldest, and the second for the last
		assertThat(started).isEqualTo(2);
		assertThat(urlsStartedFirst).containsExactlyInAnyOrder(VS_URL, VS_URL_2);
		assertThat(startedBySecondPass).isEqualTo(1);
		for (String url : urls) {
			assertThat(findTermValueSet(url, null).getExpansionStatus())
				.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		}
	}

	/**
	 * The pass goes oldest first, so a ValueSet whose job cannot be started must not keep the others from being
	 * pre-expanded.
	 */
	@Test
	void startPreExpansionJobs_startOfOneJobFails_startsTheOthersAndReturnsTheirCount() {
		myStorageSettings.setPreExpandValueSets(true);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given three ValueSets stored while no job was started for them, and the start of the oldest one's job failing
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		List<String> urls = List.of(VS_URL, VS_URL_2, VS_URL + "3");
		List<String> ids = new ArrayList<>();
		for (String url : urls) {
			ids.add(myValueSetDao
				.create(newValueSetIncludingWholeCodeSystem(url, null), mySrd)
				.getId()
				.toUnqualifiedVersionless()
				.getValue());
		}
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		myInterceptorRegistry.registerAnonymousInterceptor(Pointcut.STORAGE_PRECREATE_BATCH_JOB_INSTANCE, (pointcut, params) -> {
			PreExpandValueSetParameters parameters =
				params.get(JobInstanceStartRequest.class).getParameters(PreExpandValueSetParameters.class);
			if (ids.get(0).equals(parameters.getId())) {
				throw new IllegalStateException("Job start failed");
			}
		});

		// When a pass runs, and runs again once the start no longer fails and the jobs have ended
		int started;
		try {
			started = myScheduler.startPreExpansionJobs();
		} finally {
			myInterceptorRegistry.unregisterAllAnonymousInterceptors();
		}
		List<String> urlsStartedFirst = preExpansionJobs().stream()
			.map(job -> job.getParameters(PreExpandValueSetParameters.class).getUrl())
			.toList();
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedBySecondPass = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the first pass starts and counts the jobs of the other two, and the second starts the oldest one's
		assertThat(started).isEqualTo(2);
		assertThat(urlsStartedFirst).containsExactlyInAnyOrder(VS_URL_2, VS_URL + "3");
		assertThat(startedBySecondPass).isEqualTo(1);
		for (String url : urls) {
			assertThat(findTermValueSet(url, null).getExpansionStatus())
				.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		}
	}

	/**
	 * Jobs a pass started are still queued or running when the next pass runs, as when the passes come faster than
	 * the jobs end, so that pass starts none beyond the maximum.
	 */
	@Test
	void startPreExpansionJobs_jobsOfAnEarlierPassStillRunning_startsOnlyUpToTheMaximumRunning() {
		myStorageSettings.setPreExpandValueSets(true);
		myScheduler.setMaxRunningJobsForUnitTest(2);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given three ValueSets stored while no job was started for them
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		List<String> urls = List.of(VS_URL, VS_URL_2, VS_URL + "3");
		for (String url : urls) {
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(url, null), mySrd);
		}
		myStorageSettings.setEnableTaskPreExpandValueSets(true);

		// When a pass runs, runs again while its jobs have not ended, and runs a third time once they have
		myBatch2JobHelper.enableMaintenanceRunner(false);
		int startedByFirstPass = myScheduler.startPreExpansionJobs();
		int startedBySecondPass = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.enableMaintenanceRunner(true);
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedByThirdPass = myScheduler.startPreExpansionJobs();
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the second pass starts none, and the third starts the last
		assertThat(startedByFirstPass).isEqualTo(2);
		assertThat(startedBySecondPass).isZero();
		assertThat(startedByThirdPass).isEqualTo(1);
		for (String url : urls) {
			assertThat(findTermValueSet(url, null).getExpansionStatus())
				.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		}
	}

	/**
	 * A page size of one, so that the queued jobs are read over several pages.
	 */
	@Test
	void startPreExpansionJobs_queuedJobsOnSeveralPages_startsAJobOnlyForTheValueSetWithoutOne() {
		myStorageSettings.setPreExpandValueSets(true);
		myScheduler.setPageSizeForUnitTest(1);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given a ValueSet stored while no job was started for it, then two stored with their jobs not run yet
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL + "3", null), mySrd);
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		myBatch2JobHelper.enableMaintenanceRunner(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL_2, null), mySrd);
		assertThat(preExpansionJobs()).hasSize(2);

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts a job only for the ValueSet that had none
		assertThat(started).isEqualTo(1);
		assertThat(preExpansionJobs())
			.extracting(job -> job.getParameters(PreExpandValueSetParameters.class).getUrl())
			.containsExactlyInAnyOrder(VS_URL, VS_URL_2, VS_URL + "3");
		myBatch2JobHelper.enableMaintenanceRunner(true);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	@Test
	void scheduleJobs_schedulesAClusteredPassEveryTenSeconds() {
		ISchedulerService schedulerService = mock(ISchedulerService.class);

		myScheduler.scheduleJobs(schedulerService);

		verify(schedulerService).scheduleClusteredJob(eq(10 * DateUtils.MILLIS_PER_SECOND), any(ScheduledJobDefinition.class));
	}

	/**
	 * A staging version is the row a running job writes its codes to. Storing a CodeSystem can reset it to
	 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED} too, but it is never pre-expanded itself.
	 */
	@Test
	void startPreExpansionJobs_stagingVersionNotExpanded_startsAJobOnlyForTheActiveVersion() {
		myStorageSettings.setPreExpandValueSets(true);
		myCodeSystemDao.create(newCodeSystemHolding(CS_URL, "A"), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Given a ValueSet and its staging version, both NOT_EXPANDED, with no job
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		String stagingVersion = myTermValueSetStorageSvc.startStagingVersion(VS_URL, null, "ended-job-instance");
		runInTransaction(() -> myTermValueSetDao.findAll().forEach(valueSet -> {
			valueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
			myTermValueSetDao.save(valueSet);
		}));
		assertThat(findTermValueSet(VS_URL, stagingVersion).isStagingVersion()).isTrue();

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts one job, for the active version
		assertThat(started).isEqualTo(1);
		assertThat(preExpansionJobs())
			.singleElement()
			.extracting(job -> job.getParameters(PreExpandValueSetParameters.class).getVersion())
			.isNull();
	}

	@Test
	void startPreExpansionJobs_startsTheJobWithASystemRequestOnTheDefaultPartition() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet stored while no job was started for it, and the request each job is created with recorded
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		List<RequestDetails> jobRequests = new ArrayList<>();
		myInterceptorRegistry.registerAnonymousInterceptor(
			Pointcut.STORAGE_PRECREATE_BATCH_JOB_INSTANCE,
			(pointcut, params) -> jobRequests.add(params.get(RequestDetails.class)));

		// When a pass runs
		try {
			myScheduler.startPreExpansionJobs();
		} finally {
			myInterceptorRegistry.unregisterAllAnonymousInterceptors();
		}

		// Then the job is created with a system request on the default partition, which holds every ValueSet
		assertThat(jobRequests)
			.singleElement()
			.isInstanceOfSatisfying(SystemRequestDetails.class, request -> assertThat(request.getRequestPartitionId())
				.isEqualTo(myPartitionSettings.getDefaultRequestPartitionId()));
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	@Test
	void startPreExpansionJobs_preExpansionTaskDisabled_startsNoJob() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet stored while the pre-expansion task is disabled
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts no job
		assertThat(started).isZero();
		assertThat(preExpansionJobs()).isEmpty();
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
	}

	@Test
	void startPreExpansionJobs_codeSystemStoredRightBeforeThePass_startsAJob() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet reset by a CodeSystem update just now
		givenValueSetResetByACodeSystemUpdate();

		// When a pass runs
		int started = myScheduler.startPreExpansionJobs();

		// Then it starts a job
		assertThat(started).isEqualTo(1);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	@ParameterizedTest
	@ValueSource(
			strings = {
				ImportCustomTerminologyJobAppCtx.JOB_ID_IMPORT_CUSTOM_TERMINOLOGY,
				Batch2JobDefinitionConstants.INSTALL_PACKAGE
			})
	void startPreExpansionJobs_terminologyImportOrPackageInstallJobRunning_startsNoJob(String theJobDefinitionId) {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that needs a job, and a terminology import or package install job not ended
		givenValueSetStoredWithoutAJob();
		myBatch2JobHelper.enableMaintenanceRunner(false);
		String jobId = storeQueuedJob(theJobDefinitionId);

		// When a pass runs
		int started;
		try {
			started = myScheduler.startPreExpansionJobs();
		} finally {
			runInTransaction(() -> myJobPersistence.deleteInstanceAndChunks(jobId));
		}

		// Then it starts no job
		assertThat(started).isZero();
		assertThat(preExpansionJobs()).isEmpty();
	}

	private void givenValueSetResetByACodeSystemUpdate() {
		CodeSystem codeSystem = newCodeSystemHolding(CS_URL, "A");
		codeSystem.setId("cs-reset");
		myCodeSystemDao.update(codeSystem, mySrd);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		codeSystem.addConcept().setCode("B").setDisplay("Code B");
		myCodeSystemDao.update(codeSystem, mySrd);
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
	}

	private void givenValueSetStoredWithoutAJob() {
		myStorageSettings.setEnableTaskPreExpandValueSets(false);
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, null), mySrd);
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
	}

	private String storeQueuedJob(String theJobDefinitionId) {
		JobInstance instance = new JobInstance();
		instance.setJobDefinitionId(theJobDefinitionId);
		instance.setJobDefinitionVersion(1);
		instance.setStatus(StatusEnum.QUEUED);
		instance.setParameters("{}");
		return runInTransaction(() -> myJobPersistence.storeNewInstance(newSrd(), instance));
	}

	private List<JobInstance> preExpansionJobs() {
		return myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET);
	}

	private TermValueSet findTermValueSet(String theUrl, @Nullable String theVersion) {
		return runInTransaction(() -> theVersion == null
			? myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl).orElseThrow()
			: myTermValueSetDao.findTermValueSetByUrlAndVersion(theUrl, theVersion).orElseThrow());
	}

	private List<String> storedExpansionCodes(String theValueSetUrl) {
		return runInTransaction(() -> myTermValueSetConceptDao.findAll().stream()
			.filter(concept -> theValueSetUrl.equals(concept.getValueSet().getUrl()))
			.map(TermValueSetConcept::getCode)
			.sorted()
			.toList());
	}

	private static CodeSystem newCodeSystemHolding(String theUrl, String theCode) {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(theUrl);
		codeSystem.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		codeSystem.setStatus(Enumerations.PublicationStatus.ACTIVE);
		codeSystem.addConcept().setCode(theCode).setDisplay("Code " + theCode);
		return codeSystem;
	}

	private static ValueSet newValueSetIncludingWholeCodeSystem(String theUrl, @Nullable String theVersion) {
		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(theUrl);
		valueSet.setVersion(theVersion);
		valueSet.setStatus(Enumerations.PublicationStatus.ACTIVE);
		valueSet.getCompose().addInclude().setSystem(CS_URL);
		return valueSet;
	}
}
