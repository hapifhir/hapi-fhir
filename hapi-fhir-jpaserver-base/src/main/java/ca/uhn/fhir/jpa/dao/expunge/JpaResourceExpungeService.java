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
package ca.uhn.fhir.jpa.dao.expunge;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.api.HookParams;
import ca.uhn.fhir.interceptor.api.IInterceptorBroadcaster;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.dao.IJpaStorageResourceParser;
import ca.uhn.fhir.jpa.dao.data.IResourceHistoryProvenanceDao;
import ca.uhn.fhir.jpa.dao.data.IResourceHistoryTableDao;
import ca.uhn.fhir.jpa.dao.data.IResourceHistoryTagDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedComboStringUniqueDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedComboTokensNonUniqueDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamCoordsDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamDateDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamNumberDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamQuantityDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamQuantityNormalizedDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamStringDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamTokenDao;
import ca.uhn.fhir.jpa.dao.data.IResourceIndexedSearchParamUriDao;
import ca.uhn.fhir.jpa.dao.data.IResourceLinkDao;
import ca.uhn.fhir.jpa.dao.data.IResourceTableDao;
import ca.uhn.fhir.jpa.dao.data.IResourceTagDao;
import ca.uhn.fhir.jpa.dao.data.ISearchParamPresentDao;
import ca.uhn.fhir.jpa.dao.index.SearchParamIndexProviderRegistry;
import ca.uhn.fhir.jpa.esr.ExternallyStoredResourceServiceRegistry;
import ca.uhn.fhir.jpa.esr.IExternallyStoredResourceService;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.entity.ResourceEncodingEnum;
import ca.uhn.fhir.jpa.model.entity.ResourceHistoryProvenanceEntity;
import ca.uhn.fhir.jpa.model.entity.ResourceHistoryTable;
import ca.uhn.fhir.jpa.model.entity.ResourceHistoryTablePk;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.util.MemoryCacheService;
import ca.uhn.fhir.jpa.util.ResourceParserUtil.EsrResourceDetails;
import ca.uhn.fhir.model.primitive.IdDt;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.rest.server.util.CompositeInterceptorBroadcaster;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.Validate;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.text.MessageFormat;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static ca.uhn.fhir.jpa.util.ResourceParserUtil.getEsrResourceDetails;
import static ca.uhn.fhir.jpa.util.ResourceParserUtil.getResourceText;

@Service
public class JpaResourceExpungeService implements IResourceExpungeService<JpaPid, ResourceHistoryTablePk> {
	private static final Logger ourLog = LoggerFactory.getLogger(JpaResourceExpungeService.class);

	@Autowired
	private IResourceTableDao myResourceTableDao;

	@Autowired
	private IResourceHistoryTableDao myResourceHistoryTableDao;

	@Autowired
	private IResourceIndexedSearchParamUriDao myResourceIndexedSearchParamUriDao;

	@Autowired
	private IResourceIndexedSearchParamStringDao myResourceIndexedSearchParamStringDao;

	@Autowired
	private IResourceIndexedSearchParamTokenDao myResourceIndexedSearchParamTokenDao;

	@Autowired
	private IResourceIndexedSearchParamDateDao myResourceIndexedSearchParamDateDao;

	@Autowired
	private IResourceIndexedSearchParamQuantityDao myResourceIndexedSearchParamQuantityDao;

	@Autowired
	private IResourceIndexedSearchParamQuantityNormalizedDao myResourceIndexedSearchParamQuantityNormalizedDao;

	@Autowired
	private IResourceIndexedSearchParamCoordsDao myResourceIndexedSearchParamCoordsDao;

	@Autowired
	private IResourceIndexedSearchParamNumberDao myResourceIndexedSearchParamNumberDao;

	@Autowired
	private IResourceIndexedComboStringUniqueDao myResourceIndexedCompositeStringUniqueDao;

	@Autowired
	private IResourceIndexedComboTokensNonUniqueDao myResourceIndexedComboTokensNonUniqueDao;

	@Autowired
	private IResourceLinkDao myResourceLinkDao;

	@Autowired
	private IResourceTagDao myResourceTagDao;

	@Autowired
	private IResourceHistoryTagDao myResourceHistoryTagDao;

	@Autowired
	private IInterceptorBroadcaster myInterceptorBroadcaster;

	@Autowired
	private IResourceHistoryProvenanceDao myResourceHistoryProvenanceTableDao;

