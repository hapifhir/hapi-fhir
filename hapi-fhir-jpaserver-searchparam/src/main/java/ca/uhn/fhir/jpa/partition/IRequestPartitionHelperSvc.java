/*-
 * #%L
 * HAPI FHIR JPA - Search Parameters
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
package ca.uhn.fhir.jpa.partition;

import ca.uhn.fhir.interceptor.model.ReadPartitionIdRequestDetails;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;

import java.util.Objects;
import java.util.Set;

public interface IRequestPartitionHelperSvc {

	@Nonnull
	RequestPartitionId determineReadPartitionForRequest(
			@Nullable RequestDetails theRequest, @Nonnull ReadPartitionIdRequestDetails theDetails);

	/**
	 * Determine partition to use when performing a server operation such as $bulk-import, $bulk-export, $reindex etc.
	 * @param theRequest the request details from the context of the call
	 * @param theOperationName the explicit name of the operation
	 * @return the partition id which should be used for the operation
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForServerOperation(
			@Nullable RequestDetails theRequest, @Nonnull String theOperationName) {
		ReadPartitionIdRequestDetails details = ReadPartitionIdRequestDetails.forServerOperation(theOperationName);
		return determineReadPartitionForRequest(theRequest, details);
	}

	/**
	 * Determine partition to use when performing database reads based on a resource instance.
	 * @param theRequest the request details from the context of the call
	 * @param theId the id of the resource instance
	 * @return the partition id which should be used for the database read
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForRead(
			@Nullable RequestDetails theRequest, @Nonnull IIdType theId) {
		ReadPartitionIdRequestDetails details =
				ReadPartitionIdRequestDetails.forRead(theId.getResourceType(), theId, theId.hasVersionIdPart());
		return determineReadPartitionForRequest(theRequest, details);
	}

	/**
	 * Determine partition to use when performing database reads against a certain resource type based on a resource instance.
	 * @param theRequest the request details from the context of the call
	 * @param theResourceType the resource type
	 * @param theId the id of the resource instance
	 * @return the partition id which should be used for the database read
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForRead(
			@Nullable RequestDetails theRequest, @Nonnull String theResourceType, @Nonnull IIdType theId) {
		ReadPartitionIdRequestDetails details =
				ReadPartitionIdRequestDetails.forRead(theResourceType, theId, theId.hasVersionIdPart());
		return determineReadPartitionForRequest(theRequest, details);
	}

	/**
	 * Determine partition to use when performing a database search against a certain resource type.
	 * @param theRequest the request details from the context of the call
	 * @param theResourceType the resource type
	 * @return the partition id which should be used for the database search
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForSearchType(
			@Nullable RequestDetails theRequest, @Nonnull String theResourceType) {
		ReadPartitionIdRequestDetails details =
				ReadPartitionIdRequestDetails.forSearchType(theResourceType, SearchParameterMap.newSynchronous(), null);
		return determineReadPartitionForRequest(theRequest, details);
	}

	/**
	 * Determine partition to use when performing a database search based on a resource type and other search parameters.
	 * @param theRequest the request details from the context of the call
	 * @param theResourceType the resource type
	 * @param theParams the search parameters
	 * @return the partition id which should be used for the database search
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForSearchType(
			@Nullable RequestDetails theRequest,
			@Nonnull String theResourceType,
			@Nonnull SearchParameterMap theParams) {
		ReadPartitionIdRequestDetails details =
				ReadPartitionIdRequestDetails.forSearchType(theResourceType, theParams, null);
		return determineReadPartitionForRequest(theRequest, details);
	}

	/**
	 * Determine partition to use when performing a database search based on a resource type, search parameters and a conditional target resource (if available).
	 * @param theRequest the request details from the context of the call
	 * @param theResourceType the resource type
	 * @param theParams the search parameters
	 * @param theConditionalOperationTargetOrNull the conditional target resource
	 * @return the partition id which should be used for the database search
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForSearchType(
			RequestDetails theRequest,
			String theResourceType,
			SearchParameterMap theParams,
			IBaseResource theConditionalOperationTargetOrNull) {
		SearchParameterMap searchParameterMap = theParams != null ? theParams : SearchParameterMap.newSynchronous();
		ReadPartitionIdRequestDetails details = ReadPartitionIdRequestDetails.forSearchType(
				theResourceType, searchParameterMap, theConditionalOperationTargetOrNull);
		return determineReadPartitionForRequest(theRequest, details);
	}

	RequestPartitionId determineGenericPartitionForRequest(RequestDetails theRequestDetails);

	/**
	 * Determine partition to use when performing the history operation based on a resource type and resource instance.
	 * <p>
	 * A null resource type denotes a system-level history operation. The
	 * {@link ca.uhn.fhir.interceptor.api.Pointcut#STORAGE_PARTITION_SELECTED} hook is still invoked for it,
	 * with a null {@link ca.uhn.fhir.context.RuntimeResourceDefinition}.
	 * </p>
	 * @param theRequest the request details from the context of the call
	 * @param theResourceType the resource type, or {@literal null} for a system-level history operation
	 * @param theIdType the id of the resource, or {@literal null} for a type- or system-level history operation
	 * @return the partition id which should be used for the history operation
	 */
	@Nonnull
	default RequestPartitionId determineReadPartitionForRequestForHistory(
			@Nullable RequestDetails theRequest, @Nullable String theResourceType, @Nullable IIdType theIdType) {
		ReadPartitionIdRequestDetails details = ReadPartitionIdRequestDetails.forHistory(theResourceType, theIdType);
		return determineReadPartitionForRequest(theRequest, details);
	}

	default void validateHasPartitionPermissions(
			@Nonnull RequestDetails theRequest, String theResourceType, RequestPartitionId theRequestPartitionId) {}

	/**
	 * Determine every partition the caller is permitted to read, by invoking
	 * {@link ca.uhn.fhir.interceptor.api.Pointcut#STORAGE_PARTITION_IDENTIFY_PERMITTED_READ}. This is distinct from
	 * the partition a request targets: it bounds what <code>_include</code> and <code>_revinclude</code> may return.
	 *
	 * @param theRequest the request details from the context of the call
	 * @return the permitted partitions with their IDs resolved, the default partition given by its configured ID
	 * 	(or a <code>null</code> ID when none is configured), and no partition IDs at all when nothing is permitted;
	 * 	or {@link RequestPartitionId#allPartitions()} when partitioning is disabled, the request is a system
	 * 	request, or no hook restricts it
	 */
	@Nonnull
	default RequestPartitionId determinePermittedReadPartitions(@Nullable RequestDetails theRequest) {
		return RequestPartitionId.allPartitions();
	}

	@Nonnull
	RequestPartitionId determineCreatePartitionForRequest(
			@Nullable RequestDetails theRequest, @Nonnull IBaseResource theResource, @Nonnull String theResourceType);

	/**
	 * Same as {@link #determineCreatePartitionForRequest(RequestDetails, IBaseResource, String)}, except that the
	 * partition cached in the resource's {@link Constants#RESOURCE_PARTITION_ID} user data is ignored, so the
	 * partition is always recomputed from the resource's current content. The cached value is restored afterward.
	 *
	 * @param theRequest the request details from the context of the call
	 * @param theResource the resource whose partition should be recomputed
	 * @param theResourceType the resource type
	 * @return the partition computed from the resource's current content
	 */
	@Nonnull
	default RequestPartitionId determineCreatePartitionForRequestIgnoringCachedPartition(
			@Nullable RequestDetails theRequest, @Nonnull IBaseResource theResource, @Nonnull String theResourceType) {
		Object cachedPartition = theResource.getUserData(Constants.RESOURCE_PARTITION_ID);
		try {
			theResource.setUserData(Constants.RESOURCE_PARTITION_ID, null);
			return determineCreatePartitionForRequest(theRequest, theResource, theResourceType);
		} finally {
			theResource.setUserData(Constants.RESOURCE_PARTITION_ID, cachedPartition);
		}
	}

	@Nonnull
	Set<Integer> toReadPartitions(@Nonnull RequestPartitionId theRequestPartitionId);

	boolean isResourcePartitionable(String theResourceType);

	/**
	 * <b>No interceptors should be invoked by this method. It should ONLY be used when partition ids are
	 * known, but partition names are not.</b>
	 * <br/><br/>
	 * Ensures the list of partition ids inside the given {@link RequestPartitionId} correctly map to the
	 * list of partition names. If the list of partition names is empty, this method will map the correct
	 * partition names and return a normalized {@link RequestPartitionId}.
	 * <br/><br/>
	 * @param theRequestPartitionId - An unvalidated and unnormalized {@link RequestPartitionId}.
	 * @return - A {@link RequestPartitionId} with a normalized list of partition ids and partition names.
	 */
	RequestPartitionId validateAndNormalizePartitionIds(RequestPartitionId theRequestPartitionId);

	/**
	 * <b>No interceptors should be invoked by this method. It should ONLY be used when partition names are
	 * known, but partition ids are not.</b>
	 * <br/><br/>
	 * Ensures the list of partition names inside the given {@link RequestPartitionId} correctly map to the
	 * list of partition ids. If the list of partition ids is empty, this method will map the correct
	 * partition ids and return a normalized {@link RequestPartitionId}.
	 * <br/><br/>
	 * @param theRequestPartitionId - An unvalidated and unnormalized {@link RequestPartitionId}.
	 * @return - A {@link RequestPartitionId} with a normalized list of partition ids and partition names.
	 */
	RequestPartitionId validateAndNormalizePartitionNames(RequestPartitionId theRequestPartitionId);

	/**
	 * This method returns the default partition ID. Implementers of this interface should overwrite this method to provide
	 * a default partition ID that is different than the default value of null.
	 *
	 * @return the default partition ID
	 */
	@Nullable
	default Integer getDefaultPartitionId() {
		return null;
	}

	/**
	 * Test whether <code>theRequestPartitionId</code> is only targeting the default partition where the ID of the default
	 * partition is provided by {@link #getDefaultPartitionId()}.
	 *
	 * @param theRequestPartitionId to perform the evaluation upon.
	 * @return true if the <code>theRequestPartitionId</code> is for the default partition only.
	 */
	default boolean isDefaultPartition(@Nonnull RequestPartitionId theRequestPartitionId) {
		return theRequestPartitionId.isPartition(getDefaultPartitionId());
	}

	/**
	 * Test whether <code>theRequestPartitionId</code> has one of its targeted partitions matching the default partition
	 * where the ID of the default partition is provided by {@link #getDefaultPartitionId()}.
	 *
	 * @param theRequestPartitionId to perform the evaluation upon.
	 * @return true if the <code>theRequestPartitionId</code> is targeting the default partition.
	 */
	default boolean hasDefaultPartitionId(@Nonnull RequestPartitionId theRequestPartitionId) {
		return theRequestPartitionId.hasDefaultPartitionId(getDefaultPartitionId());
	}

	/**
	 * Given a request partition (which might be "all partitions" or a selection of partitions),
	 * checks if the partition ID in a {@link JpaPid} is within the request partition's range.
	 *
	 * @param theRequestPartitionId The request partition
	 * @param thePid The PID to check for suitability in the request partition
	 */
	default boolean isPidPartitionWithinRequestPartition(
			@Nullable RequestPartitionId theRequestPartitionId, @Nonnull IResourcePersistentId<?> thePid) {
		if (theRequestPartitionId == null) {
			return true;
		}
		if (theRequestPartitionId.isAllPartitions()) {
			return true;
		}
		if (isDefaultPartition(theRequestPartitionId)) {
			return Objects.equals(thePid.getPartitionId(), getDefaultPartitionId());
		}
		return !theRequestPartitionId.hasPartitionIds()
				|| theRequestPartitionId.getPartitionIds().contains(thePid.getPartitionId());
	}
}
