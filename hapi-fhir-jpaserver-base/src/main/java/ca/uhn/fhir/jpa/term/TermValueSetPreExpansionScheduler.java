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

import ca.uhn.fhir.batch2.api.IJobCoordinator;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.custom.ImportCustomTerminologyJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.icd.ImportIcdJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.loinc.ImportLoincJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.snomedct.ImportSnomedCtJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.dao.data.IResourceTableDao;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetDao;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.entity.PartitionablePartitionId;
import ca.uhn.fhir.jpa.model.sched.HapiJob;
import ca.uhn.fhir.jpa.model.sched.IHasScheduledJobs;
import ca.uhn.fhir.jpa.model.sched.ISchedulerService;
import ca.uhn.fhir.jpa.model.sched.ScheduledJobDefinition;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.time.DateUtils;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.apache.commons.lang3.StringUtils.defaultIfBlank;

/**
 * Starts pre-expansion jobs for the {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED} ValueSets, such as those
 * a CodeSystem store has reset, since that store does not start them, or those stored while pre-expansion was
 * disabled. A clustered scheduled job runs it every minute.
 */
// Created by Claude Opus 5.5
public class TermValueSetPreExpansionScheduler implements IHasScheduledJobs {
	public static final int MAX_JOBS_STARTED_PER_PASS = 50;
	public static final Duration QUIET_PERIOD = Duration.ofMinutes(2);

	private static final Logger ourLog = LoggerFactory.getLogger(TermValueSetPreExpansionScheduler.class);
	private static final long PASS_INTERVAL_MILLIS = DateUtils.MILLIS_PER_MINUTE;
	private static final int PAGE_SIZE = 100;
	private static final List<String> TERMINOLOGY_IMPORT_JOB_IDS = List.of(
			ImportCustomTerminologyJobAppCtx.JOB_ID_IMPORT_CUSTOM_TERMINOLOGY,
			ImportLoincJobAppCtx.JOB_ID_IMPORT_TERM_LOINC,
			ImportSnomedCtJobAppCtx.JOB_ID_IMPORT_TERM_SNOMED_CT,
			ImportIcdJobAppCtx.JOB_ID_IMPORT_ICD_10,
			ImportIcdJobAppCtx.JOB_ID_IMPORT_ICD_10_CM);

	private final JpaStorageSettings myStorageSettings;
	private final PartitionSettings myPartitionSettings;
	private final ITermValueSetDao myTermValueSetDao;
	private final IResourceTableDao myResourceTableDao;
	private final IJobCoordinator myJobCoordinator;
	private final IHapiTransactionService myTxService;
	private int myMaxJobsStartedPerPass = MAX_JOBS_STARTED_PER_PASS;
	private Duration myQuietPeriod = QUIET_PERIOD;
	private Clock myClock = Clock.systemUTC();

	public TermValueSetPreExpansionScheduler(
			@Nonnull JpaStorageSettings theStorageSettings,
			@Nonnull PartitionSettings thePartitionSettings,
			@Nonnull ITermValueSetDao theTermValueSetDao,
			@Nonnull IResourceTableDao theResourceTableDao,
			@Nonnull IJobCoordinator theJobCoordinator,
			@Nonnull IHapiTransactionService theTxService) {
		myStorageSettings = theStorageSettings;
		myPartitionSettings = thePartitionSettings;
		myTermValueSetDao = theTermValueSetDao;
		myResourceTableDao = theResourceTableDao;
		myJobCoordinator = theJobCoordinator;
		myTxService = theTxService;
	}

	/**
	 * Starts a pre-expansion job, on the ValueSet's partition, for each
	 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED NOT_EXPANDED} ValueSet that has no job that has not
	 * ended, oldest first and at most {@link #MAX_JOBS_STARTED_PER_PASS}. Starts none unless pre-expansion and its
	 * task are enabled, nor within {@link #QUIET_PERIOD} of a CodeSystem being stored or while a terminology upload
	 * job is running. A job that cannot be started is logged and left for the next pass.
	 *
	 * @return the number of jobs started
	 */
	public int startPreExpansionJobsForNotExpandedValueSets() {
		if (!myStorageSettings.isPreExpandValueSets() || !myStorageSettings.isEnableTaskPreExpandValueSets()) {
			return 0;
		}
		if (!hasNotExpandedValueSet()) {
			return 0;
		}
		String terminologyChange = findTerminologyChange();
		if (terminologyChange != null) {
			ourLog.debug("Not starting pre-expansion jobs yet, because {}", terminologyChange);
			return 0;
		}

		Set<UrlAndVersion> valueSetsWithJob = findValueSetsWithPreExpansionJobNotEnded();
		int started = 0;
		for (PreExpansionTarget target : findValueSetsToPreExpand(valueSetsWithJob)) {
			if (startPreExpansionJob(target)) {
				started++;
			}
		}

		if (started > 0) {
			ourLog.info("Started {} pre-expansion jobs for ValueSets that were not pre-expanded", started);
		}
		return started;
	}

	private boolean hasNotExpandedValueSet() {
		return myTxService.withSystemRequestOnDefaultPartition().readOnly().execute(() -> myTermValueSetDao
				.findNotStagingByExpansionStatus(PageRequest.of(0, 1), TermValueSetPreExpansionStatusEnum.NOT_EXPANDED)
				.hasContent());
	}