	@Autowired
	private ISearchParamPresentDao mySearchParamPresentDao;

	@Autowired
	private JpaStorageSettings myStorageSettings;

	@Autowired
	private MemoryCacheService myMemoryCacheService;

	@Autowired
	private IJpaStorageResourceParser myJpaStorageResourceParser;

	@Autowired
	private ExternallyStoredResourceServiceRegistry myExternallyStoredResourceServiceRegistry;

	@Autowired
	private PartitionSettings myPartitionSettings;

	private SearchParamIndexProviderRegistry myIndexProviderRegistry = new SearchParamIndexProviderRegistry(List.of());

	@Autowired(required = false)
	public void setSearchParamIndexProviderRegistry(SearchParamIndexProviderRegistry theRegistry) {
		if (theRegistry != null) {
			myIndexProviderRegistry = theRegistry;
		}
	}

	/**
	 * @deprecated Searches every partition. Use the overload with a {@link RequestPartitionId}.
	 */
	@Deprecated(since = "9.2.0", forRemoval = true)
	@Override
	@Transactional
	public List<ResourceHistoryTablePk> findHistoricalVersionsOfNonDeletedResources(
			String theResourceName, JpaPid theJpaPid, int theRemainingCount) {
		return findHistoricalVersionsOfNonDeletedResources(theResourceName, theJpaPid, null, theRemainingCount);
	}

	@Override
	@Transactional
	public List<ResourceHistoryTablePk> findHistoricalVersionsOfNonDeletedResources(
			String theResourceName,
			JpaPid theJpaPid,
			@Nullable RequestPartitionId theRequestPartitionId,
			int theRemainingCount) {
		if (isEmptyQuery(theRemainingCount)) {
			return Collections.emptyList();
		}

		Pageable page = PageRequest.of(0, theRemainingCount);

		Slice<ResourceHistoryTablePk> ids;
		if (theJpaPid != null && theJpaPid.getId() != null) {
			if (theJpaPid.getVersion() != null) {
				ids = toSlice(myResourceHistoryTableDao.findForIdAndVersion(theJpaPid.toFk(), theJpaPid.getVersion()));
			} else {
				ids = myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResourceId(page, theJpaPid);
			}
		} else if (isPartitionScoped(theRequestPartitionId)) {
			ids = findIdsOfPreviousVersionsInPartition(page, theResourceName, theRequestPartitionId);
		} else {
			if (theResourceName != null) {
				ids = myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResources(page, theResourceName);
			} else {
				ids = myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResources(page);
			}
		}

		return ids.getContent();
	}

	/**
	 * @deprecated Searches every partition. Use the overload with a {@link RequestPartitionId}.
	 */
	@Deprecated(since = "9.2.0", forRemoval = true)
	@Override
	@Transactional
	public List<JpaPid> findHistoricalVersionsOfDeletedResources(
			String theResourceName, JpaPid theResourceId, int theRemainingCount) {
		return findHistoricalVersionsOfDeletedResources(theResourceName, theResourceId, null, theRemainingCount);
	}

	@Override
	@Transactional
	public List<JpaPid> findHistoricalVersionsOfDeletedResources(
			String theResourceName,
			JpaPid theResourceId,
			@Nullable RequestPartitionId theRequestPartitionId,
			int theRemainingCount) {
		if (isEmptyQuery(theRemainingCount)) {
			return Collections.emptyList();
		}

		Pageable page = PageRequest.of(0, theRemainingCount);
		Slice<JpaPid> ids;
		if (theResourceId != null) {
			ids = myResourceTableDao.findIdsOfDeletedResourcesOfType(page, theResourceId.getId(), theResourceName);
			ourLog.info(
					"Expunging {} deleted resources of type[{}] and ID[{}]",
					ids.getNumberOfElements(),
					theResourceName,
					theResourceId);
		} else if (isPartitionScoped(theRequestPartitionId)) {
			ids = findIdsOfDeletedResourcesInPartition(page, theResourceName, theRequestPartitionId);
			ourLog.info(
					"Expunging {} deleted resources of type[{}] in partition {}",
					ids.getNumberOfElements(),
					theResourceName,
					theRequestPartitionId);
		} else {
			if (theResourceName != null) {
				ids = myResourceTableDao.findIdsOfDeletedResourcesOfType(page, theResourceName);
				ourLog.info("Expunging {} deleted resources of type[{}]", ids.getNumberOfElements(), theResourceName);
			} else {
				ids = myResourceTableDao.findIdsOfDeletedResources(page);
				ourLog.info("Expunging {} deleted resources (all types)", ids.getNumberOfElements());
			}
		}
		return ids.getContent();
	}

