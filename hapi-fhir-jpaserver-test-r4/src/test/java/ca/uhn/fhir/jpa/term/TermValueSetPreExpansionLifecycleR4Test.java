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
import ca.uhn.fhir.batch2.api.RetryChunkLaterException;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.batch2.model.StatusEnum;
import ca.uhn.fhir.batch2.model.WorkChunk;
import ca.uhn.fhir.batch2.model.WorkChunkStatusEnum;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.IBaseInterceptorBroadcaster.IInterceptorFilterHook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyModeEnum;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.TerminologyConstants;
import ca.uhn.fhir.jpa.batch2.jobs.term.custom.CustomTerminologyCsvBuilder;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.Step1InitiateJob;
import ca.uhn.fhir.jpa.entity.Batch2WorkChunkEntity;
import ca.uhn.fhir.jpa.entity.TermCodeSystemVersion;
import ca.uhn.fhir.jpa.entity.TermConcept;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.term.api.ITermDeferredStorageSvc;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import org.awaitility.core.ConditionTimeoutException;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.api.ValidationModeEnum;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import org.hl7.fhir.r4.model.ElementDefinition;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;


import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static ca.uhn.fhir.batch2.jobs.termcodesystem.TermCodeSystemJobConfig.TERM_CODE_SYSTEM_VERSION_DELETE_JOB_NAME;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET_CLEANUP;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.STEP_ID_GENERATE_REPORT;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.STEP_ID_INITIATE_JOB;
import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.STEP_ID_LOAD_ALL_CONCEPT_IDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Covers {@link TermValueSet} pre-expansion lifecycle transitions — how {@code expansionStatus},
 * {@code expansionError}, and {@code expansionTimestamp} change across failure/retry, success/breakage,
 * CodeSystem-content invalidation, and ValueSet activate/deactivate, and when a pre-expansion job is
 * allowed to start at all - including the content a job produces when it runs against terminology
 * that is not in the state it needs. {@link ValueSetExpansionR4Test} covers {@code $expand}
 * content/query behavior generally.
 * <p>
 * {@link WhenACodeSystemIsStored} covers the expansions that storing a CodeSystem resets,
 * {@link WhenAnImportChangesTheCodeSystem} the ones that a terminology import resets, and
 * {@link WhenACodeSystemIsStoredDuringPreExpansion} a CodeSystem stored while a ValueSet that includes it is
 * being pre-expanded.
 * </p>
 */
// Created by claude-sonnet-5
class TermValueSetPreExpansionLifecycleR4Test extends BaseTermR4Test {

	/**
	 * More concepts than the 100 after which the storage of a CodeSystem's concepts used to be handed
	 * to {@link ITermDeferredStorageSvc}.
	 */
	private static final int LARGE_CODE_SYSTEM_CONCEPT_COUNT = 150;

	@Autowired
	private TerminologyTestHelper myTerminologyTestHelper;

	@Test
	void preExpansion_onExpansionFailure_persistsExpansionError() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given an active ValueSet that references a CodeSystem which cannot be resolved
		ValueSet vs = new ValueSet();
		vs.setId("ValueSet/vs-failed-expansion");
		vs.setUrl("http://vs-failed-expansion");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem("http://unknown-system");
		myValueSetDao.update(vs, newSrd());

