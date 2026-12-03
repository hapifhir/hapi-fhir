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
import ca.uhn.fhir.batch2.model.StatusEnum;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.custom.ImportCustomTerminologyJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.term.api.ITermValueSetPreExpansionSchedulingSvc;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import jakarta.annotation.Nullable;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.apache.commons.lang3.time.DateUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers {@link ITermValueSetPreExpansionSchedulingSvc}: which ValueSets a scheduled pass starts a pre-expansion
 * job for. Storing a CodeSystem only resets the ValueSets that use it to
 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED} (see {@link TermValueSetPreExpansionLifecycleR4Test}),
 * so these passes are what expands them again. The scheduler is disabled in tests, so each test runs the pass itself.
 */
// Created by Claude Opus 5.5
class TermValueSetPreExpansionSchedulingR4Test extends BaseTermR4Test {

	@Autowired
	private ITermValueSetPreExpansionSchedulingSvc mySchedulingSvc;

	/**
	 * Most tests store a CodeSystem right before the pass, which the quiet period would make the pass skip.
	 */
	@BeforeEach
	void turnOffTheQuietPeriod() {
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(0);
	}

	@AfterEach
	void restoreSettings() {
		JpaStorageSettings defaults = new JpaStorageSettings();
		myStorageSettings.setPreExpandValueSets(defaults.isPreExpandValueSets());
		myStorageSettings.setEnableTaskPreExpandValueSets(true);
		myStorageSettings.setPreExpandValueSetsMaxJobsStartedPerPass(defaults.getPreExpandValueSetsMaxJobsStartedPerPass());
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(defaults.getPreExpandValueSetsQuietPeriodMillis());
		schedulingSvcImpl().setClockForUnitTest(Clock.systemUTC());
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedBySecondPass = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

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
	void startPreExpansionJobs_oneVersionHasAJobNotEnded_startsAJobOnlyForTheOtherVersion() {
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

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
		myStorageSettings.setPreExpandValueSetsMaxJobsStartedPerPass(2);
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
		List<String> urlsStartedFirst = preExpansionJobs().stream()
			.map(job -> job.getParameters(PreExpandValueSetParameters.class).getUrl())
			.toList();
		myBatch2JobHelper.awaitNoJobsRunning();
		int startedBySecondPass = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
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
	 * A staging version is the copy a running job writes to. A CodeSystem store can reset it to
	 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED} too, but it is never pre-expanded itself.
	 */
	@Test
	void startPreExpansionJobs_stagingVersionNotExpanded_startsAJobOnlyForTheLiveValueSet() {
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

		// Then it starts one job, for the live ValueSet
		assertThat(started).isEqualTo(1);
		assertThat(preExpansionJobs())
			.singleElement()
			.extracting(job -> job.getParameters(PreExpandValueSetParameters.class).getVersion())
			.isNull();
	}

	@Test
	void startPreExpansionJobs_startsTheJobWithASystemRequestOnTheValueSetsPartition() {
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
			mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
		} finally {
			myInterceptorRegistry.unregisterAllAnonymousInterceptors();
		}

		// Then the job is created with a system request on the ValueSet's partition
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
		int started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

		// Then it starts no job
		assertThat(started).isZero();
		assertThat(preExpansionJobs()).isEmpty();
		assertThat(findTermValueSet(VS_URL, null).getExpansionStatus())
			.isEqualTo(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
	}

	@Test
	void startPreExpansionJobs_codeSystemStoredWithinTheQuietPeriod_startsNoJobUntilTheQuietPeriodHasPassed() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet reset by a CodeSystem update, and a quiet period of two minutes
		givenValueSetResetByACodeSystemUpdate();
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(2 * DateUtils.MILLIS_PER_MINUTE);
		Instant now = Instant.now();

		// When a pass runs now, and another three minutes later
		setClock(now);
		int startedWithinTheQuietPeriod = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
		setClock(now.plus(Duration.ofMinutes(3)));
		int startedAfterTheQuietPeriod = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();

		// Then only the later pass starts a job
		assertThat(startedWithinTheQuietPeriod).isZero();
		assertThat(startedAfterTheQuietPeriod).isEqualTo(1);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	@Test
	void startPreExpansionJobs_terminologyImportJobNotEnded_startsNoJob() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that needs a job, no CodeSystem stored within the quiet period, and an import job not ended
		givenValueSetStoredWithoutAJob();
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(2 * DateUtils.MILLIS_PER_MINUTE);
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(2 * DateUtils.MILLIS_PER_MINUTE);
		setClock(Instant.now().plus(Duration.ofMinutes(3)));
		myBatch2JobHelper.enableMaintenanceRunner(false);
		String importJobId = storeImportJobNotEnded();

		// When a pass runs
		int started;
		try {
			started = mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
		} finally {
			runInTransaction(() -> myJobPersistence.deleteInstanceAndChunks(importJobId));
		}

		// Then it starts no job
		assertThat(started).isZero();
		assertThat(preExpansionJobs()).isEmpty();
	}

	/**
	 * Terminology that keeps changing must not hold back pre-expansion for ever: once passes have been skipped for
	 * 30 minutes, the next one runs.
	 */
	@Test
	void startPreExpansionJobs_terminologyChangingForLongerThanTheMaximumDeferral_startsJobsAnyway() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that needs a job, while an import job has not ended
		givenValueSetStoredWithoutAJob();
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(2 * DateUtils.MILLIS_PER_MINUTE);
		myStorageSettings.setPreExpandValueSetsQuietPeriodMillis(2 * DateUtils.MILLIS_PER_MINUTE);
		myBatch2JobHelper.enableMaintenanceRunner(false);
		String importJobId = storeImportJobNotEnded();
		Instant firstPass = Instant.now();
		AtomicReference<Instant> now = new AtomicReference<>(firstPass);
		schedulingSvcImpl().setClockForUnitTest(new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId theZone) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Instant instant() {
				return now.get();
			}
		});

		// When passes run at the start, after 29 minutes and after 31 minutes
		List<Integer> started = new ArrayList<>();
		try {
			for (Duration elapsed : List.of(Duration.ZERO, Duration.ofMinutes(29), Duration.ofMinutes(31))) {
				now.set(firstPass.plus(elapsed));
				started.add(mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets());
			}
		} finally {
			runInTransaction(() -> myJobPersistence.deleteInstanceAndChunks(importJobId));
		}

		// Then only the last one starts a job
		assertThat(started).containsExactly(0, 0, 1);
	}

	private void givenValueSetResetByACodeSystemUpdate() {
		CodeSystem codeSystem = newCodeSystemHolding(CS_URL, "A");
		codeSystem.setId("cs-reset-within-quiet-period");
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

	private String storeImportJobNotEnded() {
		JobInstance instance = new JobInstance();
		instance.setJobDefinitionId(ImportCustomTerminologyJobAppCtx.JOB_ID_IMPORT_CUSTOM_TERMINOLOGY);
		instance.setJobDefinitionVersion(1);
		instance.setStatus(StatusEnum.QUEUED);
		instance.setParameters("{}");
		return runInTransaction(() -> myJobPersistence.storeNewInstance(newSrd(), instance));
	}

	private void setClock(Instant theNow) {
		schedulingSvcImpl().setClockForUnitTest(Clock.fixed(theNow, ZoneOffset.UTC));
	}

	private TermValueSetPreExpansionSchedulingSvcImpl schedulingSvcImpl() {
		return (TermValueSetPreExpansionSchedulingSvcImpl) mySchedulingSvc;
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
