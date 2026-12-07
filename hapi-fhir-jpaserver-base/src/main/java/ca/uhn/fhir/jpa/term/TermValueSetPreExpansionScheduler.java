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
import ca.uhn.fhir.util.Batch2JobDefinitionConstants;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.time.DateUtils;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.apache.commons.lang3.StringUtils.defaultIfBlank;

/**
 * Starts pre-expansion jobs for the {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED} ValueSets, such as those
 * a CodeSystem store has reset, since that store does not start them, or those stored while pre-expansion was
 * disabled. A clustered scheduled job runs it every 10 seconds.
 */
// Created by Claude Opus 5.5
public class TermValueSetPreExpansionScheduler implements IHasScheduledJobs {
	public static final int MAX_JOBS_NOT_ENDED = 50;

	private static final Logger ourLog = LoggerFactory.getLogger(TermValueSetPreExpansionScheduler.class);
	private static final long PASS_INTERVAL_MILLIS = 10 * DateUtils.MILLIS_PER_SECOND;
	private static final int PAGE_SIZE = 100;
	private static final List<String> TERMINOLOGY_CHANGING_JOB_IDS = List.of(
			ImportCustomTerminologyJobAppCtx.JOB_ID_IMPORT_CUSTOM_TERMINOLOGY,
			ImportLoincJobAppCtx.JOB_ID_IMPORT_TERM_LOINC,
			ImportSnomedCtJobAppCtx.JOB_ID_IMPORT_TERM_SNOMED_CT,
			ImportIcdJobAppCtx.JOB_ID_IMPORT_ICD_10,
			ImportIcdJobAppCtx.JOB_ID_IMPORT_ICD_10_CM,
			Batch2JobDefinitionConstants.INSTALL_PACKAGE);

	private final JpaStorageSettings myStorageSettings;
	private final PartitionSettings myPartitionSettings;
	private final ITermValueSetDao myTermValueSetDao;
	private final IJobCoordinator myJobCoordinator;
	private final IHapiTransactionService myTxService;
	private int myMaxJobsNotEnded = MAX_JOBS_NOT_ENDED;

	public TermValueSetPreExpansionScheduler(
			@Nonnull JpaStorageSettings theStorageSettings,
			@Nonnull PartitionSettings thePartitionSettings,
			@Nonnull ITermValueSetDao theTermValueSetDao,
			@Nonnull IJobCoordinator theJobCoordinator,
			@Nonnull IHapiTransactionService theTxService) {
		myStorageSettings = theStorageSettings;
		myPartitionSettings = thePartitionSettings;
		myTermValueSetDao = theTermValueSetDao;
		myJobCoordinator = theJobCoordinator;
		myTxService = theTxService;
	}

	/**
	 * Starts a pre-expansion job, on the ValueSet's partition, for each
	 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED NOT_EXPANDED} ValueSet that has no job that has not
	 * ended, oldest first, until {@link #MAX_JOBS_NOT_ENDED} pre-expansion jobs, however started, have not ended.
	 * Starts none unless pre-expansion and its task are enabled, nor while a terminology upload or asynchronous
	 * package install job is running. A job that cannot be started is logged and left for the next pass.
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
		String terminologyChangingJob = findTerminologyChangingJobNotEnded();
		if (terminologyChangingJob != null) {
			ourLog.debug("Not starting pre-expansion jobs yet, because a {} job has not ended", terminologyChangingJob);
			return 0;
		}

		List<UrlAndVersion> jobsNotEnded = findValueSetsOfPreExpansionJobsNotEnded();
		int jobsToStart = myMaxJobsNotEnded - jobsNotEnded.size();
		if (jobsToStart <= 0) {
			ourLog.debug("Not starting pre-expansion jobs yet, because {} have not ended", jobsNotEnded.size());
			return 0;
		}

		int started = 0;
		for (PreExpansionTarget target : findValueSetsToPreExpand(new HashSet<>(jobsNotEnded), jobsToStart)) {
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
	 * @return the definition ID of a terminology upload or asynchronous package install job that has not ended, or
	 * {@literal null} if there is none, so that no job is started for a ValueSet that the job is still resetting
	 */
	@Nullable
	private String findTerminologyChangingJobNotEnded() {
		for (String jobDefinitionId : TERMINOLOGY_CHANGING_JOB_IDS) {
			if (!myJobCoordinator
					.getInstancesbyJobDefinitionIdAndEndedStatus(jobDefinitionId, false, 1, 0)
					.isEmpty()) {
				return jobDefinitionId;
			}
		}
		return null;
	}

	/**
	 * @return the ValueSet of each pre-expansion job that has not ended, once per job
	 */
	private List<UrlAndVersion> findValueSetsOfPreExpansionJobsNotEnded() {
		List<UrlAndVersion> retVal = new ArrayList<>();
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

	private List<PreExpansionTarget> findValueSetsToPreExpand(Set<UrlAndVersion> theValueSetsToSkip, int theLimit) {
		return myTxService.withSystemRequestOnDefaultPartition().readOnly().execute(() -> {
			List<PreExpansionTarget> retVal = new ArrayList<>();
			Slice<TermValueSet> page;
			int pageIndex = 0;
			do {
				page = myTermValueSetDao.findNotStagingByExpansionStatus(
						PageRequest.of(pageIndex++, PAGE_SIZE), TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
				for (TermValueSet valueSet : page) {
					if (retVal.size() == theLimit) {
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

	void setMaxJobsNotEndedForUnitTest(int theMaxJobsNotEnded) {
		myMaxJobsNotEnded = theMaxJobsNotEnded;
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
