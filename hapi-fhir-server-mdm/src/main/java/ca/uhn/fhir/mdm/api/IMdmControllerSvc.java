/*-
 * #%L
 * HAPI FHIR - Master Data Management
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
package ca.uhn.fhir.mdm.api;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.mdm.api.paging.MdmPageRequest;
import ca.uhn.fhir.mdm.api.params.MdmHistorySearchParameters;
import ca.uhn.fhir.mdm.api.params.MdmQuerySearchParameters;
import ca.uhn.fhir.mdm.model.MdmClearOutcome;
import ca.uhn.fhir.mdm.model.MdmCreateOrUpdateParams;
import ca.uhn.fhir.mdm.model.MdmMergeGoldenResourcesParams;
import ca.uhn.fhir.mdm.model.MdmTransactionContext;
import ca.uhn.fhir.mdm.model.MdmUnduplicateGoldenResourceParams;
import ca.uhn.fhir.mdm.model.mdmevents.MdmLinkJson;
import ca.uhn.fhir.mdm.model.mdmevents.MdmLinkWithRevisionJson;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import jakarta.annotation.Nullable;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseParameters;
import org.hl7.fhir.instance.model.api.IPrimitiveType;
import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.util.List;

public interface IMdmControllerSvc {
	@Deprecated
	Page<MdmLinkJson> queryLinks(
			@Nullable String theGoldenResourceId,
			@Nullable String theSourceResourceId,
			@Nullable String theMatchResult,
			@Nullable String theLinkSource,
			MdmTransactionContext theMdmTransactionContext,
			MdmPageRequest thePageRequest);

	@Deprecated
	Page<MdmLinkJson> queryLinks(
			@Nullable String theGoldenResourceId,
			@Nullable String theSourceResourceId,
			@Nullable String theMatchResult,
			@Nullable String theLinkSource,
			MdmTransactionContext theMdmTransactionContext,
			MdmPageRequest thePageRequest,
			RequestDetails theRequestDetails);

	Page<MdmLinkJson> queryLinks(
			MdmQuerySearchParameters theMdmQuerySearchParameters,
			MdmTransactionContext theMdmTransactionContext,
			RequestDetails theRequestDetails);

	@Deprecated
	Page<MdmLinkJson> queryLinksFromPartitionList(
			@Nullable String theGoldenResourceId,
			@Nullable String theSourceResourceId,
			@Nullable String theMatchResult,
			@Nullable String theLinkSource,
			MdmTransactionContext theMdmTransactionContext,
			MdmPageRequest thePageRequest,
			List<Integer> thePartitionIds);

	Page<MdmLinkJson> queryLinksFromPartitionList(
			MdmQuerySearchParameters theMdmQuerySearchParameters, MdmTransactionContext theMdmTransactionContext);

	List<MdmLinkWithRevisionJson> queryLinkHistory(
			MdmHistorySearchParameters theMdmHistorySearchParameters, RequestDetails theRequestDetails);

	Page<MdmLinkJson> getDuplicateGoldenResources(
			MdmTransactionContext theMdmTransactionContext, MdmPageRequest thePageRequest);

	Page<MdmLinkJson> getDuplicateGoldenResources(
			MdmTransactionContext theMdmTransactionContext,
			MdmPageRequest thePageRequest,
			RequestDetails theRequestDetails,
			String theRequestResourceType);

	@Deprecated(forRemoval = true, since = "6.8.0")
	void notDuplicateGoldenResource(
			String theGoldenResourceId,
			String theTargetGoldenResourceId,
			MdmTransactionContext theMdmTransactionContext);

	default void unduplicateGoldenResource(MdmUnduplicateGoldenResourceParams theParams) {
		notDuplicateGoldenResource(
				theParams.getGoldenResourceId(), theParams.getTargetGoldenResourceId(), theParams.getMdmContext());
	}

	@Deprecated(forRemoval = true, since = "6.8.0")
	IAnyResource mergeGoldenResources(
			String theFromGoldenResourceId,
			String theToGoldenResourceId,
			IAnyResource theManuallyMergedGoldenResource,
			MdmTransactionContext theMdmTransactionContext);

	default IAnyResource mergeGoldenResources(MdmMergeGoldenResourcesParams theParams) {
		return mergeGoldenResources(
				theParams.getFromGoldenResourceId(),
				theParams.getToGoldenResourceId(),
				theParams.getManuallyMergedResource(),
				theParams.getMdmTransactionContext());
	}

	@Deprecated(forRemoval = true, since = "6.8.0")
	IAnyResource updateLink(
			String theGoldenResourceId,
			String theSourceResourceId,
			String theMatchResult,
			MdmTransactionContext theMdmTransactionContext);

	default IAnyResource updateLink(MdmCreateOrUpdateParams theParams) {
		String matchResult = theParams.getMatchResult() == null
				? null
				: theParams.getMatchResult().name();
		return updateLink(
				theParams.getGoldenResourceId(), theParams.getResourceId(), matchResult, theParams.getMdmContext());
	}

	@Deprecated(forRemoval = true, since = "6.8.0")
	IAnyResource createLink(
			String theGoldenResourceId,
			String theSourceResourceId,
			@Nullable String theMatchResult,
			MdmTransactionContext theMdmTransactionContext);

	default IAnyResource createLink(MdmCreateOrUpdateParams theParams) {
		String matchResult = theParams.getMatchResult() == null
				? null
				: theParams.getMatchResult().name();
		return createLink(
				theParams.getGoldenResourceId(), theParams.getResourceId(), matchResult, theParams.getMdmContext());
	}

	IBaseParameters submitMdmClearJob(
			List<String> theResourceNames,
			IPrimitiveType<BigDecimal> theBatchSize,
			ServletRequestDetails theRequestDetails);

	/**
	 * Clears the MDM links and golden resources of the request's partition without a batch job, waiting at most
	 * {@code theWaitSeconds} for the clear to finish. A clear that does not finish in time continues in the
	 * background. While a clear of a partition runs, another request for that partition joins it instead of
	 * starting a second one.
	 *
	 * @param theResourceNames the MDM resource types to clear
	 * @param theBatchSize     how many golden resources to delete per transaction, or <code>null</code> for 500.
	 *                         Ignored when the request joins a running clear.
	 * @param theWaitSeconds   how long to wait for the clear, capped at 300 seconds
	 * @param theRequestDetails the request, from which the partition is resolved
	 * @return {@link MdmClearOutcome.Status#COMPLETED} with the number of golden resources cleared, or
	 * {@link MdmClearOutcome.Status#IN_PROGRESS} if the clear did not finish in time
	 * @throws ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException if the partition holds more MDM
	 * links than {@link IMdmSettings#getSyncMdmClearMaxLinkCount()}
	 */
	default MdmClearOutcome clearMdmLinksSynchronously(
			List<String> theResourceNames,
			@Nullable Integer theBatchSize,
			int theWaitSeconds,
			RequestDetails theRequestDetails) {
		throw new UnsupportedOperationException(Msg.code(3085) + "Synchronous $mdm-clear is not supported");
	}

	IBaseParameters submitMdmSubmitJob(
			List<String> theUrls, IPrimitiveType<BigDecimal> theBatchSize, ServletRequestDetails theRequestDetails);
}
