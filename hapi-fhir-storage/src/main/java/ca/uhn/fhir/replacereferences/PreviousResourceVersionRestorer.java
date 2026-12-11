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
package ca.uhn.fhir.replacereferences;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.api.HookParams;
import ca.uhn.fhir.interceptor.api.IInterceptorBroadcaster;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.api.dao.IFhirSystemDao;
import ca.uhn.fhir.jpa.dao.tx.HapiTransactionService;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.merge.MergeResourceHelper;
import ca.uhn.fhir.model.primitive.IdDt;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.util.BundleBuilder;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * This is a class to restore resources to their previous versions based on the provided versioned resource references.
 * It is used in the context of undoing changes made by the $hapi.fhir.replace-references operation.
 */
public class PreviousResourceVersionRestorer {

	private static final Logger ourLog = LoggerFactory.getLogger(PreviousResourceVersionRestorer.class);

	private final HapiTransactionService myHapiTransactionService;
	private final DaoRegistry myDaoRegistry;
	private final FhirContext myFhirContext;
	private final PartitionSettings myPartitionSettings;

	public PreviousResourceVersionRestorer(
			DaoRegistry theDaoRegistry,
			HapiTransactionService theHapiTransactionService,
			PartitionSettings thePartitionSettings) {
		myDaoRegistry = theDaoRegistry;
		myHapiTransactionService = theHapiTransactionService;
		myFhirContext = theDaoRegistry.getFhirContext();
		myPartitionSettings = thePartitionSettings;
	}

	/**
	 * Given a list of versioned resource references, this method restores each resource to its previous version
	 * if the resource's current version matches the version in the reference
	 * (i.e. the resource was not updated since the reference was created).
	 *
	 * Three cases are handled:
	 * <ul>
	 *   <li><b>Tombstoned resource</b> (ResourceGoneException): the exception carries the tombstone version.
	 *       If it matches the reference version, the resource is undeleted by restoring to version - 1.</li>
	 *   <li><b>Version-1 resource</b>: the resource was created new by the operation. It is deleted to undo.</li>
	 *   <li><b>Existing resource at version N &gt; 1</b>: normal case — restore to version N - 1.</li>
	 * </ul>
	 *
	 * This method is transactional and will attempt to restore all resources in a single transaction.
	 *
	 * Note that restoring updates a resource using its previous version's content,
	 * so it will actually cause a new version to be created (i.e. it does not rewrite the history).
	 * @param theReferences a list of versioned resource references to restore
	 * @param theRequestDetails the request details for the operation
	 *
	 * @throws IllegalArgumentException if a given reference is versionless
	 * @throws ResourceVersionConflictException if the current version of the resource does not match the version specified in the reference.
	 */
	public void restoreToPreviousVersionsInTrx(List<Reference> theReferences, RequestDetails theRequestDetails) {
		if (!myPartitionSettings.isAllPartitionSearchSupported()) {
			throw new IllegalStateException(Msg.code(3010)
					+ "Cannot restore resources to their previous versions without an explicit partition because"
					+ " all-partition search is not supported on this server; the partition the resources live on must"
					+ " be supplied.");
		}
		myHapiTransactionService
				.withRequest(theRequestDetails)
				.withRequestPartitionId(RequestPartitionId.allPartitions())
				.execute(() -> restoreToPreviousVersions(theReferences, theRequestDetails, null));
	}

	public void restoreToPreviousVersionsInTrx(
			List<Reference> theReferences, RequestPartitionId thePartitionId, RequestDetails theRequestDetails) {
		myHapiTransactionService
				.withRequest(theRequestDetails)
				.withRequestPartitionId(thePartitionId)
				.execute(() -> restoreToPreviousVersions(theReferences, theRequestDetails, thePartitionId));
	}

