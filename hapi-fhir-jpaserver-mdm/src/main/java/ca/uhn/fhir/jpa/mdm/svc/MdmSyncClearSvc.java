/*-
 * #%L
 * HAPI FHIR JPA Server - Master Data Management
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
package ca.uhn.fhir.jpa.mdm.svc;

import ca.uhn.fhir.batch2.util.Batch2Utils;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.svc.IDeleteExpungeSvc;
import ca.uhn.fhir.jpa.api.svc.IGoldenResourceSearchSvc;
import ca.uhn.fhir.jpa.api.svc.IMdmClearHelperSvc;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.mdm.api.IMdmSettings;
import ca.uhn.fhir.mdm.api.paging.MdmPageRequest;
import ca.uhn.fhir.mdm.api.params.MdmQuerySearchParameters;
import ca.uhn.fhir.mdm.dao.IMdmLinkDao;
import ca.uhn.fhir.mdm.interceptor.MdmStorageInterceptor;
import ca.uhn.fhir.mdm.model.MdmClearOutcome;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ca.uhn.fhir.rest.server.provider.ProviderConstants;
import ca.uhn.fhir.util.ThreadPoolUtil;
import com.google.common.annotations.VisibleForTesting;
import org.apache.commons.collections4.ListUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs {@code $mdm-clear} without a batch job, at most one clear per partition at a time.
 */
// Created by claude-opus-5-5
@SuppressWarnings({"rawtypes", "unchecked"})
public class MdmSyncClearSvc implements DisposableBean {
	private static final Logger ourLog = LoggerFactory.getLogger(MdmSyncClearSvc.class);

	static final int MAX_WAIT_SECONDS = 300;
	private static final int DELETE_BATCH_SIZE = 500;
	private static final int THREAD_POOL_SIZE = 2;
	private static final int THREAD_POOL_QUEUE_CAPACITY = 100;

	private final IMdmSettings myMdmSettings;
	private final IMdmLinkDao myMdmLinkDao;
	private final IGoldenResourceSearchSvc myGoldenResourceSearchSvc;
	private final IMdmClearHelperSvc<? extends IResourcePersistentId<?>> myMdmClearHelperSvc;
	private final IHapiTransactionService myTransactionService;
	private final ConcurrentHashMap<String, CompletableFuture<Integer>> myRunningClears = new ConcurrentHashMap<>();
	private final ThreadPoolTaskExecutor myExecutor;

	public MdmSyncClearSvc(
			IMdmSettings theMdmSettings,
			IMdmLinkDao theMdmLinkDao,
			IGoldenResourceSearchSvc theGoldenResourceSearchSvc,
			IMdmClearHelperSvc<? extends IResourcePersistentId<?>> theMdmClearHelperSvc,
			IHapiTransactionService theTransactionService) {
		this(
				theMdmSettings,
				theMdmLinkDao,
				theGoldenResourceSearchSvc,
				theMdmClearHelperSvc,
				theTransactionService,
				THREAD_POOL_SIZE,
				THREAD_POOL_QUEUE_CAPACITY);
	}

	@VisibleForTesting
	MdmSyncClearSvc(
			IMdmSettings theMdmSettings,
			IMdmLinkDao theMdmLinkDao,
			IGoldenResourceSearchSvc theGoldenResourceSearchSvc,
			IMdmClearHelperSvc<? extends IResourcePersistentId<?>> theMdmClearHelperSvc,
			IHapiTransactionService theTransactionService,
			int theThreadPoolSize,
			int theQueueCapacity) {
		myMdmSettings = theMdmSettings;
		myMdmLinkDao = theMdmLinkDao;
		myGoldenResourceSearchSvc = theGoldenResourceSearchSvc;
		myMdmClearHelperSvc = theMdmClearHelperSvc;
		myTransactionService = theTransactionService;
		myExecutor = ThreadPoolUtil.newThreadPool(
				theThreadPoolSize,
				theThreadPoolSize,
				"mdm-sync-clear-",
				theQueueCapacity,
				new ThreadPoolExecutor.AbortPolicy());
	}

	/**
	 * Clears the MDM links and golden resources of the given types in the given partition, or joins the clear
	 * already running for that partition.
	 *
	 * @param theResourceNames the MDM resource types to clear, used only if no clear is running for the partition
	 * @param theRequestPartitionId the partition to clear
	 * @param theWaitSeconds how long to wait for the clear to finish, capped at {@value #MAX_WAIT_SECONDS}
	 * @return the outcome, {@link MdmClearOutcome.Status#IN_PROGRESS} if the clear did not finish in time
	 * @throws UnprocessableEntityException if no clear is running and the partition holds more MDM links than
	 * {@link IMdmSettings#getSyncMdmClearMaxLinkCount()}
	 */
	public MdmClearOutcome clear(
			List<String> theResourceNames, RequestPartitionId theRequestPartitionId, int theWaitSeconds) {
		String partitionKey = toPartitionKey(theRequestPartitionId);
		CompletableFuture<Integer> clear = myRunningClears.get(partitionKey);
		if (clear == null) {
			validateLinkCount(theRequestPartitionId);
			clear = startOrJoin(partitionKey, theResourceNames, theRequestPartitionId);
		}
		return await(clear, capWaitSeconds(theWaitSeconds));
	}

	@VisibleForTesting
	static int capWaitSeconds(int theWaitSeconds) {
		return Math.min(Math.max(theWaitSeconds, 0), MAX_WAIT_SECONDS);
	}

