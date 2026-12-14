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

import ca.uhn.fhir.batch2.api.RetryChunkLaterException;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.WorkChunkStatusEnum;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.Step1InitiateJob;
import ca.uhn.fhir.jpa.entity.Batch2WorkChunkEntity;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.term.api.ITermDeferredStorageSvc;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import org.awaitility.core.ConditionTimeoutException;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.CodeSystem;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static ca.uhn.fhir.batch2.jobs.termcodesystem.TermCodeSystemJobConfig.TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pre-expansion of a ValueSet that includes a CodeSystem with a large hierarchy: the CodeSystem's concepts are
 * stored with it, and the job expands all of them, also when a version is superseded or deferred storage is
 * paused.
 */
// Created by claude-sonnet-5
class TermValueSetPreExpansionLargeCodeSystemR4Test extends BaseTermR4Test
		implements ITermValueSetPreExpansionTestDataBuilder {

	/**
	 * More concepts than the 100 after which the storage of a CodeSystem's concepts used to be handed
	 * to {@link ITermDeferredStorageSvc}.
	 */
	private static final int LARGE_CODE_SYSTEM_CONCEPT_COUNT = 150;

	/**
	 * A CodeSystem resource is stored completely by the request that stores it, whatever its size, so
	 * no node is left with stored concepts that the other nodes of a cluster cannot see.
	 * <p>
	 * Nothing saves deferred work here: scheduling is disabled in these tests, and the test never asks
	 * for it. The concepts another node can see are the ones in the database.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8354">Issue #8354</a>
	 */
	@Test
	void createCodeSystem_largeHierarchy_storesAllConceptsAndLeavesNothingPendingOnAnyNode() {
		myCodeSystemDao.create(newHierarchicalCodeSystem(CS_URL, LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

		assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);
		assertThat(runInTransaction(() -> myTermConceptParentChildLinkDao.count()))
			.isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT - 1);

		assertThat(myTerminologyDeferredStorageSvc.isStorageQueueEmpty(false))
			.as("The node that stored the CodeSystem has no concept storage left to do")
			.isTrue();
	}

	/**
	 * A CodeSystem with a large hierarchy, then a ValueSet that includes it. Every concept is in the
	 * database once the CodeSystem is stored, so the pre-expansion job that starts when the ValueSet is
	 * stored expands all of them, and nothing has to save deferred work in between. Covers the resource
	 * storage path rather than the terminology import job.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8321">Issue #8321</a>
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8354">Issue #8354</a>
	 */
	@Test
	void preExpansion_onLargeCodeSystemHierarchy_expandsAllConcepts() {
		myStorageSettings.setPreExpandValueSets(true);

		myCodeSystemDao.create(newHierarchicalCodeSystem(CS_URL, LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

		// storing the ValueSet starts the pre-expansion job on commit
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);

		TermValueSet termValueSet =
			runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
		assertThat(termValueSet.getTotalConcepts()).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);
	}

	/**
	 * An update has superseded a CodeSystem version. The update itself creates the batch job that
	 * deletes that version, so nothing is left queued on the node, and the pre-expansion job expands
	 * the concepts of the current version only.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8321">Issue #8321</a>
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8853">Issue #8853</a>
	 */
	@Test
	void preExpansion_onCodeSystemVersionSuperseded_expandsAllConceptsOfTheCurrentVersion() {
		myStorageSettings.setPreExpandValueSets(true);

		CodeSystem cs = newHierarchicalCodeSystem(CS_URL, LARGE_CODE_SYSTEM_CONCEPT_COUNT);
		IIdType csId = myCodeSystemDao.create(cs, newSrd()).getId().toUnqualifiedVersionless();

		// storing the CodeSystem again writes its concepts afresh and creates the job that deletes the superseded
		// version
		cs.setId(csId);
		cs.setTitle("Updated");
		myCodeSystemDao.update(cs, newSrd());

		assertThat(myJobCoordinator.getJobInstancesByJobDefinitionId(TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME, 10, 0))
			.as("The update creates the job that deletes the superseded CodeSystem version")
			.hasSize(1);
		assertThat(myTerminologyDeferredStorageSvc.isStorageQueueEmpty(false))
			.as("The deletion of the superseded CodeSystem version is not queued on the node")
			.isTrue();

		// storing the ValueSet creates the pre-expansion job
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		TermValueSet termValueSet =
			runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
		assertThat(termValueSet.getTotalConcepts()).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);

		// the job the update created removes the superseded version and its concepts
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME);
		assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);
	}

	/**
	 * Deferred processing is paused, as a terminology reindex pauses it. A paused queue reports itself
	 * as not empty whatever it holds, and the pre-expansion job cannot process it, so the job has to
	 * fall through to {@link RetryChunkLaterException}. The work chunk must park in
	 * {@link WorkChunkStatusEnum#POLL_WAITING} with nothing expanded, and the expansion must only be
	 * written once processing resumes.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8321">Issue #8321</a>
	 */
	@Test
	void preExpansion_onDeferredStorageProcessingPaused_waitsThenExpandsAllConcepts() {
		myStorageSettings.setPreExpandValueSets(true);

		// keep the poll short enough that this test doesn't run long, but long enough that the chunk is
		// reliably observed parked between the maintenance passes below
		Step1InitiateJob.setRetryDelay(Duration.of(1, ChronoUnit.SECONDS));
		try {
			myCodeSystemDao.create(newHierarchicalCodeSystem(CS_URL, LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

			// pausing makes the job's own saveDeferred() a no-op, so the job cannot get past the queue
			myTerminologyDeferredStorageSvc.setProcessDeferred(false);

			// storing the ValueSet starts the pre-expansion job on commit
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd());

			awaitPollWaitingPreExpansionWorkChunk();

			TermValueSet parkedValueSet =
				runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, parkedValueSet.getExpansionStatus());
			assertThat(parkedValueSet.getTotalConcepts()).isZero();

			myTerminologyDeferredStorageSvc.setProcessDeferred(true);
			myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

			assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);

			TermValueSet termValueSet =
				runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
			assertThat(termValueSet.getTotalConcepts()).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);
		} finally {
			Step1InitiateJob.setRetryDelay(null);
			myTerminologyDeferredStorageSvc.setProcessDeferred(true);
		}
	}

	/**
	 * Scheduling is disabled in these tests, so a job only advances when a maintenance pass is forced.
	 */
	private void awaitPollWaitingPreExpansionWorkChunk() {
		try {
			await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				return preExpansionWorkChunkStatuses().contains(WorkChunkStatusEnum.POLL_WAITING);
			});
		} catch (ConditionTimeoutException e) {
			fail("No pre-expansion work chunk reached POLL_WAITING. Chunk statuses: "
				+ preExpansionWorkChunkStatuses());
		}
	}

	private List<WorkChunkStatusEnum> preExpansionWorkChunkStatuses() {
		Set<String> instanceIds = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).stream()
			.map(JobInstance::getInstanceId)
			.collect(Collectors.toSet());

		return runInTransaction(() -> myWorkChunkRepository.findAll().stream()
			.filter(chunk -> instanceIds.contains(chunk.getInstanceId()))
			.map(Batch2WorkChunkEntity::getStatus)
			.toList());
	}
}