	/**
	 * Selection is scoped only when partitioning is enabled and the request resolved to specific partitions.
	 * A missing or all-partitions request keeps the global selection.
	 */
	private boolean isPartitionScoped(@Nullable RequestPartitionId theRequestPartitionId) {
		return myPartitionSettings.isPartitioningEnabled()
				&& theRequestPartitionId != null
				&& !theRequestPartitionId.isAllPartitions();
	}

	/**
	 * Type-level expunge when {@code theResourceName} is set, otherwise system level. Rows of the default partition
	 * stored with a null partition ID match only when the request includes the default partition.
	 */
	private Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsInPartition(
			Pageable thePage, @Nullable String theResourceName, RequestPartitionId theRequestPartitionId) {
		List<Integer> partitionIds = getNonNullPartitionIds(theRequestPartitionId);
		boolean includeNullPartition = theRequestPartitionId.hasPartitionId(null);
		if (theResourceName != null) {
			if (includeNullPartition) {
				return myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResourcesInPartitionIdsOrNullPartition(
						thePage, theResourceName, partitionIds);
			}
			return myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResourcesInPartitionIds(
					thePage, theResourceName, partitionIds);
		}
		if (includeNullPartition) {
			return myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResourcesInPartitionIdsOrNullPartition(
					thePage, partitionIds);
		}
		return myResourceHistoryTableDao.findIdsOfPreviousVersionsOfResourcesInPartitionIds(thePage, partitionIds);
	}

	/**
	 * Type-level expunge when {@code theResourceName} is set, otherwise system level. Rows of the default partition
	 * stored with a null partition ID match only when the request includes the default partition.
	 */
	private Slice<JpaPid> findIdsOfDeletedResourcesInPartition(
			Pageable thePage, @Nullable String theResourceName, RequestPartitionId theRequestPartitionId) {
		List<Integer> partitionIds = getNonNullPartitionIds(theRequestPartitionId);
		boolean includeNullPartition = theRequestPartitionId.hasPartitionId(null);
		if (theResourceName != null) {
			if (includeNullPartition) {
				return myResourceTableDao.findIdsOfDeletedResourcesOfTypeInPartitionIdsOrNullPartition(
						thePage, theResourceName, partitionIds);
			}
			return myResourceTableDao.findIdsOfDeletedResourcesOfTypeInPartitionIds(
					thePage, theResourceName, partitionIds);
		}
		if (includeNullPartition) {
			return myResourceTableDao.findIdsOfDeletedResourcesInPartitionIdsOrNullPartition(thePage, partitionIds);
		}
		return myResourceTableDao.findIdsOfDeletedResourcesInPartitionIds(thePage, partitionIds);
	}

	/**
	 * The default partition can be stored with a null partition ID, which {@code IN} never matches, so the callers
	 * use the {@code ...OrNullPartition} queries for it. The list may then be empty, which Hibernate renders as
	 * {@code 1=0}.
	 */
	private static List<Integer> getNonNullPartitionIds(RequestPartitionId theRequestPartitionId) {
		if (!theRequestPartitionId.hasPartitionIds()) {
			throw new InternalErrorException(Msg.code(3092)
					+ "Expunge request partition has not been resolved to partition IDs: " + theRequestPartitionId);
		}
		return theRequestPartitionId.getPartitionIds().stream()
				.filter(Objects::nonNull)
				.toList();
	}