	private void restoreToPreviousVersions(
			List<Reference> theReferences,
			RequestDetails theRequestDetails,
			@Nullable RequestPartitionId thePartition) {
		if (theReferences.isEmpty()) {
			ourLog.info("No resource references provided to restore; nothing to do.");
			return;
		}

		validateReferencesToRestore(theReferences);

		BundleBuilder updateBundleBuilder = new BundleBuilder(myFhirContext);

		List<IIdType> idsToDelete = new ArrayList<>();

		for (Reference reference : theReferences) {
			String referenceStr = reference.getReference();
			IIdType referenceId = new IdDt(referenceStr);

			if (!referenceId.hasVersionIdPart()) {
				throw new IllegalArgumentException(
						Msg.code(2730) + "Reference does not have a version: " + referenceStr);
			}
			long referenceVersion = referenceId.getVersionIdPartAsLong();

			// Read the current resource
			IFhirResourceDao<IBaseResource> dao = myDaoRegistry.getResourceDao(referenceId.getResourceType());

			IBaseResource currentResource = null;
			try {
				currentResource =
						readResource(dao, referenceId.toUnqualifiedVersionless(), theRequestDetails, thePartition);
			} catch (ResourceGoneException e) {
				IIdType deletedId = e.getResourceId();
				if (deletedId == null || !deletedId.hasVersionIdPart()) {
					throw e;
				}
				long currentVersion = deletedId.getVersionIdPartAsLong();
				// Resource was deleted after the operation modified it — cannot safely undo.
				if (currentVersion != referenceVersion) {
					String msg = String.format(
							"The resource '%s' cannot be restored because it was deleted after the operation"
									+ " modified it (current version: %s, expected version: %s).",
							referenceStr, currentVersion, referenceVersion);
					throw new ResourceGoneException(Msg.code(2751) + msg);
				}
				// Version matches → resource is tombstoned at the expected version, proceed to undelete
			}

			// If resource exists, check its current version matches the expected version.
			// If not, the resource was updated since the reference was created, so the operation should fail.
			if (currentResource != null) {
				long currentVersion = currentResource.getIdElement().getVersionIdPartAsLong();
				if (currentVersion != referenceVersion) {
					String msg = String.format(
							"The resource cannot be restored because the current version of resource %s (%s) does not match the expected version (%s)",
							referenceStr, currentVersion, referenceVersion);
					throw new ResourceVersionConflictException(Msg.code(2732) + msg);
				}

				if (referenceVersion == 1) {
					// Resource was created new by the operation (v1) — collect for bundle delete
					idsToDelete.add(referenceId.toUnqualifiedVersionless());
					continue;
				}
			}

			// Restore previous version (version - 1)
			long previousVersion = referenceVersion - 1;
			if (previousVersion < 1) {
				throw new IllegalArgumentException(Msg.code(2731)
						+ "Resource cannot be restored to a previous as the provided version is 1: " + referenceStr);
			}

			IIdType previousId = referenceId.withVersion(Long.toString(previousVersion));
			IBaseResource previousResource = readResource(dao, previousId, theRequestDetails, thePartition);
			previousResource.setId(previousResource.getIdElement().toUnqualifiedVersionless());
			// Update the resource to the previous version's content
			updateBundleBuilder.addTransactionUpdateEntry(previousResource);
		}

		if (!updateBundleBuilder.getBundle().isEmpty()) {
			myDaoRegistry.getSystemDao().transactionNested(theRequestDetails, updateBundleBuilder.getBundle());
		}

		deleteResources(idsToDelete, thePartition, theRequestDetails);
	}

	/**
	 * Checks that the given references can be restored, without reading or changing anything.
	 *
	 * @param theReferences the references to restore
	 * @throws InvalidRequestException if a reference has a base URL
	 */
	public void validateReferencesToRestore(List<Reference> theReferences) {
		for (Reference reference : theReferences) {
			// only local references can be restored; a base URL points to a resource on another server
			if (new IdDt(reference.getReference()).hasBaseUrl()) {
				throw new InvalidRequestException(
						Msg.code(3104) + "Reference to restore must not have a base URL: " + reference.getReference());
			}
		}
	}

	/**
	 * Checks that the caller may delete the resources that the restore would delete. Changes nothing.
	 *
	 * <p>The restore deletes resources that are still at version 1, and it does so as a system request, so the
	 * caller's authorization interceptor never sees those deletes. This method calls
	 * {@link Pointcut#STORAGE_PRESTORAGE_RESOURCE_DELETED} for each such resource with the caller's request.
	 *
	 * <p>Only the interceptors of the caller's request are called. The delete itself calls the ones registered
	 * with the storage module.
	 *
	 * @param theReferences     the references to restore
	 * @param thePartition      the partition the referenced resources are in
	 * @param theRequestDetails the caller's request
	 * @throws BaseServerResponseException if an interceptor refuses a delete
	 */
	public void validateCallerMayDeleteResourcesToRestore(
			@Nonnull List<Reference> theReferences,
			@Nonnull RequestPartitionId thePartition,
			@Nonnull RequestDetails theRequestDetails) {
		IInterceptorBroadcaster broadcaster = theRequestDetails.getInterceptorBroadcaster();
		if (broadcaster == null || !broadcaster.hasHooks(Pointcut.STORAGE_PRESTORAGE_RESOURCE_DELETED)) {
			return;
		}
		myHapiTransactionService
				.withRequest(theRequestDetails)
				.withRequestPartitionId(thePartition)
				.execute(() -> {
					for (Reference reference : theReferences) {
						findResourceThatRestoringWouldDelete(reference, thePartition)
								.ifPresent(resource -> callPreDeleteHooks(broadcaster, resource, theRequestDetails));
					}
				});
	}