		// When pre-expansion runs
		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the failure reason is persisted alongside the FAILED_TO_EXPAND status, as a short
		// message rather than a stack trace dump
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-failed-expansion")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError())
				.contains("Unable to expand ValueSet because CodeSystem could not be found: http://unknown-system")
				.doesNotContain("\n")
				.doesNotContain("\tat ");
		});
	}

	@Test
	void storeValueSet_preExpansionJobCannotBeCreated_failsTheWriteAndStoresNothing() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given job creation fails
		myInterceptorRegistry.registerAnonymousInterceptor(Pointcut.STORAGE_PRECREATE_BATCH_JOB_INSTANCE, (pointcut, params) -> {
			throw new InternalErrorException("simulated job creation failure");
		});
		ValueSet vs = new ValueSet();
		vs.setId("ValueSet/vs-without-job");
		vs.setUrl("http://vs-without-job");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem("http://unknown-system");

		// When an active ValueSet is stored
		try {
			assertThatThrownBy(() -> myValueSetDao.update(vs, newSrd()))
				.hasMessageContaining("simulated job creation failure");
		} finally {
			myInterceptorRegistry.unregisterAllAnonymousInterceptors();
		}

		// Then the ValueSet is not stored either: it never exists without its pre-expansion job
		runInTransaction(() -> {
			assertThat(myTermValueSetDao.findTermValueSetByUrlAndNullVersion("http://vs-without-job")).isEmpty();
			assertThat(myResourceTableDao.count()).isZero();
		});
		assertThat(myJobCoordinator.getJobInstancesByJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET, 10, 0)).isEmpty();
	}

	/**
	 * The job's parameters are validated by reading the ValueSet with the request the job is started
	 * with, and the caller may be storing the ValueSet without being allowed to read it. The job is
	 * therefore started with a system request on the partition of the stored ValueSet, and its ID is
	 * passed on to the caller's request.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8853">Issue #8853</a>
	 */
	@Test
	void storeValueSet_startsThePreExpansionJobWithASystemRequestOnTheValueSetsPartition() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given the request each job is created with is recorded
		AtomicReference<RequestDetails> jobRequest = new AtomicReference<>();
		myInterceptorRegistry.registerAnonymousInterceptor(
			Pointcut.STORAGE_PRECREATE_BATCH_JOB_INSTANCE,
			(pointcut, params) -> jobRequest.set(params.get(RequestDetails.class)));
		ValueSet vs = new ValueSet();
		vs.setId("ValueSet/vs-job-request");
		vs.setUrl("http://vs-job-request");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem("http://unknown-system");
		RequestDetails callerRequest = newSrd();

		// When an active ValueSet is stored
		try {
			myValueSetDao.update(vs, callerRequest);
		} finally {
			myInterceptorRegistry.unregisterAllAnonymousInterceptors();
		}

		// Then its job is created with a system request of its own, not with the caller's request
		assertThat(jobRequest.get()).isInstanceOf(SystemRequestDetails.class).isNotSameAs(callerRequest);
		assertThat(((SystemRequestDetails) jobRequest.get()).getRequestPartitionId())
			.isEqualTo(myPartitionSettings.getDefaultRequestPartitionId());
		List<JobInstance> jobs = myJobCoordinator.getJobInstancesByJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET, 10, 0);
		assertThat(jobs).hasSize(1);
		assertThat(callerRequest.getUserData())
			.containsEntry(IJobCoordinator.USER_DATA_KEY_JOB_INSTANCE_ID, jobs.get(0).getInstanceId());
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	/**
	 * The URL was looked up before a ValueSet with it existed, so the validation support cache holds
	 * that miss. Neither creating the pre-expansion job nor running it may depend on that cache, or
	 * the ValueSet could not be stored or pre-expanded until the cached miss expires.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8853">Issue #8853</a>
	 */
	@Test
	void storeValueSet_urlWasLookedUpBeforeTheValueSetExisted_storesAndPreExpandsTheValueSet() {
		myStorageSettings.setPreExpandValueSets(true);
		myCodeSystemDao.create(newHierarchicalCodeSystem(3), newSrd());
		// ValidationSupportChain caches the miss
		assertThat(myValidationSupport.fetchValueSet(VS_URL, null)).isNull();

		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd());

		assertThat(runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL))).isPresent();
		assertThat(myJobCoordinator.getJobInstancesByJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET, 10, 0)).hasSize(1);

		myBatch2JobHelper.awaitNoJobsRunning();

		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow();
			assertThat(termValueSet.getExpansionStatus()).isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
			assertThat(termValueSet.getTotalConcepts()).isEqualTo(3);
		});
	}

	/**
	 * A second ValueSet with the URL of a stored one is rejected and rolled back. Creating its
	 * pre-expansion job must not leave the rejected ValueSet in the validation support cache, where
	 * lookups by URL would keep resolving to a ValueSet that was never stored.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8853">Issue #8853</a>
	 */
	@Test
	void storeValueSet_duplicateUrlIsRejected_lookupByUrlStillFindsTheStoredValueSet() {
		myStorageSettings.setPreExpandValueSets(true);
		myCodeSystemDao.create(newHierarchicalCodeSystem(3), newSrd());
		IIdType storedId = myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd()).getId().toUnqualifiedVersionless();
		// nothing is cached for the URL when the duplicate arrives
		myValidationSupport.invalidateCaches();

		ValueSet duplicateValueSet = newValueSetIncludingWholeCodeSystem();
		RequestDetails srd = newSrd();
		assertThatThrownBy(() -> myValueSetDao.create(duplicateValueSet, srd))
			.isInstanceOf(UnprocessableEntityException.class)
			.hasMessageContaining("HAPI-0902");

		IBaseResource found = myValidationSupport.fetchValueSet(VS_URL, null);
		assertThat(found).isNotNull();
		assertThat(found.getIdElement().toUnqualifiedVersionless().getValue()).isEqualTo(storedId.getValue());
	}

	@Test
	void preExpansion_onFailureThenFixedRetry_updatesToExpansionSuccess() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet whose include references a CodeSystem that doesn't exist yet
		ValueSet vs = new ValueSet();
		vs.setId("vs-fail-then-fix");
		vs.setUrl("http://vs-fail-then-fix");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem("http://cs-fail-then-fix");
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then pre-expansion fails: status FAILED_TO_EXPAND, error set, timestamp null
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-fail-then-fix")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError())
				.contains("CodeSystem could not be found: http://cs-fail-then-fix");
			assertThat(termValueSet.getExpansionTimestamp()).isNull();
		});

		// When the missing CodeSystem is created and the ValueSet is re-saved to requeue pre-expansion
		CodeSystem cs = new CodeSystem();
		cs.setUrl("http://cs-fail-then-fix");
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.addConcept().setCode("A").setDisplay("Code A");
		myCodeSystemDao.create(cs, mySrd);
		vs.setName("vs-fail-then-fix-retry");
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then the retry succeeds: status EXPANDED, error cleared, timestamp freshly set
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-fail-then-fix")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(termValueSet.getExpansionTimestamp()).isNotNull();
		});
	}

	@Test
	void preExpansion_onSuccessThenBrokenInclude_updatesExpansionForFailure() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that pre-expands successfully
		CodeSystem cs = new CodeSystem();
		cs.setId("cs-success-then-broken");
		cs.setUrl("http://cs-success-then-broken");
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.addConcept().setCode("A").setDisplay("Code A");
		myCodeSystemDao.update(cs, mySrd);

		ValueSet vs = new ValueSet();
		vs.setId("vs-success-then-broken");
		vs.setUrl("http://vs-success-then-broken");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem("http://cs-success-then-broken");
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then it's EXPANDED with no error and a fresh timestamp
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-success-then-broken")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(termValueSet.getExpansionTimestamp()).isNotNull();
		});

		// When the include is changed to point at a CodeSystem that doesn't exist, forcing a failing retry
		vs.getCompose().getIncludeFirstRep().setSystem("http://unknown-system-success-then-broken");
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then status flips to FAILED_TO_EXPAND, an error is recorded, and the earlier timestamp is not left stale
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-success-then-broken")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError())
				.contains("CodeSystem could not be found: http://unknown-system-success-then-broken");
			assertThat(termValueSet.getExpansionTimestamp()).isNull();
		});
	}

	@Test
	void preExpansion_onStatusDraftThenActive_updatesExpansion() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that is in DRAFT status

		ValueSet valueSet = new ValueSet();
		valueSet.setId("vs");
		valueSet.setUrl("http://foo/vs");
		valueSet.setStatus(Enumerations.PublicationStatus.DRAFT);
		valueSet.getCompose().addInclude().setSystem(Enumerations.AdministrativeGender.MALE.getSystem());
		myValueSetDao.update(valueSet, newSrd());
		myBatch2JobHelper.awaitNoJobsRunning();

		// Validate we're not expanding this value set right now
		runInTransaction(() -> {
			Optional<TermValueSet> optionalValueSetByUrl = myTermValueSetDao.findTermValueSetByUrlAndNullVersion("http://foo/vs");
			assertTrue(optionalValueSetByUrl.isPresent());
			TermValueSet termValueSet = optionalValueSetByUrl.get();
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_ACTIVE, termValueSet.getExpansionStatus());
		});

		// Given that we switch it to active
		valueSet.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myValueSetDao.update(valueSet, newSrd());
		myBatch2JobHelper.awaitNoJobsRunning();

		// Validate that it's now expanded
		runInTransaction(() -> {
			Optional<TermValueSet> optionalValueSetByUrl = myTermValueSetDao.findTermValueSetByUrlAndNullVersion("http://foo/vs");
			assertTrue(optionalValueSetByUrl.isPresent());
			TermValueSet termValueSet = optionalValueSetByUrl.get();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
		});
	}

	// Generated by claude-sonnet-5
	@Test
	void preExpansion_onStatusActiveThenRetiredThenActive_updatesExpansion() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given a ValueSet that pre-expands successfully
		ValueSet vs = new ValueSet();
		vs.setId("vs-deactivate-then-reactivate");
		vs.setUrl("http://vs-deactivate-then-reactivate");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(Enumerations.AdministrativeGender.MALE.getSystem());
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-deactivate-then-reactivate")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionTimestamp()).isNotNull();
			assertThat(termValueSet.getExpansionError()).isNull();
		});

		// When the ValueSet is retired
		vs.setStatus(Enumerations.PublicationStatus.RETIRED);
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then its pre-calculated expansion is dropped: status NOT_ACTIVE, no error, no timestamp
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-deactivate-then-reactivate")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_ACTIVE, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionTimestamp()).isNull();
			assertThat(termValueSet.getExpansionError()).isNull();
		});

		// When the ValueSet is reactivated
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		myValueSetDao.update(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		// Then it's pre-expanded again with a fresh timestamp
		runInTransaction(() -> {
			TermValueSet termValueSet = myTermValueSetDao
				.findTermValueSetByUrlAndNullVersion("http://vs-deactivate-then-reactivate")
				.orElseThrow(IllegalStateException::new);
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(termValueSet.getExpansionTimestamp()).isNotNull();
		});
	}

	/**
	 * A CodeSystem resource is stored completely by the request that stores it, whatever its size, so
	 * no node is left holding concept storage that the other nodes of a cluster cannot see.
	 * <p>
	 * Nothing saves deferred work here: scheduling is disabled in these tests, and the test never asks
	 * for it. The concepts another node can see are the ones in the database.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8354">Issue #8354</a>
	 */
	@Test
	void createCodeSystem_largeHierarchy_storesAllConceptsAndLeavesNothingPendingOnAnyNode() {
		myCodeSystemDao.create(newHierarchicalCodeSystem(LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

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

		myCodeSystemDao.create(newHierarchicalCodeSystem(LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

		// storing the ValueSet starts the pre-expansion job on commit
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);

		TermValueSet termValueSet = runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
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

		CodeSystem cs = newHierarchicalCodeSystem(LARGE_CODE_SYSTEM_CONCEPT_COUNT);
		IIdType csId = myCodeSystemDao.create(cs, newSrd()).getId().toUnqualifiedVersionless();

		// storing the CodeSystem again writes its concepts afresh and creates the job that deletes the superseded version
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
		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd());
		myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

		TermValueSet termValueSet = runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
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
			myCodeSystemDao.create(newHierarchicalCodeSystem(LARGE_CODE_SYSTEM_CONCEPT_COUNT), newSrd());

			// pausing makes the job's own saveDeferred() a no-op, so the job cannot get past the queue
			myTerminologyDeferredStorageSvc.setProcessDeferred(false);

			// storing the ValueSet starts the pre-expansion job on commit
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd());

			awaitPollWaitingPreExpansionWorkChunk();

			TermValueSet parkedValueSet = runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, parkedValueSet.getExpansionStatus());
			assertThat(parkedValueSet.getTotalConcepts()).isZero();

			myTerminologyDeferredStorageSvc.setProcessDeferred(true);
			myBatch2JobHelper.awaitAllJobsOfJobDefinitionIdToComplete(JOB_ID_PRE_EXPAND_VALUESET);

			assertThat(runInTransaction(() -> myTermConceptDao.count())).isEqualTo(LARGE_CODE_SYSTEM_CONCEPT_COUNT);

			TermValueSet termValueSet = runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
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
			fail("No pre-expansion work chunk reached POLL_WAITING. Chunk statuses: " + preExpansionWorkChunkStatuses());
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

	/**
	 * One root concept with every other concept as its child.
	 */
	private CodeSystem newHierarchicalCodeSystem(int theConceptCount) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(CS_URL);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		CodeSystem.ConceptDefinitionComponent root = cs.addConcept().setCode("root").setDisplay("Root");
		for (int i = 1; i < theConceptCount; i++) {
			root.addConcept().setCode("code-" + i).setDisplay("Code " + i);
		}
		return cs;
	}

	private ValueSet newValueSetIncludingWholeCodeSystem() {
		ValueSet vs = new ValueSet();
		vs.setUrl(VS_URL);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(CS_URL);
		return vs;
	}

	// Created by Claude Opus 5.5
	private CodeSystem newCodeSystemHoldingConceptA(String theUrl) {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(theUrl);
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.addConcept().setCode("A").setDisplay("Code A");
		return cs;
	}

	// Created by Claude Opus 5.5
	private TermValueSet findTermValueSet(String theUrl) {
		return runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl).orElseThrow());
	}

	/**
	 * Runs the custom terminology import job ({@code $upload-external-code-system}) for version {@code 1.0} of
	 * {@code CS_URL}, makes that version current, and waits for the job and the pre-expansions it leaves behind.
	 */
	private void importCustomTerminology(ImportTerminologyModeEnum theMode, String... theCodes) {
		importCustomTerminology("1.0", theMode, theCodes);
	}

	private void importCustomTerminology(String theVersion, ImportTerminologyModeEnum theMode, String... theCodes) {
		myTerminologyTestHelper.startImportCustomJobAndWaitForCompletion(
			CS_URL, theVersion, newCustomTerminologyFiles(theCodes), theMode);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	// Created by Claude Opus 5.5
	private void importCustomTerminologyWithoutMakingItCurrent(
			String theVersion, ImportTerminologyModeEnum theMode, String... theCodes) {
		myTerminologyTestHelper.startImportCustomJobAndWaitForCompletion(
			CS_URL, theVersion, newCustomTerminologyFiles(theCodes), theMode, true);
		myBatch2JobHelper.awaitNoJobsRunning();
	}

	private static ZipCollectionBuilder newCustomTerminologyFiles(String... theCodes) {
		CustomTerminologyCsvBuilder concepts = new CustomTerminologyCsvBuilder();
		for (String code : theCodes) {
			concepts.addConcept(code).withDisplay("Code " + code);
		}
		ZipCollectionBuilder files = new ZipCollectionBuilder(false);
		try {
			files.addCustomTerminology(concepts);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return files;
	}

	// Created by Claude Opus 5.5
	private List<String> storedExpansionCodes(String theValueSetUrl) {
		return runInTransaction(() -> myTermValueSetConceptDao.findAll().stream()
			.filter(concept -> theValueSetUrl.equals(concept.getValueSet().getUrl()))
			.map(TermValueSetConcept::getCode)
			.sorted()
			.toList());
	}

	/** Returns the codes {@code $expand} returns for the ValueSet, from its stored expansion or computed on request. */
	// Created by Claude Opus 5.5
	private List<String> expandedCodes(String theValueSetUrl) {
		return myValueSetDao.expandByIdentifier(theValueSetUrl, null).getExpansion().getContains().stream()
			.map(ValueSet.ValueSetExpansionContainsComponent::getCode)
			.sorted()
			.toList();
	}

	/**
	 * The query the upgrade notes give for finding ValueSets whose stored expansion an earlier release got wrong:
	 * codes listed from a CodeSystem the server does not have
	 * (<a href="https://github.com/hapifhir/hapi-fhir/issues/8415">#8415</a>), and systems stored with the version
	 * joined on (<a href="https://github.com/hapifhir/hapi-fhir/issues/8766">#8766</a>). Invalidating the ValueSets
	 * it lists replaces those expansions.
	 */
	@Nested
	// Created by Claude Opus 5.5
	class WhenAnEarlierReleaseStoredAWrongExpansion {

		/**
		 * Kept identical to the query in the 9.0.0 {@code upgrade.md}.
		 */
		private static final String WRONG_EXPANSION_QUERY = """
			SELECT vs.URL, vs.VER
			FROM TRM_VALUESET vs
			WHERE vs.EXPANSION_STATUS = 'EXPANDED'
			  AND EXISTS (
			    SELECT 1
			    FROM TRM_VALUESET_CONCEPT c
			    WHERE c.VALUESET_PID = vs.PID
			      AND (c.SOURCE_PID IS NULL OR c.SYSTEM_URL LIKE '%|%'))""";

		private static final String MISSING_CS_URL = "http://not-loaded";

		@Test
		void wrongExpansionQuery_afterUpgrade_listsTheWrongExpansionsAndInvalidatingThemReplacesThem() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given an expansion listing A from a CodeSystem the server does not have, as an earlier release stored it
			String missingUrl = VS_URL + "-missing";
			givenExpansionStoredByEarlierRelease(missingUrl, newValueSetListingConceptA(missingUrl, MISSING_CS_URL, null));

			// and an expansion of an include naming version 1.0.0, with the version joined onto the system
			CodeSystem versioned = newCodeSystemHoldingConceptA(CS_URL);
			versioned.setVersion("1.0.0");
			myCodeSystemDao.create(versioned, mySrd);
			String joinedUrl = VS_URL + "-joined";
			myValueSetDao.create(newValueSetListingConceptA(joinedUrl, CS_URL, "1.0.0"), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			givenSystemStoredWithVersionJoined(joinedUrl, CS_URL + "|1.0.0");

			// and a correct expansion from a CodeSystem the server has
			String correctUrl = VS_URL + "-correct";
			myValueSetDao.create(newValueSetListingConceptA(correctUrl, CS_URL, null), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet(correctUrl).getExpansionStatus());

			// When the query is run
			List<String> listed = runWrongExpansionQuery();

			// Then it lists the two wrong expansions only
			assertThat(listed).containsExactlyInAnyOrder(missingUrl, joinedUrl);

			// and invalidating them fails the first, expands the second again with the plain system, and leaves
			// nothing for the query to list
			listed.forEach(this::invalidateExpansion);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(missingUrl).getExpansionStatus());
			assertFalse(validateCodeA(missingUrl, MISSING_CS_URL).isOk());
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet(joinedUrl).getExpansionStatus());
			assertTrue(validateCodeA(joinedUrl, CS_URL).isOk());
			assertThat(runWrongExpansionQuery()).isEmpty();
		}

		@SuppressWarnings("unchecked")
		private List<String> runWrongExpansionQuery() {
			return runInTransaction(() -> ((List<Object[]>) myEntityManager
				.createNativeQuery(WRONG_EXPANSION_QUERY)
				.getResultList())
				.stream()
				.map(row -> (String) row[0])
				.toList());
		}

		private void invalidateExpansion(String theUrl) {
			PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
			parameters.setUrl(theUrl);
			JobInstanceStartRequest request = new JobInstanceStartRequest();
			request.setJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET);
			request.setParameters(parameters);
			myJobCoordinator.startInstance(mySrd, request);
		}

		private IValidationSupport.CodeValidationResult validateCodeA(String theValueSetUrl, String theSystem) {
			return myValueSetDao.validateCode(
				new CodeType(theValueSetUrl), null, new CodeType("A"), new CodeType(theSystem), null, null, null, mySrd);
		}

		private ValueSet newValueSetListingConceptA(String theUrl, String theSystem, String theSystemVersion) {
			ValueSet vs = new ValueSet();
			vs.setUrl(theUrl);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			vs.getCompose().addInclude().setSystem(theSystem).setVersion(theSystemVersion).addConcept().setCode("A");
			return vs;
		}

		/**
		 * Stores the ValueSet, whose pre-expansion fails, then rewrites its pre-expansion to what an earlier
		 * release stored: {@code EXPANDED}, listing A from the ValueSet's first include system, with no source concept.
		 */
		private void givenExpansionStoredByEarlierRelease(String theUrl, ValueSet theValueSet) {
			myValueSetDao.create(theValueSet, mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			runInTransaction(() -> {
				TermValueSet termValueSet =
					myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl).orElseThrow();
				termValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.EXPANDED);
				termValueSet.setExpansionError(null);
				termValueSet.setExpansionTimestamp(new Date());
				termValueSet.setTotalConcepts(1L);
				myTermValueSetDao.save(termValueSet);

				ValueSet.ConceptSetComponent include = theValueSet.getCompose().getIncludeFirstRep();
				TermValueSetConcept concept = new TermValueSetConcept()
					.setValueSet(termValueSet)
					.setOrder(0)
					.setSystem(include.getSystem())
					.setSystemVersion(include.getVersion())
					.setCode("A");
				myTermValueSetConceptDao.save(concept);
			});
		}

		/**
		 * Rewrites the stored expansion's system the way HAPI FHIR 8.12 stored it for an include naming a
		 * CodeSystem version, with full-text indexing off.
		 */
		private void givenSystemStoredWithVersionJoined(String theUrl, String theJoinedSystem) {
			runInTransaction(() -> {
				TermValueSet termValueSet =
					myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl).orElseThrow();
				assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
				int updated = myEntityManager
					.createNativeQuery("UPDATE TRM_VALUESET_CONCEPT SET SYSTEM_URL = :system WHERE VALUESET_PID = :pid")
					.setParameter("system", theJoinedSystem)
					.setParameter("pid", termValueSet.getId())
					.executeUpdate();
				assertThat(updated).isEqualTo(1);
			});
		}
	}

	/**
	 * What a pre-expansion stores, and what {@code validateCode} then answers from it, when the
	 * CodeSystem a compose section names cannot be resolved in the terminology tables. Sibling of
	 * {@link TermValueSetPreExpansionLifecycleR4Test#preExpansion_onLargeCodeSystemHierarchy_expandsAllConcepts}:
	 * there the job runs against a CodeSystem that is completely stored, here it runs when the version
	 * cannot be resolved at all.
	 * <p>
	 * R5 {@code ValueSet/$expand}, Out Parameters: <i>"When a server cannot correctly expand a value set
	 * because it does not fully understand the code systems (e.g. it has the wrong version, or incomplete
	 * definitions) then it SHALL return an error."</i> These tests assert that error, and that nothing is
	 * stored for {@code validateCode} to answer from, even though the sections here enumerate their
	 * concepts - see <a href="https://github.com/hapifhir/hapi-fhir/issues/8415">#8415</a>.
	 * <p>
	 * Each defect test is paired with a control differing in one step, so that a failure states
	 * something about the unresolved CodeSystem rather than about enumerated includes in general.
	 */
	@Nested
	// Created by Claude Opus 5
	class WhenTheCodeSystemVersionCannotBeResolved {

		@AfterEach
		void resetUseCurrentCodeSystemVersion() {
			setUseCurrentVersionForUnknownCodeSystemVersion(new JpaStorageSettings().isUseCurrentVersionForUnknownCodeSystemVersion());
		}

		/**
		 * As {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst},
		 * with {@code useCurrentVersionForUnknownCodeSystemVersion} on: the codes come from the version the
		 * terminology tables hold, as for a not-present CodeSystem such as LOINC.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_useCurrentVersionAndIncludeNamesUnknownVersion_storesCodesOfTheCurrentVersion() {
			myStorageSettings.setPreExpandValueSets(true);
			setUseCurrentVersionForUnknownCodeSystemVersion(true);

			// Given a not-present CodeSystem whose version 1.0.0 in the terminology tables holds "A"
			givenCodeSystemVersionHoldingConceptA();

			// And a ValueSet enumerating "A" and "NOT-STORED" from the uninstalled version 2.0.0
			givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the pre-expansion holds the code version 1.0.0 has
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).containsExactly("A");
			});

			// And validates against it
			IValidationSupport.CodeValidationResult known = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("A"), new CodeType(CS_URL), null, null, null, mySrd);
			IValidationSupport.CodeValidationResult notStored = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
			assertTrue(known.isOk(), known.getMessage());
			assertFalse(notStored.isOk());
		}

		/**
		 * The recovery for a ValueSet that failed for an unknown CodeSystem version: install
		 * that version, then {@code $invalidate-expansion}, after which the ValueSet expands and validates again.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_unknownVersionInstalledThenInvalidated_expandsAndValidates() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet whose pre-expansion failed because it names the uninstalled version 2.0.0
			givenCodeSystemVersionHoldingConceptA();
			givenValueSetEnumeratingCodes("2.0.0", "A");
			myBatch2JobHelper.awaitNoJobsRunning();
			runInTransaction(() -> assertEquals(
					TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND,
					myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow().getExpansionStatus()));

			// When version 2.0.0 is installed and the expansion invalidated, as $invalidate-expansion does
			CodeSystem version2 = new CodeSystem();
			version2.setUrl(CS_URL);
			version2.setVersion("2.0.0");
			version2.setStatus(Enumerations.PublicationStatus.ACTIVE);
			version2.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
			version2.addConcept().setCode("A");
			myCodeSystemDao.create(version2, mySrd);
			myTerminologyDeferredStorageSvc.saveAllDeferred();
			PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
			parameters.setUrl(VS_URL);
			JobInstanceStartRequest request = new JobInstanceStartRequest();
			request.setJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET);
			request.setParameters(parameters);
			myJobCoordinator.startInstance(mySrd, request);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the ValueSet is expanded from 2.0.0 and the code validates
			runInTransaction(() -> {
				assertEquals(
						TermValueSetPreExpansionStatusEnum.EXPANDED,
						myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow().getExpansionStatus());
				assertThat(preExpandedCodes()).containsExactly("A");
			});
			IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
					new CodeType(VS_URL), null, new CodeType("A"), new CodeType(CS_URL), null, null, null, mySrd);
			assertTrue(outcome.isOk(), outcome.getMessage());
		}

		private void setUseCurrentVersionForUnknownCodeSystemVersion(boolean theUseCurrentVersion) {
			myStorageSettings.setUseCurrentVersionForUnknownCodeSystemVersion(theUseCurrentVersion);
		}

		/**
		 * When the include names a CodeSystem version that is not installed, the terminology tables cannot
		 * resolve it and {@code TermReadSvcImpl.expandValueSetHandleIncludeOrExclude} falls through to the
		 * in-memory expander. The enumerated codes must not be taken at face value there: storing them
		 * would let every later {@code validateCode} accept a code no installed CodeSystem version
		 * contains, attributed to a version that was never read.
		 */
		@Test
		void preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem installed at version 1.0.0, holding "A" and not "NOT-STORED"
			givenCodeSystemVersionHoldingConceptA();

			// And an active ValueSet enumerating both codes, whose include names the uninstalled version 2.0.0
			givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the expansion fails and stores nothing, because no current version backs the codes
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).isEmpty();
			});

			// And there is nothing to validate the code against
			IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
			assertFalse(outcome.isOk());
		}

		/**
		 * Control for
		 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}:
		 * the same data with an include that resolves. Keeps that test a statement about the unresolved
		 * version rather than about enumerated includes in general.
		 */
		@Test
		void preExpansion_includeResolvesToInstalledVersion_storesAndValidatesOnlyCodesTheCodeSystemContains() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given the same CodeSystem and enumerated ValueSet, with an include that names no version
			givenCodeSystemVersionHoldingConceptA();
			givenValueSetEnumeratingCodes(null, "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the code the CodeSystem does not have is filtered out of the pre-expansion
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).containsExactly("A");
			});

			// And it is not accepted from the stored expansion either
			IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
			assertFalse(outcome.isOk());
		}

		/**
		 * The same call as
		 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}
		 * with pre-expansion turned off, so validation resolves the code live instead of reading stored
		 * rows. The live answer must agree with the pre-expanded one: the code is rejected because the
		 * version the include names cannot be found, not accepted from the enumeration.
		 */
		@Test
		void validateCode_preExpansionDisabled_rejectsCodeBecauseTheVersionCannotBeFound() {
			myStorageSettings.setPreExpandValueSets(false);

			// Given the same CodeSystem and ValueSet, with no pre-expansion to answer from
			givenCodeSystemVersionHoldingConceptA();
			givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the enumerated code is rejected, naming the version that could not be found
			IValidationSupport.CodeValidationResult unknownCode = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
			assertFalse(unknownCode.isOk());
			assertThat(unknownCode.getMessage()).contains(CS_URL).contains("2.0.0");
		}

		/**
		 * Listing concepts must not turn a loud failure into a silent one. With no concepts listed, an
		 * include naming a CodeSystem the server does not have fails the job - that is
		 * {@link TermValueSetPreExpansionLifecycleR4Test#preExpansion_onExpansionFailure_persistsExpansionError}.
		 * With concepts listed the server understands the code system no better, so the job fails the
		 * same way. This reverses the allowance #2994 made for enumerated codes in an unknown code system.
		 */
		@Test
		void preExpansion_unknownCodeSystemWithEnumeratedConcepts_failsAndStoresNothingToValidateAgainst() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given an active ValueSet enumerating concepts from a CodeSystem the server does not have
			String unknownSystem = "http://unknown-system-enumerated";
			givenValueSetIncluding(unknownSystem, null, "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the expansion fails and stores nothing
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).isEmpty();
			});

			// And the enumerated code is not accepted
			IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(unknownSystem), null, null, null, mySrd);
			assertFalse(outcome.isOk());
		}

		/**
		 * A filter cannot be applied to a CodeSystem that does not resolve, so there is nothing for the
		 * fallback to copy and the job fails. This is the behaviour the enumerated case should match.
		 */
		@Test
		void preExpansion_includeWithFilterNamesUninstalledCodeSystemVersion_failsTheExpansion() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem installed at 1.0.0, and a ValueSet filtering on the uninstalled 2.0.0
			givenCodeSystemVersionHoldingConceptA();
			ValueSet vs = new ValueSet();
			vs.setId("ValueSet/vs-filtered-include");
			vs.setUrl(VS_URL);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			vs.getCompose()
				.addInclude()
				.setSystem(CS_URL)
				.setVersion("2.0.0")
				.addFilter()
				.setProperty("concept")
				.setOp(ValueSet.FilterOperator.ISA)
				.setValue("A");
			myValueSetDao.update(vs, mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the expansion fails and stores nothing
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).isEmpty();
			});
		}

		/**
		 * Not confined to not-present CodeSystems: the same thing happens for one whose content the
		 * server holds in full, so this is not the documented compromise for a CodeSystem that cannot
		 * be supplied. Asserts the same outcome as
		 * {@link #preExpansion_includeNamesUninstalledCodeSystemVersion_failsAndStoresNothingToValidateAgainst}.
		 */
		@Test
		void preExpansion_completeCodeSystemAndIncludeNamesUnknownVersion_failsAndStoresNothingToValidateAgainst() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given the CodeSystem stored as COMPLETE rather than NOTPRESENT
			givenCodeSystemVersionHoldingConceptA(CodeSystem.CodeSystemContentMode.COMPLETE);
			givenValueSetEnumeratingCodes("2.0.0", "A", "NOT-STORED");
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the expansion fails here too, so this is not the allowance made for a CodeSystem
			// whose content cannot be supplied
			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao
					.findTermValueSetByUrlAndNullVersion(VS_URL)
					.orElseThrow(IllegalStateException::new);
				assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
				assertThat(preExpandedCodes()).isEmpty();
			});

			// And there is nothing to validate the code against
			IValidationSupport.CodeValidationResult outcome = myValueSetDao.validateCode(
				new CodeType(VS_URL), null, new CodeType("NOT-STORED"), new CodeType(CS_URL), null, null, null, mySrd);
			assertFalse(outcome.isOk());
		}

		private void givenCodeSystemVersionHoldingConceptA() {
			givenCodeSystemVersionHoldingConceptA(CodeSystem.CodeSystemContentMode.NOTPRESENT);
		}

		/**
		 * Installs {@code CS_URL} version 1.0.0 in the terminology tables holding the single concept "A",
		 * so that 2.0.0 is a version this server does not have. not-present is how LOINC and SNOMED are
		 * stored; the tests pass COMPLETE to show the behaviour does not depend on it.
		 */
		private void givenCodeSystemVersionHoldingConceptA(CodeSystem.CodeSystemContentMode theContent) {
			CodeSystem cs = new CodeSystem();
			cs.setUrl(CS_URL);
			cs.setVersion("1.0.0");
			cs.setContent(theContent);
			cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			IIdType csId = myCodeSystemDao.create(cs, mySrd).getId().toUnqualified();

			runInTransaction(() -> {
				ResourceTable table = myResourceTableDao
					.findById(csId.getIdPartAsLong())
					.orElseThrow(IllegalArgumentException::new);
				TermCodeSystemVersion codeSystemVersion = new TermCodeSystemVersion();
				codeSystemVersion.setResource(table);
				codeSystemVersion.getConcepts().add(new TermConcept(codeSystemVersion, "A"));
				myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(CS_URL, "CS NAME", "1.0.0", codeSystemVersion, table);
			});
		}

		private void givenValueSetEnumeratingCodes(String theIncludeVersion, String... theCodes) {
			givenValueSetIncluding(CS_URL, theIncludeVersion, theCodes);
		}

		/**
		 * An active ValueSet whose single include enumerates the given codes, naming a CodeSystem
		 * version only when one is given.
		 */
		private void givenValueSetIncluding(String theSystem, String theIncludeVersion, String... theCodes) {
			ValueSet vs = new ValueSet();
			vs.setId("ValueSet/vs-enumerated-concepts");
			vs.setUrl(VS_URL);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			ValueSet.ConceptSetComponent include = vs.getCompose().addInclude().setSystem(theSystem);
			if (theIncludeVersion != null) {
				include.setVersion(theIncludeVersion);
			}
			for (String code : theCodes) {
				include.addConcept().setCode(code);
			}
			myValueSetDao.update(vs, mySrd);
		}

		/**
		 * The codes the pre-expansion of {@code VS_URL} holds. Reads a lazy association, so call inside a
		 * transaction.
		 */
		private List<String> preExpandedCodes() {
			return myTermValueSetConceptDao.findAll().stream()
				.filter(concept -> VS_URL.equals(concept.getValueSet().getUrl()))
				.map(TermValueSetConcept::getCode)
				.sorted()
				.toList();
		}
	}

	/**
	 * Storing a CodeSystem resets the ValueSets that use it to {@code NOT_EXPANDED} and starts no pre-expansion: one
	 * expanded from its earlier content, and one whose pre-expansion failed because the CodeSystem was missing. Until
	 * they are pre-expanded again, they are expanded from the current codes on each request. An import is covered by
	 * {@link WhenAnImportChangesTheCodeSystem}.
	 */
	@Nested
	// Created by Claude Opus 5.5
	class WhenACodeSystemIsStored {

		private static final String VS_INVALIDATION_URL = "http://vs-invalidation-clears-timestamp";

		@Test
		void preExpansion_onCodeSystemContentUpdate_resetsTheExpansionAndStartsNoPreExpansion() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet pre-expanded against a CodeSystem holding A
			CodeSystem cs = givenValueSetPreExpandedAgainstCodeSystemHoldingConceptA();
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When the CodeSystem is updated to hold only B
			cs.getConcept().clear();
			cs.addConcept().setCode("B").setDisplay("Code B");
			myCodeSystemDao.update(cs, mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the ValueSet is NOT_EXPANDED with no timestamp or stored codes, no pre-expansion is started, and it
			// expands to B
			TermValueSet termValueSet = findTermValueSet(VS_INVALIDATION_URL);
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionTimestamp()).isNull();
			assertThat(storedExpansionCodes(VS_INVALIDATION_URL)).isEmpty();
			assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(preExpansionJobCount);
			assertThat(expandedCodes(VS_INVALIDATION_URL)).containsExactly("B");
		}

		/**
		 * Unlike {@link #preExpansion_onFailureThenFixedRetry_updatesToExpansionSuccess}, the ValueSet is not stored
		 * again: creating the CodeSystem its pre-expansion could not find makes it eligible for pre-expansion again.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet including all of a CodeSystem the server does not have yet, so its pre-expansion fails
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(VS_URL).getExpansionStatus());
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When the CodeSystem is created with A
			myCodeSystemDao.create(newCodeSystemHoldingConceptA(CS_URL), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the ValueSet is NOT_EXPANDED without its error, and no pre-expansion is started
			assertResetToNotExpandedWithNoPreExpansionStarted(VS_URL, preExpansionJobCount);
		}

		/**
		 * Control for {@link #preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded}: a
		 * CodeSystem the ValueSet does not use leaves it failed.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_otherCodeSystemCreatedAfterExpansionFailed_leavesTheValueSetFailed() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet whose pre-expansion failed because its CodeSystem is missing
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When a CodeSystem with another URL is created
			myCodeSystemDao.create(newCodeSystemHoldingConceptA("http://other-code-system"), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then no pre-expansion is started, and the ValueSet stays failed
			assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(preExpansionJobCount);
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(VS_URL).getExpansionStatus());
		}

		/**
		 * Marking a ValueSet as failed leaves the codes of its earlier expansion stored, so a failed ValueSet can still
		 * hold codes of the CodeSystem it uses. Storing the CodeSystem again must drop them with the failure.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_codeSystemStoredAfterExpansionFailedKeepingEarlierCodes_resetsTheValueSetAndDropsTheCodes() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet pre-expanded with A, then marked as failed, which keeps A stored
			CodeSystem codeSystem = newCodeSystemHoldingConceptA(CS_URL);
			codeSystem.setId("cs-failed-keeping-codes");
			myCodeSystemDao.update(codeSystem, mySrd);
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			myTermValueSetStorageSvc.markValueSetAsFailedToExpand(VS_URL, null, "the failure");
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(VS_URL)).containsExactly("A");
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When the CodeSystem is stored again with A and B
			codeSystem.addConcept().setCode("B").setDisplay("Code B");
			myCodeSystemDao.update(codeSystem, mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the ValueSet is NOT_EXPANDED without its error or the earlier codes, and no pre-expansion is started
			assertResetToNotExpandedWithNoPreExpansionStarted(VS_URL, preExpansionJobCount);
			assertThat(storedExpansionCodes(VS_URL)).isEmpty();
		}

		/**
		 * As {@link #preExpansion_codeSystemCreatedAfterExpansionFailed_resetsTheValueSetToNotExpanded}, with the
		 * CodeSystem stored the way {@code $upload-external-code-system} stores it: a not-present resource, and its
		 * concepts in the terminology tables.
		 */
		@Test
		void preExpansion_codeSystemVersionStoredAfterExpansionFailed_resetsTheValueSetToNotExpanded() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet including all of a CodeSystem the server does not have yet, so its pre-expansion fails
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(VS_URL).getExpansionStatus());
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When a version of the CodeSystem holding A is stored directly, as an import's last step stores it
			CodeSystem codeSystem = new CodeSystem();
			codeSystem.setUrl(CS_URL);
			codeSystem.setContent(CodeSystem.CodeSystemContentMode.NOTPRESENT);
			runInTransaction(() -> {
				ResourceTable table = (ResourceTable) myCodeSystemDao.create(codeSystem, mySrd).getEntity();
				TermCodeSystemVersion codeSystemVersion = new TermCodeSystemVersion();
				codeSystemVersion.setResource(table);
				codeSystemVersion.addConcept().setCode("A").setDisplay("Code A");
				myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(CS_URL, null, null, codeSystemVersion, table);
			});
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the ValueSet is NOT_EXPANDED without its error, and no pre-expansion is started
			assertResetToNotExpandedWithNoPreExpansionStarted(VS_URL, preExpansionJobCount);
		}

		/**
		 * Same as {@link #preExpansion_codeSystemVersionStoredAfterExpansionFailed_resetsTheValueSetToNotExpanded}, but
		 * through the {@code $upload-external-code-system} import job. The job stores the CodeSystem resource in its
		 * first step and makes the uploaded version current only in its last.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_codeSystemImportedAfterExpansionFailed_resetsTheValueSetToNotExpanded() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet including all of a CodeSystem the server does not have yet, so its pre-expansion fails
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, findTermValueSet(VS_URL).getExpansionStatus());
			int preExpansionJobCount = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).size();

			// When the CodeSystem is imported with A
			importCustomTerminology("1", ImportTerminologyModeEnum.SNAPSHOT, "A");

			// Then the ValueSet is NOT_EXPANDED without its error, no pre-expansion is started, and it expands to A
			assertResetToNotExpandedWithNoPreExpansionStarted(VS_URL, preExpansionJobCount);
			assertThat(expandedCodes(VS_URL)).containsExactly("A");
		}

		private void assertResetToNotExpandedWithNoPreExpansionStarted(String theUrl, int thePreExpansionJobCount) {
			TermValueSet termValueSet = findTermValueSet(theUrl);
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET)).hasSize(thePreExpansionJobCount);
		}

		private CodeSystem givenValueSetPreExpandedAgainstCodeSystemHoldingConceptA() {
			CodeSystem cs = new CodeSystem();
			cs.setId("cs-invalidation-clears-timestamp");
			cs.setUrl("http://cs-invalidation-clears-timestamp");
			cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
			cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			cs.addConcept().setCode("A").setDisplay("Code A");
			myCodeSystemDao.update(cs, mySrd);

			ValueSet vs = new ValueSet();
			vs.setId("vs-invalidation-clears-timestamp");
			vs.setUrl(VS_INVALIDATION_URL);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			vs.getCompose().addInclude().setSystem("http://cs-invalidation-clears-timestamp");
			myValueSetDao.update(vs, mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();

			assertThat(findTermValueSet(VS_INVALIDATION_URL).getExpansionTimestamp()).isNotNull();
			return cs;
		}
	}

	/**
	 * What a stored pre-expansion answers after a terminology import changes the codes of a CodeSystem it
	 * uses. Nothing is invalidated by hand here, so each test checks that the import alone brings the
	 * ValueSet up to date.
	 */
	@Nested
	// Created by Claude Opus 5.5
	class WhenAnImportChangesTheCodeSystem {

		private static final String OTHER_CS_URL = "http://example.com/other_code_system";
		private static final String OTHER_VS_URL = "http://example.com/other_value_set";
		private static final String PROFILE_URL = "http://example.com/StructureDefinition/coded-observation";

		@Test
		void validateCode_addImportIntoNotPresentCodeSystemPreExpandedEmpty_acceptsTheAddedCode() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a not-present CodeSystem with no codes, as an implementation guide installs one, and a
			// ValueSet including all of it, pre-expanded to nothing
			CodeSystem stub = new CodeSystem();
			stub.setUrl(CS_URL);
			stub.setVersion("1.0");
			stub.setContent(CodeSystem.CodeSystemContentMode.NOTPRESENT);
			stub.setStatus(Enumerations.PublicationStatus.ACTIVE);
			myCodeSystemDao.create(stub, mySrd);
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isZero();

			// When code A is imported into it in ADD mode
			importCustomTerminology(ImportTerminologyModeEnum.ADD, "A");

			// Then A validates against the ValueSet
			IValidationSupport.CodeValidationResult outcome = validateCode(VS_URL, CS_URL, "A");
			assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
		}

		@Test
		void validateCode_addImportIntoPreExpandedCodeSystem_acceptsTheAddedCodeAndLeavesOtherExpansions() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A and a ValueSet including all of it, pre-expanded, and an
			// unrelated ValueSet over another CodeSystem, also pre-expanded
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			givenOtherPreExpandedValueSet();
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(1L);
			assertThat(findTermValueSet(OTHER_VS_URL).getExpansionStatus())
				.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);

			// When B is imported into the same version in ADD mode
			importCustomTerminology(ImportTerminologyModeEnum.ADD, "B");

			// Then B validates against the ValueSet, and the unrelated ValueSet keeps its expansion
			IValidationSupport.CodeValidationResult outcome = validateCode(VS_URL, CS_URL, "B");
			assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
			assertThat(findTermValueSet(OTHER_VS_URL).getExpansionStatus())
				.isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
		}

		@Test
		void validateCode_removeImportFromPreExpandedCodeSystem_rejectsTheRemovedCode() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A and B, and a ValueSet including all of it, pre-expanded
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

			// When B is removed from the same version in REMOVE mode
			importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

			// Then B no longer validates against the ValueSet, and A still does
			IValidationSupport.CodeValidationResult removed = validateCode(VS_URL, CS_URL, "B");
			assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
			IValidationSupport.CodeValidationResult kept = validateCode(VS_URL, CS_URL, "A");
			assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
		}

		@Test
		void validateCode_removeImportWithNoStoredExpansion_rejectsTheRemovedCodeItAcceptedBefore() {
			myStorageSettings.setPreExpandValueSets(false);

			// Given a CodeSystem imported holding A and B, a ValueSet including all of it with no stored
			// expansion, and B validated once so the answer is cached
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			IValidationSupport.CodeValidationResult before = validateCode(VS_URL, CS_URL, "B");
			assertThat(before.isOk()).as(before.getMessage()).isTrue();

			// When B is removed from the same version in REMOVE mode
			importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

			// Then B no longer validates against the ValueSet, and A still does
			IValidationSupport.CodeValidationResult removed = validateCode(VS_URL, CS_URL, "B");
			assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
			IValidationSupport.CodeValidationResult kept = validateCode(VS_URL, CS_URL, "A");
			assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
		}

		@Test
		void validate_removeImportFromPreExpandedCodeSystem_rejectsTheRemovedCodeForARequiredBinding() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A and B, a ValueSet including all of it, pre-expanded, a profile
			// binding Observation.code to the ValueSet, and an Observation with B validated once
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);
			createProfileWithRequiredBindingTo(VS_URL);
			assertHasNoErrors(validateObservationWithCode("B"));

			// When B is removed from the same version in REMOVE mode
			importCustomTerminology(ImportTerminologyModeEnum.REMOVE, "B");

			// Then an Observation with B fails the binding, and one with A still passes
			assertHasErrors(validateObservationWithCode("B"));
			assertHasNoErrors(validateObservationWithCode("A"));
		}

		@Test
		void validateCode_snapshotImportReplacingPreExpandedVersion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A and B, and a ValueSet including all of it, pre-expanded
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

			// When the same version is imported again in SNAPSHOT mode holding A and C
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

			// Then C validates against the ValueSet and B no longer does
			IValidationSupport.CodeValidationResult added = validateCode(VS_URL, CS_URL, "C");
			assertThat(added.isOk()).as(added.getMessage()).isTrue();
			IValidationSupport.CodeValidationResult dropped = validateCode(VS_URL, CS_URL, "B");
			assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
		}

		@Test
		void validateCode_snapshotImportWithNoStoredExpansion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
			myStorageSettings.setPreExpandValueSets(false);

			// Given a CodeSystem imported holding A and B, a ValueSet including all of it with no stored
			// expansion, and B and C validated once so both answers are cached
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			IValidationSupport.CodeValidationResult beforeB = validateCode(VS_URL, CS_URL, "B");
			assertThat(beforeB.isOk()).as(beforeB.getMessage()).isTrue();
			IValidationSupport.CodeValidationResult beforeC = validateCode(VS_URL, CS_URL, "C");
			assertThat(beforeC.isOk()).as(beforeC.getMessage()).isFalse();

			// When the same version is imported again in SNAPSHOT mode holding A and C
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

			// Then C validates against the ValueSet and B no longer does
			IValidationSupport.CodeValidationResult added = validateCode(VS_URL, CS_URL, "C");
			assertThat(added.isOk()).as(added.getMessage()).isTrue();
			IValidationSupport.CodeValidationResult dropped = validateCode(VS_URL, CS_URL, "B");
			assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
		}

		@Test
		void validateCode_snapshotImportOfNewCurrentVersion_acceptsTheNewCodeAndRejectsTheDroppedOne() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given version 1.0 of a CodeSystem imported holding A and B, and a ValueSet including all of it,
			// pre-expanded against 1.0
			importCustomTerminology("1.0", ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

			// When version 2.0 is imported in SNAPSHOT mode holding A and C, and becomes current
			importCustomTerminology("2.0", ImportTerminologyModeEnum.SNAPSHOT, "A", "C");

			// Then C validates against the ValueSet and B no longer does
			IValidationSupport.CodeValidationResult added = validateCode(VS_URL, CS_URL, "C");
			assertThat(added.isOk()).as(added.getMessage()).isTrue();
			IValidationSupport.CodeValidationResult dropped = validateCode(VS_URL, CS_URL, "B");
			assertThat(dropped.isOk()).as(dropped.getMessage()).isFalse();
		}

		/**
		 * An ADD import commits its concepts before its later steps run, so it must not need its final step to
		 * bring the ValueSet up to date.
		 */
		@Test
		void validateCode_addImportFailingAfterItsConceptsAreStored_acceptsTheAddedCode() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A, and a ValueSet including all of it, pre-expanded
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(1L);

			// When an ADD import stores B, then fails on a hierarchy file it cannot read
			importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum.ADD, "B");

			// Then B, which the failed import stored, validates against the ValueSet
			IValidationSupport.CodeValidationResult outcome = validateCode(VS_URL, CS_URL, "B");
			assertThat(outcome.isOk()).as(outcome.getMessage()).isTrue();
		}

		@Test
		void validateCode_removeImportFailingAfterItsConceptsAreRemoved_rejectsTheRemovedCode() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a CodeSystem imported holding A and B, and a ValueSet including all of it, pre-expanded
			importCustomTerminology(ImportTerminologyModeEnum.SNAPSHOT, "A", "B");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(findTermValueSet(VS_URL).getTotalConcepts()).isEqualTo(2L);

			// When a REMOVE import removes B, then fails on a hierarchy file it cannot read
			importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum.REMOVE, "B");

			// Then B, which the failed import removed, no longer validates against the ValueSet, and A still does
			IValidationSupport.CodeValidationResult removed = validateCode(VS_URL, CS_URL, "B");
			assertThat(removed.isOk()).as(removed.getMessage()).isFalse();
			IValidationSupport.CodeValidationResult kept = validateCode(VS_URL, CS_URL, "A");
			assertThat(kept.isOk()).as(kept.getMessage()).isTrue();
		}

		/**
		 * Importing a new version of a CodeSystem clears the stored expansions that hold its codes. The ValueSet must
		 * then expand from the new version, not from the version that was current while the import ran.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_newCodeSystemVersionImported_resetsTheExpansionAndExpandsFromTheNewVersion() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet pre-expanded from version 1 of an imported CodeSystem, holding A
			importCustomTerminology("1", ImportTerminologyModeEnum.SNAPSHOT, "A");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet(VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(VS_URL)).containsExactly("A");

			// When version 2, holding only B, is imported and made current
			importCustomTerminology("2", ImportTerminologyModeEnum.SNAPSHOT, "B");

			// Then the ValueSet is NOT_EXPANDED with no stored codes, and expands from version 2 to only B
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, findTermValueSet(VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(VS_URL)).isEmpty();
			assertThat(expandedCodes(VS_URL)).containsExactly("B");
		}

		/**
		 * Control for {@link #preExpansion_newCodeSystemVersionImported_resetsTheExpansionAndExpandsFromTheNewVersion}: a version
		 * imported without being made current does not change what the ValueSet expands to.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_newCodeSystemVersionImportedNotCurrent_stillExpandsFromTheCurrentVersion() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet pre-expanded from version 1 of an imported CodeSystem, holding A
			importCustomTerminology("1", ImportTerminologyModeEnum.SNAPSHOT, "A");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(storedExpansionCodes(VS_URL)).containsExactly("A");

			// When version 2, holding only B, is imported without being made current
			importCustomTerminologyWithoutMakingItCurrent("2", ImportTerminologyModeEnum.SNAPSHOT, "B");

			// Then the ValueSet still expands from version 1, to A
			assertThat(expandedCodes(VS_URL)).containsExactly("A");
		}

		/**
		 * A delta import ({@code $apply-codesystem-delta-add}) changes the version it names in place. When that is the
		 * current version, the stored expansion must be reset even though the import does not make the version current.
		 */
		// Created by Claude Opus 5.5
		@Test
		void preExpansion_deltaAddedToCurrentVersionNotMadeCurrent_resetsTheExpansionAndExpandsWithTheAddedCode() {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet pre-expanded from version 1 of an imported CodeSystem, holding A
			importCustomTerminology("1", ImportTerminologyModeEnum.SNAPSHOT, "A");
			myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), mySrd);
			myBatch2JobHelper.awaitNoJobsRunning();
			assertThat(storedExpansionCodes(VS_URL)).containsExactly("A");

			// When B is added to version 1 by a delta import that does not make the version current
			importCustomTerminologyWithoutMakingItCurrent("1", ImportTerminologyModeEnum.ADD, "B");

			// Then the ValueSet is NOT_EXPANDED with no stored codes, and expands to A and B
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, findTermValueSet(VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(VS_URL)).isEmpty();
			assertThat(expandedCodes(VS_URL)).containsExactly("A", "B");
		}

		/** Fails the job in its hierarchy step, after its concepts step has committed. */
		private void importCustomTerminologyFailingAfterItsConcepts(ImportTerminologyModeEnum theMode, String theCode) {
			CustomTerminologyCsvBuilder concepts = new CustomTerminologyCsvBuilder();
			concepts.addConcept(theCode).withDisplay("Code " + theCode);
			ZipCollectionBuilder files = new ZipCollectionBuilder(false);
			try {
				files.addFileText(concepts.getConceptsCsv(), TerminologyConstants.CUSTOM_CONCEPTS_FILE);
				files.addFileText("NOT_A_HIERARCHY_COLUMN\n" + theCode + "\n", TerminologyConstants.CUSTOM_HIERARCHY_FILE);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			String jobId = myTerminologyTestHelper.startImportCustomJobAndWaitForFailure(CS_URL, "1.0", files, theMode);
			// Stop it retrying the failed step, which would never reach the final step either
			myJobCoordinator.cancelInstance(jobId);
		}

		private void givenOtherPreExpandedValueSet() {
			CodeSystem cs = new CodeSystem();
			cs.setUrl(OTHER_CS_URL);
			cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
			cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			cs.addConcept().setCode("X").setDisplay("Code X");
			myCodeSystemDao.create(cs, mySrd);

			ValueSet vs = new ValueSet();
			vs.setUrl(OTHER_VS_URL);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			vs.getCompose().addInclude().setSystem(OTHER_CS_URL);
			myValueSetDao.create(vs, mySrd);
		}

		private void createProfileWithRequiredBindingTo(String theValueSetUrl) {
			StructureDefinition profile = new StructureDefinition();
			profile.setUrl(PROFILE_URL);
			profile.setName("CodedObservation");
			profile.setStatus(Enumerations.PublicationStatus.ACTIVE);
			profile.setFhirVersion(Enumerations.FHIRVersion._4_0_1);
			profile.setKind(StructureDefinition.StructureDefinitionKind.RESOURCE);
			profile.setAbstract(false);
			profile.setType("Observation");
			profile.setBaseDefinition("http://hl7.org/fhir/StructureDefinition/Observation");
			profile.setDerivation(StructureDefinition.TypeDerivationRule.CONSTRAINT);
			ElementDefinition root = profile.getDifferential().addElement();
			root.setId("Observation");
			root.setPath("Observation");
			ElementDefinition code = profile.getDifferential().addElement();
			code.setId("Observation.code");
			code.setPath("Observation.code");
			code.getBinding().setStrength(Enumerations.BindingStrength.REQUIRED).setValueSet(theValueSetUrl);
			myStructureDefinitionDao.create(profile, mySrd);
		}

		private OperationOutcome validateObservationWithCode(String theCode) {
			Observation observation = new Observation();
			observation.getMeta().addProfile(PROFILE_URL);
			observation.setStatus(Observation.ObservationStatus.FINAL);
			observation.getCode().addCoding().setSystem(CS_URL).setCode(theCode).setDisplay("Code " + theCode);
			try {
				MethodOutcome outcome =
					myObservationDao.validate(observation, null, null, null, ValidationModeEnum.CREATE, null, mySrd);
				return (OperationOutcome) outcome.getOperationOutcome();
			} catch (PreconditionFailedException e) {
				return (OperationOutcome) e.getOperationOutcome();
			}
		}

		private IValidationSupport.CodeValidationResult validateCode(
				String theValueSetUrl, String theSystem, String theCode) {
			return myValueSetDao.validateCode(
				new CodeType(theValueSetUrl), null, new CodeType(theCode), new CodeType(theSystem), null, null, null,
				mySrd);
		}
	}
	/**
	 * A CodeSystem stored while a ValueSet that includes it is pre-expanded must not leave the ValueSet expanded
	 * without the CodeSystem's codes. Each test holds the job after it has written its concepts and before it
	 * activates them, then stores the CodeSystem.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8948">Issue #8948</a>
	 */
	// Created by Claude Opus 5.5
	@Nested
	class WhenACodeSystemIsStoredDuringPreExpansion {

		private static final String STORED_CS_URL = "http://cs-stored-during-preexpansion";
		private static final String OTHER_CS_URL = "http://cs-other-during-preexpansion";
		private static final String INCLUDING_VS_URL = "http://vs-codesystem-stored-during-preexpansion";

		/**
		 * The job has written none of the stored CodeSystem's codes when the CodeSystem is stored.
		 */
		@Test
		void preExpansion_codeSystemStoredBeforeTheJobWroteAnyOfItsCodes_expansionHoldsItsCodes() throws InterruptedException {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet including a not-present placeholder of one CodeSystem, and another holding B
			CodeSystem storedCodeSystem = newCodeSystem("cs-stored-during-preexpansion", STORED_CS_URL);
			storedCodeSystem.setContent(CodeSystem.CodeSystemContentMode.NOTPRESENT);
			myCodeSystemDao.update(storedCodeSystem, mySrd);
			CodeSystem otherCodeSystem = newCodeSystem("cs-other-during-preexpansion", OTHER_CS_URL);
			otherCodeSystem.addConcept().setCode("B").setDisplay("Code B");
			myCodeSystemDao.update(otherCodeSystem, mySrd);

			HoldStepInterceptor hold = new HoldStepInterceptor(STEP_ID_LOAD_ALL_CONCEPT_IDS);
			registerInterceptor(hold);
			try {
				// and its pre-expansion held after writing B
				myValueSetDao.create(newValueSetIncluding(STORED_CS_URL, OTHER_CS_URL), mySrd);
				awaitHeld(hold);

				// When the placeholder is stored with A
				storedCodeSystem.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
				storedCodeSystem.addConcept().setCode("A").setDisplay("Code A");
				myCodeSystemDao.update(storedCodeSystem, mySrd);

				// and the held job finishes
				hold.release();
				assertTrue(hold.awaitDone(30, TimeUnit.SECONDS));
			} finally {
				hold.release();
				unregisterInterceptor(hold);
			}
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the stored expansion holds A and B
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet(INCLUDING_VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(INCLUDING_VS_URL)).containsExactly("A", "B");
		}

		/**
		 * The job has written some of the stored CodeSystem's codes when the CodeSystem is stored, and finishes after the
		 * pre-expansion that the store queues.
		 */
		@Test
		void preExpansion_codeSystemStoredAfterTheJobWroteSomeOfItsCodes_expansionHoldsItsNewCodes() throws InterruptedException {
			myStorageSettings.setPreExpandValueSets(true);

			// Given a ValueSet including a CodeSystem holding A
			CodeSystem storedCodeSystem = newCodeSystem("cs-stored-during-preexpansion", STORED_CS_URL);
			storedCodeSystem.addConcept().setCode("A").setDisplay("Code A");
			myCodeSystemDao.update(storedCodeSystem, mySrd);

			HoldStepInterceptor hold = new HoldStepInterceptor(STEP_ID_LOAD_ALL_CONCEPT_IDS);
			registerInterceptor(hold);
			try {
				// and its pre-expansion held after writing A
				myValueSetDao.create(newValueSetIncluding(STORED_CS_URL), mySrd);
				awaitHeld(hold);

				// When the CodeSystem is stored with A and C, and the pre-expansion that store queues finishes
				storedCodeSystem.addConcept().setCode("C").setDisplay("Code C");
				myCodeSystemDao.update(storedCodeSystem, mySrd);
				awaitOtherPreExpansionJobsCompleted(hold.getJobInstanceId());

				// and the held job finishes last
				hold.release();
				assertTrue(hold.awaitDone(30, TimeUnit.SECONDS));
			} finally {
				hold.release();
				unregisterInterceptor(hold);
			}
			myBatch2JobHelper.awaitNoJobsRunning();

			// Then the stored expansion holds A and C
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet(INCLUDING_VS_URL).getExpansionStatus());
			assertThat(storedExpansionCodes(INCLUDING_VS_URL)).containsExactly("A", "C");
		}

		private CodeSystem newCodeSystem(String theId, String theUrl) {
			CodeSystem retVal = new CodeSystem();
			retVal.setId(theId);
			retVal.setUrl(theUrl);
			retVal.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
			retVal.setStatus(Enumerations.PublicationStatus.ACTIVE);
			return retVal;
		}

		private ValueSet newValueSetIncluding(String... theCodeSystemUrls) {
			ValueSet retVal = new ValueSet();
			retVal.setUrl(INCLUDING_VS_URL);
			retVal.setStatus(Enumerations.PublicationStatus.ACTIVE);
			for (String next : theCodeSystemUrls) {
				retVal.getCompose().addInclude().setSystem(next);
			}
			return retVal;
		}

		private void awaitHeld(HoldStepInterceptor theHold) {
			await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				return theHold.isPickedUp();
			});
		}

		private void awaitOtherPreExpansionJobsCompleted(String theHeldJobInstanceId) {
			await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				List<JobInstance> others = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).stream()
					.filter(job -> !job.getInstanceId().equals(theHeldJobInstanceId))
					.toList();
				return !others.isEmpty() && others.stream().allMatch(job -> job.getStatus() == StatusEnum.COMPLETED);
			});
		}
	}

	/**
	 * What a pre-expansion job leaves behind when it fails or is cancelled before its last step, which is
	 * the only step that reports an outcome on the ValueSet. Without anything handling the end of such a job,
	 * the ValueSet stays at {@link TermValueSetPreExpansionStatusEnum#EXPANSION_IN_PROGRESS} and its staging
	 * version stays in the database.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8876">Issue #8876</a>
	 */
	@Nested
	class WhenTheJobEndsBeforeItsLastStep {

		private static final int CONCEPT_COUNT = 5;

		@Test
		void preExpansion_cancelledAfterStaging_marksFailedToExpandAndDropsTheStagingVersion() {
			myStorageSettings.setPreExpandValueSets(true);
			givenCodeSystemAndValueSetIncludingIt();
			String jobInstanceId = awaitPreExpansionJobHasStaged();

			myJobCoordinator.cancelInstance(jobInstanceId);
			myBatch2JobHelper.awaitNoJobsRunning();

			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).containsIgnoringCase("cancelled");
			assertStagingVersionWasDroppedByCleanupJob();
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.count())).isZero();
		}

		/**
		 * A work chunk is failed here the way batch2 fails one whose step threw an error that is not retried,
		 * or was retried too often. Step 8 never runs for such a job.
		 */
		@Test
		void preExpansion_workChunkFailsAfterStaging_marksFailedToExpandWithTheJobErrorAndDropsTheStagingVersion() {
			myStorageSettings.setPreExpandValueSets(true);
			givenCodeSystemAndValueSetIncludingIt();
			String jobInstanceId = awaitPreExpansionJobHasStaged();

			myJobPersistence.onWorkChunkFailed(
				awaitWorkChunkId(jobInstanceId, STEP_ID_GENERATE_REPORT), "the step failed unexpectedly");
			myBatch2JobHelper.awaitNoJobsRunning();

			assertEquals(StatusEnum.FAILED, myJobCoordinator.getInstance(jobInstanceId).getStatus());
			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).contains("the step failed unexpectedly");
			assertStagingVersionWasDroppedByCleanupJob();
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.count())).isZero();
		}

		/**
		 * batch2 moves a cancelled job to its ended status without waiting for the chunks that are executing.
		 * Here the cancel is processed after the first step was picked up and before it stages, so nothing
		 * that reacts to the cancel alone finds a staging version to act on.
		 */
		@Test
		void preExpansion_cancelledWhileItsFirstStepRuns_marksFailedToExpandAndDropsTheStagingVersion() throws InterruptedException {
			myStorageSettings.setPreExpandValueSets(true);
			HoldStepInterceptor interceptor = new HoldStepInterceptor(STEP_ID_INITIATE_JOB);
			registerInterceptor(interceptor);
			try {
				givenCodeSystemAndValueSetIncludingIt();

				// the first step is picked up, and held before it does anything
				await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
					myBatch2JobHelper.forceRunActiveJobMaintenancePass();
					return interceptor.isPickedUp();
				});
				String jobInstanceId = interceptor.getJobInstanceId();

				// the cancel is processed while the step is held
				myJobCoordinator.cancelInstance(jobInstanceId);
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				assertEquals(StatusEnum.CANCELLED, myJobCoordinator.getInstance(jobInstanceId).getStatus());
				assertThat(findStagingVersionIds()).isEmpty();

				// the step now runs to its end
				interceptor.release();
				assertTrue(interceptor.awaitDone(30, TimeUnit.SECONDS));
			} finally {
				interceptor.release();
				unregisterInterceptor(interceptor);
			}
			myBatch2JobHelper.awaitNoJobsRunning();

			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).containsIgnoringCase("cancelled");
			assertStagingVersionWasDroppedByCleanupJob();
		}

		@Test
		void preExpansion_cancelledBeforeItsFirstStepRuns_leavesTheValueSetAlone() {
			myStorageSettings.setPreExpandValueSets(true);
			givenCodeSystemAndValueSetIncludingIt();
			String jobInstanceId = myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET).get(0).getInstanceId();
			assertThat(findStagingVersionIds()).isEmpty();

			myJobCoordinator.cancelInstance(jobInstanceId);
			myBatch2JobHelper.awaitNoJobsRunning();

			assertEquals(StatusEnum.CANCELLED, myJobCoordinator.getInstance(jobInstanceId).getStatus());
			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(findStagingVersionIds()).isEmpty();
			assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET_CLEANUP)).isEmpty();
		}

		/**
		 * The earlier expansion is not used while the ValueSet is marked as failed to expand, but it must not
		 * be mistaken for a staging version and dropped: its row carries an intended version too.
		 */
		@Test
		void preExpansion_reExpansionCancelledAfterStaging_keepsTheRowAndConceptsOfTheEarlierExpansion() {
			myStorageSettings.setPreExpandValueSets(true);
			givenCodeSystemAndValueSetIncludingIt();
			myBatch2JobHelper.awaitNoJobsRunning();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet().getExpansionStatus());
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.count())).isEqualTo(CONCEPT_COUNT);

			startPreExpansionJob();
			String jobInstanceId = awaitPreExpansionJobHasStaged();
			myJobCoordinator.cancelInstance(jobInstanceId);
			myBatch2JobHelper.awaitNoJobsRunning();

			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND, termValueSet.getExpansionStatus());
			assertStagingVersionWasDroppedByCleanupJob();
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.countByTermValueSet(termValueSet)))
				.isEqualTo(CONCEPT_COUNT);
		}

		/**
		 * Updating a ValueSet deletes its staging versions and starts a new job. The job that was running is
		 * left without its staging version and fails, which must not show on the ValueSet.
		 */
		@Test
		void preExpansion_supersededByAnUpdateOfTheValueSet_failsWithoutDisturbingTheNewerJob() {
			myStorageSettings.setPreExpandValueSets(true);
			IIdType valueSetId = givenCodeSystemAndValueSetIncludingIt();
			String supersededJobInstanceId = awaitPreExpansionJobHasStaged();

			ValueSet updatedValueSet = newValueSetIncludingWholeCodeSystem();
			updatedValueSet.setId(valueSetId);
			updatedValueSet.setName("updated");
			myValueSetDao.update(updatedValueSet, newSrd());
			myBatch2JobHelper.awaitNoJobsRunning();

			assertEquals(StatusEnum.FAILED, myJobCoordinator.getInstance(supersededJobInstanceId).getStatus());
			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(findStagingVersionIds()).isEmpty();
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.count())).isEqualTo(CONCEPT_COUNT);
		}

		/**
		 * The last step reports the failure of a job whose ValueSet another job has expanded meanwhile.
		 */
		@Test
		void preExpansion_reportsFailureAfterAnotherJobExpandedTheValueSet_keepsTheExpandedStatus() {
			myStorageSettings.setPreExpandValueSets(true);
			ValueSet vs = new ValueSet();
			vs.setUrl(VS_URL);
			vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
			vs.getCompose().addInclude().setSystem("http://unknown-system");
			myValueSetDao.create(vs, newSrd());
			String jobInstanceId = awaitPreExpansionJobHasStaged();

			runInTransaction(() -> {
				TermValueSet termValueSet = myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow();
				termValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.EXPANDED);
				myTermValueSetDao.save(termValueSet);
			});
			myBatch2JobHelper.awaitNoJobsRunning();

			assertEquals(StatusEnum.FAILED, myJobCoordinator.getInstance(jobInstanceId).getStatus());
			TermValueSet termValueSet = findTermValueSet();
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, termValueSet.getExpansionStatus());
			assertThat(termValueSet.getExpansionError()).isNull();
			assertThat(findStagingVersionIds()).isEmpty();
		}

		/**
		 * A staging version that matches no job instance, as one staged before staging versions were named
		 * after their job. It is found and dropped by the next expansion of the ValueSet.
		 */
		@Test
		void preExpansion_valueSetHasAStagingVersionOfNoJob_expandsAndDropsThatStagingVersion() {
			myStorageSettings.setPreExpandValueSets(true);
			givenCodeSystemAndValueSetIncludingIt();
			myBatch2JobHelper.awaitNoJobsRunning();
			String abandonedStagingVersionId = myTermValueSetStorageSvc.startStagingVersion(VS_URL, null, UUID.randomUUID().toString());
			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANSION_IN_PROGRESS, findTermValueSet().getExpansionStatus());

			startPreExpansionJob();
			myBatch2JobHelper.awaitNoJobsRunning();

			assertEquals(TermValueSetPreExpansionStatusEnum.EXPANDED, findTermValueSet().getExpansionStatus());
			assertThat(runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndVersion(VS_URL, abandonedStagingVersionId)))
				.isEmpty();
			assertStagingVersionWasDroppedByCleanupJob();
			assertThat(runInTransaction(() -> myTermValueSetConceptDao.count())).isEqualTo(CONCEPT_COUNT);
		}

		private IIdType givenCodeSystemAndValueSetIncludingIt() {
			myCodeSystemDao.create(newHierarchicalCodeSystem(CONCEPT_COUNT), newSrd());
			// storing the ValueSet starts the pre-expansion job on commit
			return myValueSetDao.create(newValueSetIncludingWholeCodeSystem(), newSrd()).getId().toUnqualifiedVersionless();
		}

		private void startPreExpansionJob() {
			PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
			parameters.setUrl(VS_URL);
			JobInstanceStartRequest request = new JobInstanceStartRequest();
			request.setJobDefinitionId(JOB_ID_PRE_EXPAND_VALUESET);
			request.setParameters(parameters);
			myJobCoordinator.startInstance(mySrd, request);
		}

		/**
		 * Scheduling is disabled in these tests, so a job only advances when a maintenance pass is forced. No
		 * pass is forced once the job has staged, so the job cannot get past the step it has reached by then.
		 *
		 * @return the ID of the job instance, which its staging version is named after
		 */
		private String awaitPreExpansionJobHasStaged() {
			await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
				myBatch2JobHelper.forceRunActiveJobMaintenancePass();
				return !findStagingVersionIds().isEmpty();
			});
			List<String> stagingVersionIds = findStagingVersionIds();
			assertThat(stagingVersionIds).hasSize(1);
			return stagingVersionIds.get(0);
		}

		private String awaitWorkChunkId(String theJobInstanceId, String theTargetStepId) {
			return await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(
				() -> runInTransaction(() -> myWorkChunkRepository.findAll().stream()
					.filter(chunk -> chunk.getInstanceId().equals(theJobInstanceId))
					.filter(chunk -> chunk.getTargetStepId().equals(theTargetStepId))
					.map(Batch2WorkChunkEntity::getId)
					.findFirst()),
				Optional::isPresent).orElseThrow();
		}

		private List<String> findStagingVersionIds() {
			return runInTransaction(() -> myTermValueSetDao
				.findStagingVersions(VS_URL, TermValueSetStorageSvcImpl.INTENDED_VERSION_ID_NULL).stream()
				.map(TermValueSet::getVersion)
				.toList());
		}

		private TermValueSet findTermValueSet() {
			return runInTransaction(() -> myTermValueSetDao.findTermValueSetByUrlAndNullVersion(VS_URL).orElseThrow());
		}

		private void assertStagingVersionWasDroppedByCleanupJob() {
			assertThat(myBatch2JobHelper.findJobsByDefinition(JOB_ID_PRE_EXPAND_VALUESET_CLEANUP))
				.extracting(JobInstance::getStatus)
				.isNotEmpty()
				.containsOnly(StatusEnum.COMPLETED);
			assertThat(runInTransaction(() -> myTermValueSetDao.count())).isEqualTo(1);
		}
	}

	/**
	 * Holds one step of the first pre-expansion job that reaches it, between being picked up and running, until the
	 * test releases it. Other jobs run that step unheld. Register it before the job starts.
	 */
	// Created by Claude Opus 5.5
	public static class HoldStepInterceptor {
		private final String myStepId;
		private final CountDownLatch myPickedUp = new CountDownLatch(1);
		private final CountDownLatch myRelease = new CountDownLatch(1);
		private final CountDownLatch myDone = new CountDownLatch(1);
		private volatile String myJobInstanceId;

		/**
		 * @param theStepId the pre-expansion job step to hold
		 */
		public HoldStepInterceptor(String theStepId) {
			myStepId = theStepId;
		}

		@Hook(Pointcut.BATCH2_CHUNK_PROCESS_FILTER)
		public IInterceptorFilterHook holdStep(JobInstance theJobInstance, WorkChunk theWorkChunk) {
			return theContinuation -> {
				boolean held = JOB_ID_PRE_EXPAND_VALUESET.equals(theJobInstance.getJobDefinitionId())
						&& myStepId.equals(theWorkChunk.getTargetStepId())
						&& claim(theJobInstance.getInstanceId());
				if (!held) {
					theContinuation.run();
					return;
				}

				myPickedUp.countDown();
				try {
					if (!myRelease.await(60, TimeUnit.SECONDS)) {
						throw new IllegalStateException("The test did not release the held step");
					}
					theContinuation.run();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				} finally {
					myDone.countDown();
				}
			};
		}

		/**
		 * @return whether a job has picked up the held step
		 */
		public boolean isPickedUp() {
			return myPickedUp.getCount() == 0;
		}

		/**
		 * @return the ID of the job instance whose step is held, or {@code null} before one picks it up
		 */
		public String getJobInstanceId() {
			return myJobInstanceId;
		}

		/**
		 * Lets the held step run. Calling it again, or before the step is picked up, does no harm.
		 */
		public void release() {
			myRelease.countDown();
		}

		/**
		 * @return whether the held step finished running within the given time
		 */
		public boolean awaitDone(long theTimeout, TimeUnit theUnit) throws InterruptedException {
			return myDone.await(theTimeout, theUnit);
		}

		private synchronized boolean claim(String theJobInstanceId) {
			if (myJobInstanceId == null) {
				myJobInstanceId = theJobInstanceId;
				return true;
			}
			return false;
		}
	}
}
