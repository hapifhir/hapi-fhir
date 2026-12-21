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
import ca.uhn.fhir.batch2.model.WorkChunk;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.IBaseInterceptorBroadcaster.IInterceptorFilterHook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET;
import static org.awaitility.Awaitility.await;

/**
 * Holds one step of the first pre-expansion job that reaches it, between being picked up and running, until the
 * test releases it. Other jobs run that step unheld. Register it before the job starts.
 */
// Created by Claude Opus 5.5
class HoldPreExpansionStepInterceptor {
	private final String myStepId;
	private final CountDownLatch myPickedUp = new CountDownLatch(1);
	private final CountDownLatch myRelease = new CountDownLatch(1);
	private final CountDownLatch myDone = new CountDownLatch(1);
	private volatile String myJobInstanceId;

	/**
	 * @param theStepId the pre-expansion job step to hold
	 */
	public HoldPreExpansionStepInterceptor(@Nonnull String theStepId) {
		myStepId = theStepId;
	}

	@Hook(Pointcut.BATCH2_CHUNK_PROCESS_FILTER)
	@Nonnull
	public IInterceptorFilterHook holdStep(@Nonnull JobInstance theJobInstance, @Nonnull WorkChunk theWorkChunk) {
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
	 * Runs job maintenance passes until a job picks up the held step, so that the step's work chunk is
	 * dispatched without waiting for the scheduled maintenance.
	 *
	 * @param theBatch2JobHelper the helper that runs the maintenance passes
	 */
	public void awaitPickedUp(@Nonnull Batch2JobHelper theBatch2JobHelper) {
		await().atMost(Batch2JobHelper.DEFAULT_WAIT_DURATION).until(() -> {
			theBatch2JobHelper.forceRunActiveJobMaintenancePass();
			return myPickedUp.getCount() == 0;
		});
	}

	/**
	 * @return the ID of the job instance whose step is held, or {@code null} before one picks it up
	 */
	@Nullable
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
	public boolean awaitDone(long theTimeout, @Nonnull TimeUnit theUnit) throws InterruptedException {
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