	private void validateLinkCount(RequestPartitionId theRequestPartitionId) {
		long linkCount = countLinks(theRequestPartitionId);
		int maxLinkCount = myMdmSettings.getSyncMdmClearMaxLinkCount();
		if (linkCount > maxLinkCount) {
			throw new UnprocessableEntityException(Msg.code(3095) + ProviderConstants.OPERATION_MDM_CLEAR
					+ " cannot run synchronously: the partition holds " + linkCount
					+ " MDM links, more than the maximum of " + maxLinkCount
					+ ". Send the request without a Prefer: wait header to clear with a batch job.");
		}
	}

	private long countLinks(RequestPartitionId theRequestPartitionId) {
		MdmQuerySearchParameters params = new MdmQuerySearchParameters(new MdmPageRequest(0, 1, 1, 1));
		if (theRequestPartitionId.hasPartitionIds()) {
			params.setPartitionIds(theRequestPartitionId.getPartitionIds());
		}
		return myTransactionService
				.withSystemRequest()
				.withRequestPartitionId(theRequestPartitionId)
				.readOnly()
				.execute(() -> myMdmLinkDao.search(params).getTotalElements());
	}

	private CompletableFuture<Integer> startOrJoin(
			String thePartitionKey, List<String> theResourceNames, RequestPartitionId theRequestPartitionId) {
		CompletableFuture<Integer> started = new CompletableFuture<>();
		CompletableFuture<Integer> running = myRunningClears.putIfAbsent(thePartitionKey, started);
		if (running != null) {
			return running;
		}

		try {
			myExecutor.execute(() -> runClear(thePartitionKey, started, theResourceNames, theRequestPartitionId));
		} catch (RejectedExecutionException e) {
			UnclassifiedServerFailureException refused = new UnclassifiedServerFailureException(
					Constants.STATUS_HTTP_503_SERVICE_UNAVAILABLE,
					Msg.code(3100) + "Too many synchronous " + ProviderConstants.OPERATION_MDM_CLEAR
							+ " requests are already queued. Retry later, or send the request without a"
							+ " Prefer: wait header to clear with a batch job.");
			myRunningClears.remove(thePartitionKey, started);
			started.completeExceptionally(refused);
			throw refused;
		}
		return started;
	}

	private void runClear(
			String thePartitionKey,
			CompletableFuture<Integer> theClear,
			List<String> theResourceNames,
			RequestPartitionId theRequestPartitionId) {
		int cleared;
		try {
			cleared = clearPartition(theResourceNames, theRequestPartitionId);
		} catch (Throwable t) {
			ourLog.error("Synchronous $mdm-clear of partition {} failed", thePartitionKey, t);
			myRunningClears.remove(thePartitionKey, theClear);
			theClear.completeExceptionally(t);
			return;
		}
		// Removed before completing so that a request arriving after completion starts a fresh clear
		myRunningClears.remove(thePartitionKey, theClear);
		theClear.complete(cleared);
	}

	private int clearPartition(List<String> theResourceNames, RequestPartitionId theRequestPartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(theRequestPartitionId);
		int cleared = myTransactionService
				.withRequest(requestDetails)
				.withTransactionDetails(new TransactionDetails())
				.execute(() -> {
					MdmStorageInterceptor.setLinksDeletedBeforehand();
					try {
						int total = 0;
						for (String resourceType : theResourceNames) {
							total += clearResourceType(resourceType, theRequestPartitionId);
						}
						return total;
					} finally {
						MdmStorageInterceptor.resetLinksDeletedBeforehand();
					}
				});
		ourLog.info(
				"Synchronous $mdm-clear of partition {} completed. {} golden resources cleared.",
				theRequestPartitionId,
				cleared);
		return cleared;
	}

	private int clearResourceType(String theResourceType, RequestPartitionId theRequestPartitionId) {
		ourLog.info("Synchronously clearing MDM data for resource type: {}", theResourceType);
		List<IResourcePersistentId> goldenPids = myGoldenResourceSearchSvc
				.fetchGoldenResourceIdStream(
						Batch2Utils.BATCH_START_DATE, new Date(), theRequestPartitionId, theResourceType)
				.visitStream(theStream -> theStream.map(thePid -> thePid.id).toList());

		IDeleteExpungeSvc deleteExpungeSvc = myMdmClearHelperSvc.getDeleteExpungeSvc();
		int cleared = 0;
		for (List<IResourcePersistentId> batch : ListUtils.partition(goldenPids, DELETE_BATCH_SIZE)) {
			myMdmLinkDao.deleteLinksWithAnyReferenceToPids(batch);
			cleared += deleteExpungeSvc.deleteExpunge(batch, false, null);
		}
		return cleared;
	}

	private static MdmClearOutcome await(CompletableFuture<Integer> theClear, int theWaitSeconds) {
		try {
			return MdmClearOutcome.completed(theClear.get(theWaitSeconds, TimeUnit.SECONDS));
		} catch (TimeoutException e) {
			return MdmClearOutcome.inProgress();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InternalErrorException(
					Msg.code(3096) + "Interrupted while waiting for " + ProviderConstants.OPERATION_MDM_CLEAR, e);
		} catch (ExecutionException e) {
			if (e.getCause() instanceof BaseServerResponseException serverResponseException) {
				throw serverResponseException;
			}
			throw new InternalErrorException(
					Msg.code(3097) + ProviderConstants.OPERATION_MDM_CLEAR + " failed: "
							+ e.getCause().getMessage(),
					e.getCause());
		}
	}

	private static String toPartitionKey(RequestPartitionId theRequestPartitionId) {
		return theRequestPartitionId.isAllPartitions()
				? "ALL"
				: String.valueOf(theRequestPartitionId.getPartitionIds());
	}

	@Override
	public void destroy() {
		myExecutor.shutdown();
	}
}
