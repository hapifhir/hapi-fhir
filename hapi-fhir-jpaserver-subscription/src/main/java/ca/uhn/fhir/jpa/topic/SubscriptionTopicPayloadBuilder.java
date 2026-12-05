/*-
 * #%L
 * HAPI FHIR Subscription Server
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
package ca.uhn.fhir.jpa.topic;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.searchparam.MatchUrlService;
import ca.uhn.fhir.jpa.searchparam.ResourceSearch;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.subscription.match.registry.ActiveSubscription;
import ca.uhn.fhir.jpa.subscription.model.CanonicalSubscription;
import ca.uhn.fhir.jpa.topic.status.INotificationStatusBuilder;
import ca.uhn.fhir.jpa.topic.status.R4BNotificationStatusBuilder;
import ca.uhn.fhir.jpa.topic.status.R4NotificationStatusBuilder;
import ca.uhn.fhir.jpa.topic.status.R5NotificationStatusBuilder;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.param.ParameterUtil;
import ca.uhn.fhir.util.BundleBuilder;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.ObjectUtils;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.StringType;
import org.hl7.fhir.r5.model.SubscriptionTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static ca.uhn.fhir.rest.api.Constants.PARAM_ID;
import static ca.uhn.fhir.rest.api.Constants.PARAM_INCLUDE;
import static ca.uhn.fhir.rest.api.Constants.PARAM_REVINCLUDE;
import static org.hl7.fhir.r5.model.Subscription.SubscriptionPayloadContent.FULLRESOURCE;

public class SubscriptionTopicPayloadBuilder {
	private static final Logger ourLog = LoggerFactory.getLogger(SubscriptionTopicPayloadBuilder.class);
	private static final int MAX_INCLUDES = 1000;
	private final FhirContext myFhirContext;
	private final FhirVersionEnum myFhirVersion;
	private final INotificationStatusBuilder<? extends IBaseResource> myNotificationStatusBuilder;

	private final DaoRegistry myDaoRegistry;

	private final SubscriptionTopicRegistry mySubscriptionTopicRegistry;

	private final MatchUrlService myMatchUrlService;

	public SubscriptionTopicPayloadBuilder(
			FhirContext theFhirContext,
			DaoRegistry theDaoRegistry,
			SubscriptionTopicRegistry theSubscriptionTopicRegistry,
			MatchUrlService theMatchUrlService) {
		myFhirContext = theFhirContext;
		myDaoRegistry = theDaoRegistry;
		mySubscriptionTopicRegistry = theSubscriptionTopicRegistry;
		myMatchUrlService = theMatchUrlService;
		myFhirVersion = myFhirContext.getVersion().getVersion();

		switch (myFhirVersion) {
			case R4:
				myNotificationStatusBuilder = new R4NotificationStatusBuilder(myFhirContext);
				break;
			case R4B:
				myNotificationStatusBuilder = new R4BNotificationStatusBuilder(myFhirContext);
				break;
			case R5:
				myNotificationStatusBuilder = new R5NotificationStatusBuilder(myFhirContext);
				break;
			default:
				throw unsupportedFhirVersionException();
		}
	}

	public IBaseBundle buildPayload(
			List<IBaseResource> theResources,
			ActiveSubscription theActiveSubscription,
			String theTopicUrl,
			RestOperationTypeEnum theRestOperationType) {
		return buildPayload(theResources, theActiveSubscription, theTopicUrl, theRestOperationType, null);
	}

	/**
	 * @param theResourcePartition The partition the triggering resources are stored in, if known. Notification shape
	 *                             includes are loaded from it.
	 */
	public IBaseBundle buildPayload(
			List<IBaseResource> theResources,
			ActiveSubscription theActiveSubscription,
			String theTopicUrl,
			RestOperationTypeEnum theRestOperationType,
			@Nullable RequestPartitionId theResourcePartition) {
		BundleBuilder bundleBuilder = new BundleBuilder(myFhirContext);

		IBaseResource notificationStatus =
				myNotificationStatusBuilder.buildNotificationStatus(theResources, theActiveSubscription, theTopicUrl);
		bundleBuilder.addCollectionEntry(notificationStatus);

		addResources(theResources, theActiveSubscription.getSubscription(), theRestOperationType, bundleBuilder);

		// Handle notification shape includes and revIncludes
		Set<IBaseResource> notificationShapeResources = getNotificationShapeResources(
				theResources, theTopicUrl, theActiveSubscription.getSubscription(), theResourcePartition);
		for (IBaseResource resource : notificationShapeResources) {
			bundleBuilder.addCollectionEntry(resource);
		}

		// Note we need to set the bundle type after we add the resources since adding the resources automatically sets
		// the bundle type
		setBundleType(bundleBuilder);
		IBaseBundle retval = bundleBuilder.getBundle();
		if (ourLog.isDebugEnabled()) {
			String bundle = myFhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(retval);
			ourLog.debug("Bundle: {}", bundle);
		}
		return retval;
	}

	private Set<IBaseResource> getNotificationShapeResources(
			List<IBaseResource> theResources,
			String theTopicUrl,
			CanonicalSubscription theSubscription,
			@Nullable RequestPartitionId theResourcePartition) {

		Set<IBaseResource> resultResources = new HashSet<>();

		if (theResources.isEmpty() || mySubscriptionTopicRegistry == null) {
			return Set.of();
		}

		// Get the topic from the registry
		Optional<SubscriptionTopic> oTopic = mySubscriptionTopicRegistry.findSubscriptionTopicByUrl(theTopicUrl);
		if (oTopic.isEmpty()) {
			ourLog.warn("No subscription topic found for URL: {}", theTopicUrl);
			return Set.of();
		}
		SubscriptionTopic topic = oTopic.get();

		// Process each notification shape
		for (SubscriptionTopic.SubscriptionTopicNotificationShapeComponent shape : topic.getNotificationShape()) {
			String resourceType = shape.getResource();

			if (resourceType == null) {
				ourLog.warn(
						"Notification Shape on SubscriptionTopic/{} (with url {}) is missing mandatory resource.",
						topic.getId(),
						topic.getUrl());
				continue;
			}

			// If the resourceType doesn't match any of our resources, skip it
			List<IBaseResource> resourcesOfThisType = theResources.stream()
					.filter(r -> myFhirContext.getResourceType(r).equals(resourceType))
					.collect(Collectors.toList());

			if (resourcesOfThisType.isEmpty()) {
				continue;
			}

			List<StringType> include = shape.getInclude();
			List<StringType> revInclude = shape.getRevInclude();

			Set<IBaseResource> includedResources = getIncludedResources(
					resourceType, resourcesOfThisType, include, revInclude, theSubscription, theResourcePartition);
			resultResources.addAll(includedResources);
		}

		return resultResources;
	}

	private Set<IBaseResource> getIncludedResources(
			String theResourceType,
			List<IBaseResource> theResourcesOfThisType,
			List<StringType> theIncludes,
			List<StringType> theRevIncludes,
			CanonicalSubscription theSubscription,
			@Nullable RequestPartitionId theResourcePartition) {
		Set<IBaseResource> resultResources = new HashSet<>();
		IFhirResourceDao<?> dao = myDaoRegistry.getResourceDao(theResourceType);

		for (IBaseResource resource : theResourcesOfThisType) {
			StringBuilder query = new StringBuilder(theResourceType + "?" + PARAM_ID + "="
					+ resource.getIdElement().getIdPart());
			for (StringType include : theIncludes) {
				query.append("&" + PARAM_INCLUDE + "=").append(ParameterUtil.escapeAndUrlEncode(include.getValue()));
			}
			for (StringType revInclude : theRevIncludes) {
				query.append("&" + PARAM_REVINCLUDE + "=")
						.append(ParameterUtil.escapeAndUrlEncode(revInclude.getValue()));
			}
			ResourceSearch resourceSearch =
					myMatchUrlService.getResourceSearchWithIncludesAndRevIncludes(query.toString());
			SearchParameterMap map = resourceSearch.getSearchParameterMap();
			map.setLoadSynchronousUpTo(MAX_INCLUDES);
			SystemRequestDetails systemRequestDetails =
					buildIncludeRequestDetails(theSubscription, resource, theResourcePartition);
			IBundleProvider result = dao.search(map, systemRequestDetails);

			Integer size = result.size();
			if (size != null && size >= MAX_INCLUDES) {
				ourLog.warn(
						"More than {} include/revincluded resources found. Number of include/revincluded resources limited to {}",
						MAX_INCLUDES,
						MAX_INCLUDES);
			}
			result.getAllResources().stream()
					.filter(r -> !r.getIdElement()
							.toUnqualifiedVersionless()
							.equals(resource.getIdElement().toUnqualifiedVersionless()))
					.forEach(resultResources::add);
		}

		return resultResources;
	}

	/**
	 * The include search matches the triggering resource in the partition it is stored in. A subscription that is not
	 * cross-partition only fires for resources in its own partition, so it always reads that partition. A
	 * cross-partition subscription reads the partition the resource was dispatched from or, when the caller gave none,
	 * the partition recorded on the resource; when neither is known it searches every partition. As a system request
	 * it is not limited by {@link ca.uhn.fhir.interceptor.api.Pointcut#STORAGE_PARTITION_IDENTIFY_PERMITTED_READ}.
	 */
	@Nonnull
	static SystemRequestDetails buildIncludeRequestDetails(
			CanonicalSubscription theSubscription,
			IBaseResource theResource,
			@Nullable RequestPartitionId theDispatchPartition) {
		SystemRequestDetails systemRequestDetails = new SystemRequestDetails();
		if (!theSubscription.isCrossPartitionEnabled()) {
			systemRequestDetails.setRequestPartitionId(
					RequestPartitionId.fromPartitionId(theSubscription.getRequestPartitionId()));
			return systemRequestDetails;
		}
		RequestPartitionId resourcePartition = theDispatchPartition != null
				? theDispatchPartition
				: (RequestPartitionId) theResource.getUserData(Constants.RESOURCE_PARTITION_ID);
		if (resourcePartition == null || resourcePartition.isAllPartitions()) {
			systemRequestDetails.setRequestPartitionId(RequestPartitionId.allPartitions());
		} else {
			systemRequestDetails.setRequestPartitionId(resourcePartition);
		}
		return systemRequestDetails;
	}

	private void addResources(
			List<IBaseResource> theResources,
			CanonicalSubscription theCanonicalSubscription,
			RestOperationTypeEnum theRestOperationType,
			BundleBuilder theBundleBuilder) {

		org.hl7.fhir.r5.model.Subscription.SubscriptionPayloadContent content =
				ObjectUtils.defaultIfNull(theCanonicalSubscription.getContent(), FULLRESOURCE);

		switch (content) {
			case IDONLY:
				addIdOnly(theBundleBuilder, theResources, theRestOperationType);
				break;
			case FULLRESOURCE:
				addFullResources(theBundleBuilder, theResources, theRestOperationType);
				break;
			case EMPTY:
			default:
				// skip adding resource to the Bundle
				break;
		}
	}

	private void addIdOnly(
			BundleBuilder bundleBuilder, List<IBaseResource> theResources, RestOperationTypeEnum theRestOperationType) {
		for (IBaseResource resource : theResources) {
			switch (theRestOperationType) {
				case CREATE:
					bundleBuilder.addTransactionCreateEntryIdOnly(resource);
					break;
				case UPDATE:
					bundleBuilder.addTransactionUpdateIdOnlyEntry(resource);
					break;
				case DELETE:
					bundleBuilder.addTransactionDeleteEntry(resource);
					break;
				default:
					break;
			}
		}
	}

	private void addFullResources(
			BundleBuilder bundleBuilder, List<IBaseResource> theResources, RestOperationTypeEnum theRestOperationType) {
		for (IBaseResource resource : theResources) {
			switch (theRestOperationType) {
				case CREATE:
					bundleBuilder.addTransactionCreateEntry(resource);
					break;
				case UPDATE:
					bundleBuilder.addTransactionUpdateEntry(resource);
					break;
				case DELETE:
					bundleBuilder.addTransactionDeleteEntry(resource);
					break;
				default:
					break;
			}
		}
	}

	private void setBundleType(BundleBuilder bundleBuilder) {
		switch (myFhirVersion) {
			case R4:
			case R4B:
				bundleBuilder.setType(Bundle.BundleType.HISTORY.toCode());
				break;
			case R5:
				bundleBuilder.setType(Bundle.BundleType.SUBSCRIPTIONNOTIFICATION.toCode());
				break;
			default:
				throw unsupportedFhirVersionException();
		}
	}

	private IllegalStateException unsupportedFhirVersionException() {
		return new IllegalStateException(
				Msg.code(2331) + "SubscriptionTopic subscriptions are not supported on FHIR version: " + myFhirVersion);
	}
}