	/**
	 * @return why terminology is still changing, or {@literal null} if it has been left unchanged for the quiet
	 * period, so that no job is started for a ValueSet that a package install or terminology upload is still
	 * resetting
	 */
	@Nullable
	private String findTerminologyChange() {
		if (myQuietPeriod.isZero()) {
			return null;
		}

		Instant quietSince = myClock.instant().minus(myQuietPeriod);
		Date lastCodeSystemUpdate = myTxService
				.withSystemRequestOnDefaultPartition()
				.readOnly()
				.execute(() -> myResourceTableDao.findLastUpdatedOfType("CodeSystem"));
		if (lastCodeSystemUpdate != null && lastCodeSystemUpdate.toInstant().isAfter(quietSince)) {
			return "a CodeSystem was stored at " + lastCodeSystemUpdate.toInstant();
		}

		for (String jobDefinitionId : TERMINOLOGY_IMPORT_JOB_IDS) {
			if (!myJobCoordinator
					.getInstancesbyJobDefinitionIdAndEndedStatus(jobDefinitionId, false, 1, 0)
					.isEmpty()) {
				return "a " + jobDefinitionId + " job has not ended";
			}
		}
		return null;
	}

	private Set<UrlAndVersion> findValueSetsWithPreExpansionJobNotEnded() {
		Set<UrlAndVersion> retVal = new HashSet<>();
		for (int pageIndex = 0; ; pageIndex++) {
			List<JobInstance> instances = myJobCoordinator.getInstancesbyJobDefinitionIdAndEndedStatus(
					PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET, false, PAGE_SIZE, pageIndex);
			for (JobInstance instance : instances) {
				// A job started by ID has its URL and version filled in by its parameters validator
				PreExpandValueSetParameters parameters = instance.getParameters(PreExpandValueSetParameters.class);
				retVal.add(UrlAndVersion.of(parameters.getUrl(), parameters.getVersion()));
			}
			if (instances.size() < PAGE_SIZE) {
				return retVal;
			}
		}
	}

	private List<PreExpansionTarget> findValueSetsToPreExpand(Set<UrlAndVersion> theValueSetsToSkip) {
		return myTxService.withSystemRequestOnDefaultPartition().readOnly().execute(() -> {
			List<PreExpansionTarget> retVal = new ArrayList<>();
			Slice<TermValueSet> page;
			int pageIndex = 0;
			do {
				page = myTermValueSetDao.findNotStagingByExpansionStatus(
						PageRequest.of(pageIndex++, PAGE_SIZE), TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
				for (TermValueSet valueSet : page) {
					if (retVal.size() == myMaxJobsStartedPerPass) {
						return retVal;
					}
					if (!theValueSetsToSkip.contains(UrlAndVersion.of(valueSet.getUrl(), valueSet.getVersion()))) {
						retVal.add(new PreExpansionTarget(
								valueSet.getResource()
										.getIdDt()
										.toUnqualifiedVersionless()
										.getValue(),
								valueSet.getUrl(),
								valueSet.getVersion(),
								PartitionablePartitionId.toRequestPartitionId(
										valueSet.getPartitionId(), myPartitionSettings)));
					}
				}
			} while (page.hasNext());
			return retVal;
		});
	}

	/**
	 * Starts the job the way storing the ValueSet does, by ID and with a system request on the ValueSet's partition.
	 */
	private boolean startPreExpansionJob(PreExpansionTarget theTarget) {
		PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
		parameters.setId(theTarget.resourceId());

		JobInstanceStartRequest startRequest = new JobInstanceStartRequest();
		startRequest.setJobDefinitionId(PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET);
		startRequest.setParameters(parameters);

		ourLog.info(
				"Submitting pre-expansion job for ValueSet[url={}, version={}], which is not pre-expanded",
				theTarget.url(),
				theTarget.version());
		try {
			myJobCoordinator.startInstance(
					SystemRequestDetails.forRequestPartitionId(theTarget.partitionId()), startRequest);
			return true;
		} catch (RuntimeException e) {
			// One ValueSet must not keep the others from being pre-expanded. The next pass tries it again.
			ourLog.atWarn()
					.setMessage("Failed to start the pre-expansion job for ValueSet[url={}, version={}]")
					.addArgument(theTarget.url())
					.addArgument(theTarget.version())
					.setCause(e)
					.log();
			return false;
		}
	}

	void setMaxJobsStartedPerPassForUnitTest(int theMaxJobsStartedPerPass) {
		myMaxJobsStartedPerPass = theMaxJobsStartedPerPass;
	}

	/**
	 * {@link Duration#ZERO} starts jobs whatever terminology is doing.
	 */
	public void setQuietPeriodForUnitTest(@Nonnull Duration theQuietPeriod) {
		myQuietPeriod = theQuietPeriod;
	}

	void setClockForUnitTest(@Nonnull Clock theClock) {
		myClock = theClock;
	}

	@Override
	public void scheduleJobs(ISchedulerService theSchedulerService) {
		ScheduledJobDefinition jobDefinition = new ScheduledJobDefinition();
		jobDefinition.setId(PreExpandNotExpandedValueSetsJob.class.getName());
		jobDefinition.setJobClass(PreExpandNotExpandedValueSetsJob.class);
		theSchedulerService.scheduleClusteredJob(PASS_INTERVAL_MILLIS, jobDefinition);
	}

	public static class PreExpandNotExpandedValueSetsJob implements HapiJob {
		@Autowired
		private TermValueSetPreExpansionScheduler myScheduler;

		@Override
		public void execute(@Nullable JobExecutionContext theContext) {
			myScheduler.startPreExpansionJobsForNotExpandedValueSets();
		}
	}

	private record UrlAndVersion(String url, @Nullable String version) {
		static UrlAndVersion of(String theUrl, @Nullable String theVersion) {
			return new UrlAndVersion(theUrl, defaultIfBlank(theVersion, null));
		}
	}

	private record PreExpansionTarget(
			String resourceId, String url, @Nullable String version, RequestPartitionId partitionId) {}
}