	@Override
	@Transactional
	public void expungeCurrentVersionOfResources(
			RequestDetails theRequestDetails, List<JpaPid> theResourceIds, AtomicInteger theRemainingCount) {
		for (JpaPid next : theResourceIds) {
			expungeCurrentVersionOfResource(theRequestDetails, next, theRemainingCount);
			if (expungeLimitReached(theRemainingCount)) {
				return;
			}
		}

		/*
		 * Once this transaction is committed, we will invalidate all memory caches
		 * in order to avoid any caches having references to things that no longer
		 * exist. This is a pretty brute-force way of addressing this, and could probably
		 * be optimized, but expunge is hopefully not frequently called on busy servers
		 * so it shouldn't be too big a deal.
		 */
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				myMemoryCacheService.invalidateAllCaches();
			}
		});
	}

	private void expungeHistoricalVersion(
			RequestDetails theRequestDetails,
			ResourceHistoryTablePk theNextVersionId,
			AtomicInteger theRemainingCount) {
		ResourceHistoryTable version = myResourceHistoryTableDao
				.findById(theNextVersionId)
				.orElseThrow(() -> new IllegalArgumentException(Msg.code(2701)
						+ MessageFormat.format(
								"No historical version found for ResourceHistoryTablePk: {0} (partition {1})",
								theNextVersionId.getId(), theNextVersionId.getPartitionId())));

		IdDt id = version.getIdDt();
		ourLog.info("Deleting resource version {}", id.getValue());

		callHooks(theRequestDetails, theRemainingCount, version, id);

		expungeExternallyStoredResource(version);

		if (myStorageSettings.isAccessMetaSourceInformationFromProvenanceTable()) {
			Optional<ResourceHistoryProvenanceEntity> provenanceOpt =
					myResourceHistoryProvenanceTableDao.findById(theNextVersionId.asIdAndPartitionId());
			provenanceOpt.ifPresent(entity -> myResourceHistoryProvenanceTableDao.deleteByPid(entity.getId()));
		}

		myResourceHistoryTagDao.deleteByPid(version.getId());
		myResourceHistoryTableDao.deleteByPid(version.getId());

		theRemainingCount.decrementAndGet();
	}

	private void expungeExternallyStoredResource(ResourceHistoryTable theResourceHistoryEntity) {
		if (theResourceHistoryEntity.getEncoding() == ResourceEncodingEnum.ESR) {
			byte[] resourceBytes = theResourceHistoryEntity.getResource();
			String resourceText = theResourceHistoryEntity.getResourceTextVc();
			ResourceEncodingEnum resourceEncoding = theResourceHistoryEntity.getEncoding();
			String decodedText = getResourceText(resourceBytes, resourceText, resourceEncoding);
			EsrResourceDetails esrResourceDetails = getEsrResourceDetails(decodedText);
			IExternallyStoredResourceService provider =
					myExternallyStoredResourceServiceRegistry.getProvider(esrResourceDetails.providerId());
			provider.deleteResource(esrResourceDetails.address());
		}
	}

	private void callHooks(
			RequestDetails theRequestDetails,
			AtomicInteger theRemainingCount,
			ResourceHistoryTable theVersion,
			IdDt theId) {
		final AtomicInteger counter = new AtomicInteger();
		IInterceptorBroadcaster compositeBroadcaster =
				CompositeInterceptorBroadcaster.newCompositeBroadcaster(myInterceptorBroadcaster, theRequestDetails);
		if (compositeBroadcaster.hasHooks(Pointcut.STORAGE_PRESTORAGE_EXPUNGE_RESOURCE)) {
			IBaseResource resource = myJpaStorageResourceParser.toResource(theVersion, false);
			HookParams params = new HookParams()
					.add(AtomicInteger.class, counter)
					.add(IIdType.class, theId)
					.add(IBaseResource.class, resource)
					.add(RequestDetails.class, theRequestDetails)
					.addIfMatchesType(ServletRequestDetails.class, theRequestDetails);
			compositeBroadcaster.callHooks(Pointcut.STORAGE_PRESTORAGE_EXPUNGE_RESOURCE, params);
		}
		theRemainingCount.addAndGet(-1 * counter.get());
	}

	@Override
	@Transactional
	public void expungeHistoricalVersionsOfIds(
			RequestDetails theRequestDetails, List<JpaPid> theResourceIds, AtomicInteger theRemainingCount) {
		List<ResourceTable> resourcesToDelete = myResourceTableDao.findAllByIdAndLoadForcedIds(theResourceIds);
		for (ResourceTable next : resourcesToDelete) {
			expungeHistoricalVersionsOfId(theRequestDetails, next, theRemainingCount);
			if (expungeLimitReached(theRemainingCount)) {
				return;
			}
		}
	}

	@Override
	@Transactional
	public void expungeHistoricalVersions(
			RequestDetails theRequestDetails,
			List<ResourceHistoryTablePk> theHistoricalIds,
			AtomicInteger theRemainingCount) {
		for (ResourceHistoryTablePk next : theHistoricalIds) {
			expungeHistoricalVersion(theRequestDetails, next, theRemainingCount);
			if (expungeLimitReached(theRemainingCount)) {
				return;
			}
		}
	}

	protected void expungeCurrentVersionOfResource(
			RequestDetails theRequestDetails, JpaPid theResourceId, AtomicInteger theRemainingCount) {

		ResourceTable resource = myResourceTableDao.findById(theResourceId).orElseThrow(IllegalStateException::new);

		ResourceHistoryTable currentVersion =
				myResourceHistoryTableDao.findForIdAndVersion(resource.getId().toFk(), resource.getVersion());
		if (currentVersion != null) {
			expungeHistoricalVersion(theRequestDetails, currentVersion.getId(), theRemainingCount);
		}

		ourLog.info(
				"Expunging current version of resource {}", resource.getIdDt().getValue());

		try {
			if (resource.isHasTags()) {
				myResourceTagDao.deleteByResourceId(resource.getId());
			}

			myResourceLinkDao.deleteAllLinksByResourcePid(resource.getId());
			myResourceTableDao.deleteByPid(resource.getId());
		} catch (DataIntegrityViolationException e) {
			throw new PreconditionFailedException(Msg.code(2415)
					+ "The resource could not be expunged. It is likely due to unfinished asynchronous deletions, please try again later: "
					+ e);
		}
	}

	@Override
	@Transactional
	public void deleteAllSearchParams(JpaPid theResourceId) {
		ResourceTable resource = myResourceTableDao.findById(theResourceId).orElse(null);

		if (resource == null || resource.isParamsUriPopulated()) {
			myResourceIndexedSearchParamUriDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsCoordsPopulated()) {
			myResourceIndexedSearchParamCoordsDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsDatePopulated()) {
			myResourceIndexedSearchParamDateDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsNumberPopulated()) {
			myResourceIndexedSearchParamNumberDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsQuantityPopulated()) {
			myResourceIndexedSearchParamQuantityDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsQuantityNormalizedPopulated()) {
			myResourceIndexedSearchParamQuantityNormalizedDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsStringPopulated()) {
			myResourceIndexedSearchParamStringDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsTokenPopulated()) {
			myResourceIndexedSearchParamTokenDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsComboStringUniquePresent()) {
			myResourceIndexedCompositeStringUniqueDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isParamsComboTokensNonUniquePresent()) {
			myResourceIndexedComboTokensNonUniqueDao.deleteByResourceId(theResourceId);
		}
		if (myStorageSettings.getIndexMissingFields() == JpaStorageSettings.IndexEnabledEnum.ENABLED) {
			mySearchParamPresentDao.deleteByResourceId(theResourceId);
		}
		if (resource == null || resource.isHasLinks()) {
			myResourceLinkDao.deleteByResourceId(theResourceId);
		}

		myIndexProviderRegistry.getProviders().forEach(provider -> provider.deleteByResourceId(theResourceId));
	}

	private void expungeHistoricalVersionsOfId(
			RequestDetails theRequestDetails, ResourceTable theResource, AtomicInteger theRemainingCount) {
		Pageable page;
		synchronized (theRemainingCount) {
			if (expungeLimitReached(theRemainingCount)) {
				return;
			}
			page = PageRequest.of(0, theRemainingCount.get());
		}

		Slice<ResourceHistoryTablePk> versionIds = myResourceHistoryTableDao.findForResourceId(
				page, theResource.getId().toFk(), theResource.getVersion());
		ourLog.debug(
				"Found {} versions of resource {} to expunge",
				versionIds.getNumberOfElements(),
				theResource.getIdDt().getValue());
		for (ResourceHistoryTablePk nextVersionId : versionIds) {
			expungeHistoricalVersion(theRequestDetails, nextVersionId, theRemainingCount);
			if (expungeLimitReached(theRemainingCount)) {
				return;
			}
		}
	}

	private Slice<ResourceHistoryTablePk> toSlice(ResourceHistoryTable theVersion) {
		Validate.notNull(theVersion, "theVersion must not be null");
		return new SliceImpl<>(Collections.singletonList(theVersion.getId()));
	}

	private boolean isEmptyQuery(int theCount) {
		return theCount <= 0;
	}

	private boolean expungeLimitReached(AtomicInteger theRemainingCount) {
		return theRemainingCount.get() <= 0;
	}
}
