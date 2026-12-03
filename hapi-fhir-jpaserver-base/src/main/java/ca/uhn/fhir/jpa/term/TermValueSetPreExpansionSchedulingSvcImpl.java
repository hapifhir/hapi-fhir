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
import ca.uhn.fhir.jpa.term.api.ITermValueSetPreExpansionSchedulingSvc;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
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

// Created by Claude Opus 5.5
public class TermValueSetPreExpansionSchedulingSvcImpl
		implements ITermValueSetPreExpansionSchedulingSvc, IHasScheduledJobs {
	private static final Logger ourLog = LoggerFactory.getLogger(TermValueSetPreExpansionSchedulingSvcImpl.class);
	private static final int PAGE_SIZE = 100;

	/**
	 * Once passes have been skipped this long because terminology kept changing, the next one runs anyway.
	 */
	public static final Duration MAX_PASS_DEFERRAL = Duration.ofMinutes(30);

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
	private Clock myClock = Clock.systemUTC();

	/**
	 * When the first of the passes skipped since the last one that ran was skipped, or {@literal null}. Kept on each
	 * node, so in a cluster it counts the passes that ran on this node.
	 */
	@Nullable
	private Instant myFirstSkippedPass;

	public TermValueSetPreExpansionSchedulingSvcImpl(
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

	@Override
	public int startPreExpansionJobsForNotExpandedValueSets() {
		if (!myStorageSettings.isPreExpandValueSets() || !myStorageSettings.isEnableTaskPreExpandValueSets()) {
			return 0;
		}
		if (isSkippedWhileTerminologyChanges()) {
			return 0;
		}

		Set<UrlAndVersion> valueSetsWithJob = findValueSetsWithPreExpansionJobNotEnded();
		List<PreExpansionTarget> targets = findValueSetsToPreExpand(
				valueSetsWithJob, myStorageSettings.getPreExpandValueSetsMaxJobsStartedPerPass());

		int started = 0;
		for (PreExpansionTarget target : targets) {
			if (startPreExpansionJob(target)) {
				started++;
			}
		}

		if (started > 0) {
			ourLog.info("Started {} pre-expansion jobs for ValueSets that were not pre-expanded", started);
		}
		return started;
	}

	/**
	 * Skips the pass while terminology is changing, so that no job is started for a ValueSet that a package install
	 * or a terminology upload is still resetting or replacing, until passes have been skipped for
	 * {@link #MAX_PASS_DEFERRAL}.
	 */
	private synchronized boolean isSkippedWhileTerminologyChanges() {
		long quietPeriodMillis = myStorageSettings.getPreExpandValueSetsQuietPeriodMillis();
		if (quietPeriodMillis == 0) {
			myFirstSkippedPass = null;
			return false;
		}

		Instant now = myClock.instant();
		String reason = findTerminologyChange(now.minusMillis(quietPeriodMillis));
		if (reason == null) {
			myFirstSkippedPass = null;
			return false;
		}

		if (myFirstSkippedPass == null) {
			myFirstSkippedPass = now;
		}
		if (Duration.between(myFirstSkippedPass, now).compareTo(MAX_PASS_DEFERRAL) >= 0) {
			ourLog.warn(
					"Starting pre-expansion jobs although {}, because passes have been skipped since {}",
					reason,
					myFirstSkippedPass);
			myFirstSkippedPass = null;
			return false;
		}

		ourLog.info("Not starting pre-expansion jobs yet, because {}", reason);
		return true;
	}

	/**
	 * @return why terminology is changing, or {@literal null} if it has not changed since the given time
	 */
	@Nullable
	private String findTerminologyChange(Instant theQuietSince) {
		Date lastCodeSystemUpdate = myTxService
				.withSystemRequestOnDefaultPartition()
				.readOnly()
				.execute(() -> myResourceTableDao.findLastUpdatedOfType("CodeSystem"));
		if (lastCodeSystemUpdate != null && lastCodeSystemUpdate.toInstant().isAfter(theQuietSince)) {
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

	/**
	 * A job names its ValueSet by ID or by URL and version, and its parameters validator fills in the URL and version
	 * of one named by ID before the job is stored, so every stored job has a URL.
	 */
	private Set<UrlAndVersion> findValueSetsWithPreExpansionJobNotEnded() {
		Set<UrlAndVersion> retVal = new HashSet<>();
		for (int pageIndex = 0; ; pageIndex++) {
			List<JobInstance> instances = myJobCoordinator.getInstancesbyJobDefinitionIdAndEndedStatus(
					PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET, false, PAGE_SIZE, pageIndex);
			for (JobInstance instance : instances) {
				PreExpandValueSetParameters parameters = instance.getParameters(PreExpandValueSetParameters.class);
				retVal.add(UrlAndVersion.of(parameters.getUrl(), parameters.getVersion()));
			}
			if (instances.size() < PAGE_SIZE) {
				return retVal;
			}
		}
	}

	private List<PreExpansionTarget> findValueSetsToPreExpand(Set<UrlAndVersion> theValueSetsToSkip, int theMaxCount) {
		return myTxService.withSystemRequestOnDefaultPartition().readOnly().execute(() -> {
			List<PreExpansionTarget> retVal = new ArrayList<>();
			Slice<TermValueSet> page;
			int pageIndex = 0;
			do {
				page = myTermValueSetDao.findNotStagingByExpansionStatus(
						PageRequest.of(pageIndex++, PAGE_SIZE), TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
				for (TermValueSet valueSet : page) {
					if (retVal.size() == theMaxCount) {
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
	 * Started by ID with a system request on the ValueSet's partition, as a ValueSet store starts its job.
	 *
	 * @return {@literal true} if the job was started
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
			// One ValueSet must not keep the others from being pre-expanded; the next pass tries it again
			ourLog.atWarn()
					.setMessage("Failed to start the pre-expansion job for ValueSet[url={}, version={}]")
					.addArgument(theTarget.url())
					.addArgument(theTarget.version())
					.setCause(e)
					.log();
			return false;
		}
	}

	/**
	 * Sets the clock the quiet period is measured with, and forgets the passes skipped so far.
	 */
	@VisibleForTesting
	public synchronized void setClockForUnitTest(@Nonnull Clock theClock) {
		myClock = theClock;
		myFirstSkippedPass = null;
	}

	@Override
	public void scheduleJobs(ISchedulerService theSchedulerService) {
		ScheduledJobDefinition jobDefinition = new ScheduledJobDefinition();
		jobDefinition.setId(PreExpandNotExpandedValueSetsJob.class.getName());
		jobDefinition.setJobClass(PreExpandNotExpandedValueSetsJob.class);
		theSchedulerService.scheduleClusteredJob(
				myStorageSettings.getPreExpandValueSetsPassIntervalMillis(), jobDefinition);
	}

	/**
	 * Calls {@link ITermValueSetPreExpansionSchedulingSvc#startPreExpansionJobsForNotExpandedValueSets()}.
	 */
	public static class PreExpandNotExpandedValueSetsJob implements HapiJob {
		@Autowired
		private ITermValueSetPreExpansionSchedulingSvc mySchedulingSvc;

		@Override
		public void execute(@Nullable JobExecutionContext theContext) {
			mySchedulingSvc.startPreExpansionJobsForNotExpandedValueSets();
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
