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
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * How the {@code expansionStatus}, {@code expansionError}, and {@code expansionTimestamp} of a {@link TermValueSet}
 * change across failure/retry, success/breakage, and ValueSet activate/deactivate, and how storing a ValueSet
 * starts its pre-expansion job.
 */
// Created by claude-sonnet-5
class TermValueSetPreExpansionValueSetStoredR4Test extends BaseTermR4Test
		implements ITermValueSetPreExpansionTestDataBuilder {

	@Test
	void preExpansion_onExpansionFailure_persistsExpansionError() {
		myStorageSettings.setPreExpandValueSets(true);

		// Given an active ValueSet that references a CodeSystem which cannot be resolved
		ValueSet vs = newValueSetIncludingWholeCodeSystem("http://vs-failed-expansion", "http://unknown-system");
		vs.setId("ValueSet/vs-failed-expansion");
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
		myInterceptorRegistry.registerAnonymousInterceptor(
			Pointcut.STORAGE_PRECREATE_BATCH_JOB_INSTANCE, (pointcut, params) -> {
				throw new InternalErrorException("simulated job creation failure");
			});
		ValueSet vs = newValueSetIncludingWholeCodeSystem("http://vs-without-job", "http://unknown-system");
		vs.setId("ValueSet/vs-without-job");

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
		ValueSet vs = newValueSetIncludingWholeCodeSystem("http://vs-job-request", "http://unknown-system");
		vs.setId("ValueSet/vs-job-request");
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
		myCodeSystemDao.create(newHierarchicalCodeSystem(CS_URL, 3), newSrd());
		// ValidationSupportChain caches the miss
		assertThat(myValidationSupport.fetchValueSet(VS_URL, null)).isNull();

		myValueSetDao.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd());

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
		myCodeSystemDao.create(newHierarchicalCodeSystem(CS_URL, 3), newSrd());
		IIdType storedId = myValueSetDao
			.create(newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL), newSrd())
			.getId()
			.toUnqualifiedVersionless();
		// nothing is cached for the URL when the duplicate arrives
		myValidationSupport.invalidateCaches();

		ValueSet duplicateValueSet = newValueSetIncludingWholeCodeSystem(VS_URL, CS_URL);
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
		ValueSet vs = newValueSetIncludingWholeCodeSystem("http://vs-fail-then-fix", "http://cs-fail-then-fix");
		vs.setId("vs-fail-then-fix");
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
		myCodeSystemDao.create(newCodeSystemWithConcepts("http://cs-fail-then-fix", "A"), mySrd);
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
		CodeSystem cs = newCodeSystemWithConcepts("http://cs-success-then-broken", "A");
		cs.setId("cs-success-then-broken");
		myCodeSystemDao.update(cs, mySrd);

		ValueSet vs =
			newValueSetIncludingWholeCodeSystem("http://vs-success-then-broken", "http://cs-success-then-broken");
		vs.setId("vs-success-then-broken");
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
			Optional<TermValueSet> optionalValueSetByUrl =
				myTermValueSetDao.findTermValueSetByUrlAndNullVersion("http://foo/vs");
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
			Optional<TermValueSet> optionalValueSetByUrl =
				myTermValueSetDao.findTermValueSetByUrlAndNullVersion("http://foo/vs");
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
		ValueSet vs = newValueSetIncludingWholeCodeSystem(
			"http://vs-deactivate-then-reactivate", Enumerations.AdministrativeGender.MALE.getSystem());
		vs.setId("vs-deactivate-then-reactivate");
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
}
