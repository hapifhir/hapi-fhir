/*-
 * #%L
 * HAPI FHIR Storage api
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
package ca.uhn.fhir.jpa.dao.expunge;

import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.model.ExpungeOptions;
import ca.uhn.fhir.jpa.api.model.ExpungeOutcome;
import ca.uhn.fhir.jpa.dao.tx.HapiTransactionService;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;
import ca.uhn.fhir.rest.api.server.storage.IResourceVersionPersistentId;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@Scope("prototype")
public class ExpungeOperation<T extends IResourcePersistentId<?>, V extends IResourceVersionPersistentId>
		implements Callable<ExpungeOutcome> {
	private static final Logger ourLog = LoggerFactory.getLogger(ExpungeOperation.class);
	public static final String PROCESS_NAME = "Expunging";
	public static final String THREAD_PREFIX = "expunge";

	@Autowired
	private IResourceExpungeService<T, V> myResourceExpungeService;

	@Autowired
	private JpaStorageSettings myStorageSettings;

	@Autowired
	private IRequestPartitionHelperSvc myRequestPartitionHelperSvc;

	private final String myResourceName;
	private final T myResourceId;
	private final ExpungeOptions myExpungeOptions;
	private final RequestDetails myRequestDetails;
	private final AtomicInteger myRemainingCount;
	private final RequestPartitionId myRequestPartitionId;

	@Autowired
	private HapiTransactionService myTxService;

	public ExpungeOperation(
			String theResourceName,
			T theResourceId,
			ExpungeOptions theExpungeOptions,
			RequestDetails theRequestDetails) {
		myResourceName = theResourceName;
		myResourceId = theResourceId;
		myExpungeOptions = theExpungeOptions;
		myRequestDetails = theRequestDetails;
		myRemainingCount = new AtomicInteger(myExpungeOptions.getLimit());
		myRequestPartitionId = Optional.ofNullable(myResourceId)
				.map(IResourcePersistentId::getPartitionId)
				.map(RequestPartitionId::fromPartitionId)
				.orElse(null);
	}

	@Override
	public ExpungeOutcome call() {
		RequestPartitionId expungePartitionId = determineExpungePartitionId();

		if (myExpungeOptions.isExpungeDeletedResources()
				&& (myResourceId == null || myResourceId.getVersion() == null)) {
			expungeDeletedResources(expungePartitionId);
			if (expungeLimitReached()) {
				return expungeOutcome();
			}
		}

		if (myExpungeOptions.isExpungeOldVersions()) {
			expungeOldVersions(expungePartitionId);
			if (expungeLimitReached()) {
				return expungeOutcome();
			}
		}

		return expungeOutcome();
	}

	/**
	 * Returns the partition to expunge: the resource's partition for an instance-level expunge,
	 * otherwise the partition resolved from the request. It is resolved once per call, so the queries
	 * that find the rows and the transactions they run in use the same partition.
	 *
	 * @return the partition, or {@code null} if there is no request to resolve it from, in which case
	 *         rows are found across all partitions
	 */
	@Nullable
	private RequestPartitionId determineExpungePartitionId() {
		if (myRequestPartitionId != null) {
			return myRequestPartitionId;
		}
		if (myRequestPartitionHelperSvc != null && myRequestDetails != null) {
			return myRequestPartitionHelperSvc.determineGenericPartitionForRequest(myRequestDetails);
		}
		return null;
	}

	private void expungeDeletedResources(@Nullable RequestPartitionId theExpungePartitionId) {
		List<T> resourceIds = findHistoricalVersionsOfDeletedResources(theExpungePartitionId);

		deleteHistoricalVersions(resourceIds, theExpungePartitionId);
		if (expungeLimitReached()) {
			return;
		}

		deleteCurrentVersionsOfDeletedResources(resourceIds, theExpungePartitionId);
	}

	private List<T> findHistoricalVersionsOfDeletedResources(@Nullable RequestPartitionId theExpungePartitionId) {
		List<T> retVal = getPartitionAwareSupplier(theExpungePartitionId)
				.supplyInPartitionedContext(() -> myResourceExpungeService.findHistoricalVersionsOfDeletedResources(
						myResourceName, myResourceId, theExpungePartitionId, myRemainingCount.get()));

		ourLog.debug("Found {} historical versions", retVal.size());
		return retVal;
	}

	private boolean expungeLimitReached() {
		boolean expungeLimitReached = myRemainingCount.get() <= 0;
		if (expungeLimitReached) {
			ourLog.debug("Expunge limit has been hit - Stopping operation");
		}
		return expungeLimitReached;
	}

	private void expungeOldVersions(@Nullable RequestPartitionId theExpungePartitionId) {
		List<V> historicalIds = getPartitionAwareSupplier(theExpungePartitionId)
				.supplyInPartitionedContext(() -> myResourceExpungeService.findHistoricalVersionsOfNonDeletedResources(
						myResourceName, myResourceId, theExpungePartitionId, myRemainingCount.get()));

		getPartitionRunner(theExpungePartitionId)
				.runInPartitionedThreads(
						historicalIds,
						partition -> myResourceExpungeService.expungeHistoricalVersions(
								myRequestDetails, partition, myRemainingCount));
	}

	private PartitionAwareSupplier getPartitionAwareSupplier(@Nullable RequestPartitionId theExpungePartitionId) {
		return new PartitionAwareSupplier(
				myTxService, myRequestPartitionHelperSvc, myRequestDetails, theExpungePartitionId);
	}

	private PartitionRunner getPartitionRunner(@Nullable RequestPartitionId theExpungePartitionId) {
		return new PartitionRunner(
				PROCESS_NAME,
				THREAD_PREFIX,
				myStorageSettings.getExpungeBatchSize(),
				myStorageSettings.getExpungeThreadCount(),
				myTxService,
				myRequestPartitionHelperSvc,
				myRequestDetails,
				theExpungePartitionId);
	}

	private void deleteCurrentVersionsOfDeletedResources(
			List<T> theResourceIds, @Nullable RequestPartitionId theExpungePartitionId) {
		getPartitionRunner(theExpungePartitionId)
				.runInPartitionedThreads(
						theResourceIds,
						partition -> myResourceExpungeService.expungeCurrentVersionOfResources(
								myRequestDetails, partition, myRemainingCount));
	}

	private void deleteHistoricalVersions(List<T> theResourceIds, @Nullable RequestPartitionId theExpungePartitionId) {
		getPartitionRunner(theExpungePartitionId)
				.runInPartitionedThreads(
						theResourceIds,
						partition -> myResourceExpungeService.expungeHistoricalVersionsOfIds(
								myRequestDetails, partition, myRemainingCount));
	}

	private ExpungeOutcome expungeOutcome() {
		return new ExpungeOutcome().setDeletedCount(myExpungeOptions.getLimit() - myRemainingCount.get());
	}

	@VisibleForTesting
	public void setHapiTransactionServiceForTesting(HapiTransactionService theHapiTransactionService) {
		myTxService = theHapiTransactionService;
	}

	@VisibleForTesting
	public void setStorageSettingsForTesting(JpaStorageSettings theStorageSettings) {
		myStorageSettings = theStorageSettings;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	@VisibleForTesting
	public void setExpungeDaoServiceForTesting(IResourceExpungeService theIResourceExpungeService) {
		myResourceExpungeService = theIResourceExpungeService;
	}

	@VisibleForTesting
	public void setRequestPartitionHelperSvcForTesting(IRequestPartitionHelperSvc theRequestPartitionHelperSvc) {
		myRequestPartitionHelperSvc = theRequestPartitionHelperSvc;
	}
}