	/**
	 * Restoring deletes the referenced resource only if both the reference and the resource are at version 1. Any
	 * other case is left to the restore, which reports the problems it finds.
	 */
	private Optional<IBaseResource> findResourceThatRestoringWouldDelete(
			Reference theReference, RequestPartitionId thePartition) {
		IIdType referenceId = new IdDt(theReference.getReference());
		if (!referenceId.hasVersionIdPart() || !"1".equals(referenceId.getVersionIdPart())) {
			return Optional.empty();
		}
		IFhirResourceDao<IBaseResource> dao = myDaoRegistry.getResourceDao(referenceId.getResourceType());
		IBaseResource currentResource;
		try {
			currentResource = readInPartition(dao, referenceId.toUnqualifiedVersionless(), thePartition);
		} catch (ResourceNotFoundException | ResourceGoneException e) {
			return Optional.empty();
		}
		if (!"1".equals(currentResource.getIdElement().getVersionIdPart())) {
			return Optional.empty();
		}
		return Optional.of(currentResource);
	}

	private void callPreDeleteHooks(
			IInterceptorBroadcaster theBroadcaster, IBaseResource theResource, RequestDetails theRequestDetails) {
		HookParams params = new HookParams()
				.add(IBaseResource.class, theResource)
				.add(RequestDetails.class, theRequestDetails)
				.addIfMatchesType(ServletRequestDetails.class, theRequestDetails)
				.add(TransactionDetails.class, new TransactionDetails());
		theBroadcaster.callHooks(Pointcut.STORAGE_PRESTORAGE_RESOURCE_DELETED, params);
	}

	private IBaseResource readResource(
			IFhirResourceDao<IBaseResource> theDao,
			IIdType theId,
			RequestDetails theRequestDetails,
			@Nullable RequestPartitionId thePartition) {
		if (thePartition != null) {
			return readInPartition(theDao, theId, thePartition);
		}
		return readAcrossPartitions(theDao, theId, theRequestDetails);
	}

	private IBaseResource readInPartition(
			IFhirResourceDao<IBaseResource> theDao, IIdType theId, RequestPartitionId thePartition) {
		SystemRequestDetails requestDetailsForPartition = SystemRequestDetails.forRequestPartitionId(thePartition);
		return theDao.read(theId, requestDetailsForPartition);
	}

	private IBaseResource readAcrossPartitions(
			IFhirResourceDao<IBaseResource> theDao, IIdType theId, RequestDetails theRequestDetails) {
		return myHapiTransactionService
				.withRequest(theRequestDetails)
				.withRequestPartitionId(RequestPartitionId.allPartitions())
				.read(partition -> theDao.read(theId, theRequestDetails));
	}

	private void deleteResources(
			List<IIdType> theIdsToDelete, @Nullable RequestPartitionId thePartition, RequestDetails theRequestDetails) {
		if (theIdsToDelete.isEmpty()) {
			return;
		}
		if (thePartition != null) {
			MergeResourceHelper.deleteResourcesInPartitionTransaction(
					theIdsToDelete, thePartition, myDaoRegistry, myHapiTransactionService);
		} else {
			deleteResourcesInNestedTransaction(theIdsToDelete, theRequestDetails);
		}
	}

	private void deleteResourcesInNestedTransaction(List<IIdType> theIds, RequestDetails theRequestDetails) {
		@SuppressWarnings("unchecked")
		IFhirSystemDao<Object, Object> systemDao = (IFhirSystemDao<Object, Object>) myDaoRegistry.getSystemDao();
		BundleBuilder deleteBuilder = new BundleBuilder(systemDao.getContext());
		for (IIdType id : theIds) {
			deleteBuilder.addTransactionDeleteEntry(id);
		}
		systemDao.transactionNested(theRequestDetails, deleteBuilder.getBundle());
	}
}
