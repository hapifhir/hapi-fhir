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
package ca.uhn.fhir.jpa.dao;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.RuntimeResourceDefinition;
import ca.uhn.fhir.interceptor.api.HookParams;
import ca.uhn.fhir.interceptor.api.IInterceptorBroadcaster;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.ReadPartitionIdRequestDetails;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.interceptor.model.TransactionWriteAfterPrefetchDetails;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirSystemDao;
import ca.uhn.fhir.jpa.api.model.DaoMethodOutcome;
import ca.uhn.fhir.jpa.api.model.PersistentIdToForcedIdMap;
import ca.uhn.fhir.jpa.api.svc.IIdHelperService;
import ca.uhn.fhir.jpa.api.svc.ResolveIdentityMode;
import ca.uhn.fhir.jpa.config.HapiFhirHibernateJpaDialect;
import ca.uhn.fhir.jpa.dao.index.SearchParamIndexProviderRegistry;
import ca.uhn.fhir.jpa.dao.index.SearchParamIndexRouting;
import ca.uhn.fhir.jpa.model.cross.IResourceLookup;
import ca.uhn.fhir.jpa.model.cross.JpaResourceLookup;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.entity.PartitionablePartitionId;
import ca.uhn.fhir.jpa.model.entity.ResourceIndexedSearchParamToken;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.model.entity.StorageSettings;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.search.ResourceSearchUrlSvc;
import ca.uhn.fhir.jpa.searchparam.MatchUrlService;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.util.MemoryCacheService;
import ca.uhn.fhir.jpa.util.PartitionedPidInClause;
import ca.uhn.fhir.jpa.util.QueryChunker;
import ca.uhn.fhir.model.api.IQueryParameterType;
import ca.uhn.fhir.rest.api.RestSearchParameterTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.MethodNotAllowedException;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.rest.server.util.CompositeInterceptorBroadcaster;
import ca.uhn.fhir.rest.server.util.ICachedSearchDetails;
import ca.uhn.fhir.util.FhirTerser;
import ca.uhn.fhir.util.ResourceReferenceInfo;
import ca.uhn.fhir.util.StopWatch;
import ca.uhn.fhir.util.TaskChunker;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.collect.MultimapBuilder;
import com.google.common.collect.SetMultimap;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.persistence.FlushModeType;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.PersistenceContextType;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.Validate;
import org.hibernate.internal.SessionImpl;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static ca.uhn.fhir.util.UrlUtil.determineResourceTypeInResourceUrl;
import static java.util.stream.Collectors.groupingBy;
import static org.apache.commons.lang3.StringUtils.countMatches;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

public class TransactionProcessor extends BaseTransactionProcessor {

	/**
	 * Matches conditional URLs in the form of [resourceType]?[paramName]=[paramValue]{...more params...}
	 */
	public static final Pattern MATCH_URL_PATTERN = Pattern.compile("^[^?]++[?][a-z0-9-]+=[^&,]++");

	public static final int CONDITIONAL_URL_FETCH_CHUNK_SIZE = 100;
	private static final Logger ourLog = LoggerFactory.getLogger(TransactionProcessor.class);

	@Autowired
	private ApplicationContext myApplicationContext;

	@PersistenceContext(type = PersistenceContextType.TRANSACTION)
	private EntityManager myEntityManager;

	@Autowired(required = false)
	private HapiFhirHibernateJpaDialect myHapiFhirHibernateJpaDialect;

	@Autowired
	private IIdHelperService<JpaPid> myIdHelperService;

	@Autowired
	private JpaStorageSettings myStorageSettings;

	@Autowired
	private FhirContext myFhirContext;

	@Autowired
	private MatchResourceUrlService<JpaPid> myMatchResourceUrlService;

	@Autowired
	private MatchUrlService myMatchUrlService;

	@Autowired
	private ResourceSearchUrlSvc myResourceSearchUrlSvc;

	@Autowired
	private MemoryCacheService myMemoryCacheService;

	@Autowired
	private IRequestPartitionHelperSvc myRequestPartitionHelperSvc;

	@Autowired(required = false)
	private SearchParamIndexProviderRegistry mySearchParamIndexProviderRegistry;

	public void setEntityManagerForUnitTest(EntityManager theEntityManager) {
		myEntityManager = theEntityManager;
	}

	@Override
	protected void validateDependencies() {
		super.validateDependencies();

		Validate.notNull(myEntityManager, "EntityManager must not be null");
	}

	@VisibleForTesting
	public void setFhirContextForUnitTest(FhirContext theFhirContext) {
		myFhirContext = theFhirContext;
	}

	@Override
	public void setStorageSettings(StorageSettings theStorageSettings) {
		myStorageSettings = (JpaStorageSettings) theStorageSettings;
		super.setStorageSettings(theStorageSettings);
	}

	@Override
	protected EntriesToProcessMap doTransactionWriteOperations(
			final RequestDetails theRequest,
			RequestPartitionId theRequestPartitionId,
			String theActionName,
			TransactionDetails theTransactionDetails,
			Set<IIdType> theAllIds,
			IdSubstitutionMap theIdSubstitutions,
			Map<IIdType, DaoMethodOutcome> theIdToPersistedOutcome,
			IBaseBundle theResponse,
			IdentityHashMap<IBase, Integer> theOriginalRequestOrder,
			List<IBase> theEntries,
			StopWatch theTransactionStopWatch) {

		/*
		 * We temporarily set the flush mode for the duration of the DB transaction
		 * from the default of AUTO to the temporary value of COMMIT here. We do this
		 * because in AUTO mode, if any SQL SELECTs are required during the
		 * processing of an individual transaction entry, the server will flush the
		 * pending INSERTs/UPDATEs to the database before executing the SELECT.
		 * This hurts performance since we don't get the benefit of batching those
		 * write operations as much as possible. The tradeoff here is that we
		 * could theoretically have transaction operations which try to read
		 * data previously written in the same transaction, and they won't see it.
		 * This shouldn't actually be an issue anyhow - we pre-fetch conditional
		 * URLs and reference targets at the start of the transaction. But this
		 * tradeoff still feels worth it, since the most common use of transactions
		 * is for fast writing of data.
		 *
		 * Note that it's probably not necessary to reset it back, it should
		 * automatically go back to the default value after the transaction, but
		 * we reset it just to be safe.
		 */
		FlushModeType initialFlushMode = myEntityManager.getFlushMode();
		try {
			myEntityManager.setFlushMode(FlushModeType.COMMIT);

			ITransactionProcessorVersionAdapter<?, ?> versionAdapter = getVersionAdapter();

			if (theRequestPartitionId != null) {
				preFetch(theRequest, theTransactionDetails, theEntries, versionAdapter, theRequestPartitionId);
				callTransactionWriteAfterPrefetchHooks(theRequest, theTransactionDetails, theEntries, versionAdapter);
			}

			return super.doTransactionWriteOperations(
					theRequest,
					theRequestPartitionId,
					theActionName,
					theTransactionDetails,
					theAllIds,
					theIdSubstitutions,
					theIdToPersistedOutcome,
					theResponse,
					theOriginalRequestOrder,
					theEntries,
					theTransactionStopWatch);
		} finally {
			myEntityManager.setFlushMode(initialFlushMode);
		}
	}

	@SuppressWarnings("rawtypes")
	private void preFetch(
			RequestDetails theRequestDetails,
			TransactionDetails theTransactionDetails,
			List<IBase> theEntries,
			ITransactionProcessorVersionAdapter theVersionAdapter,
			RequestPartitionId theRequestPartitionId) {
		Set<JpaPid> idsToPreFetchBodiesFor = new HashSet<>();
		Set<JpaPid> idsToPreFetchVersionsFor = new HashSet<>();
		Set<JpaPid> idsToPreFetchFhirIdsFor = new HashSet<>();

		/*
		 * Pre-Fetch any resources that are referred to normally by ID, e.g.
		 * regular FHIR updates within the transaction.
		 */
		preFetchResourcesById(
				theRequestDetails,
				theTransactionDetails,
				theEntries,
				theVersionAdapter,
				theRequestPartitionId,
				idsToPreFetchBodiesFor);

		/*
		 * Pre-resolve any conditional URLs we can
		 */
		preFetchConditionalUrls(
				theRequestDetails,
				theTransactionDetails,
				theEntries,
				theVersionAdapter,
				theRequestPartitionId,
				idsToPreFetchBodiesFor,
				idsToPreFetchVersionsFor,
				idsToPreFetchFhirIdsFor);

		/*
		 * Pre-Fetch Resource Bodies (this will happen for any resources we are potentially
		 * going to update)
		 */
		IFhirSystemDao<?, ?> systemDao =
				myApplicationContext.getBean(DaoRegistry.class).getSystemDao();
		systemDao.preFetchResources(List.copyOf(idsToPreFetchBodiesFor), true);

		/*
		 * Pre-Fetch Resource Versions (this will happen for any resources we are doing a
		 * conditional create on, meaning we don't actually care about the contents, just
		 * the ID and version)
		 */
		preFetchResourceVersions(idsToPreFetchVersionsFor);

		preFetchFhirIds(idsToPreFetchFhirIdsFor, theTransactionDetails);
	}

	private void callTransactionWriteAfterPrefetchHooks(
			RequestDetails theRequest,
			TransactionDetails theTransactionDetails,
			List<IBase> theEntries,
			ITransactionProcessorVersionAdapter<?, ?> theVersionAdapter) {
		// Interceptor call: STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH
		IInterceptorBroadcaster compositeBroadcaster =
				CompositeInterceptorBroadcaster.newCompositeBroadcaster(myInterceptorBroadcaster, theRequest);
		if (compositeBroadcaster.hasHooks(Pointcut.STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH)) {
			@SuppressWarnings("unchecked")
			ITransactionProcessorVersionAdapter<IBaseBundle, IBase> versionAdapter =
					(ITransactionProcessorVersionAdapter<IBaseBundle, IBase>) theVersionAdapter;
			HookParams params = new HookParams()
					.add(
							TransactionWriteAfterPrefetchDetails.class,
							new TransactionWriteAfterPrefetchDetails(theEntries, versionAdapter, myStorageSettings))
					.add(RequestDetails.class, theRequest)
					.addIfMatchesType(ServletRequestDetails.class, theRequest)
					.add(TransactionDetails.class, theTransactionDetails);
			compositeBroadcaster.callHooks(Pointcut.STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH, params);

			// The hook may have flipped some creates to updates; re-group by verb for the write loop.
			sortEntriesIntoProcessingOrder(theEntries);
		}
	}

	private void preFetchFhirIds(Set<JpaPid> theIdsToPreFetchFhirIdsFor, TransactionDetails theTransactionDetails) {
		PersistentIdToForcedIdMap<JpaPid> forcedIds =
				myIdHelperService.translatePidsToForcedIds(theIdsToPreFetchFhirIdsFor);
		for (JpaPid nextId : theIdsToPreFetchFhirIdsFor) {
			Optional<String> fhirIdOpt = forcedIds.get(nextId);
			if (fhirIdOpt.isPresent()) {
				String fhirIdString = fhirIdOpt.get();
				IIdType fhirId = myFhirContext.getVersion().newIdType(fhirIdString);
				theTransactionDetails.addResolvedResourceId(fhirId, nextId);
			}
		}
	}

	/**
	 * Given a collection of {@link JpaPid}, loads the current version associated with
	 * each PID and puts it into the {@link JpaPid#setVersion(Long)} field.
	 */
	private void preFetchResourceVersions(Set<JpaPid> theIds) {
		ourLog.trace("Versions to fetch: {}", theIds);

		for (Iterator<JpaPid> it = theIds.iterator(); it.hasNext(); ) {
			JpaPid pid = it.next();
			Long version = myMemoryCacheService.getIfPresent(
					MemoryCacheService.CacheEnum.RESOURCE_CONDITIONAL_CREATE_VERSION, pid);
			if (version != null) {
				it.remove();
				pid.setVersion(version);
			}
		}

		if (!theIds.isEmpty()) {
			Map<JpaPid, JpaPid> idMap = theIds.stream().collect(Collectors.toMap(t -> t, t -> t));
			boolean groupByPartition = myPartitionSettings.isDatabasePartitionMode();

			QueryChunker.chunk(theIds, ids -> {
				PartitionedPidInClause pidClause = PartitionedPidInClause.forPids(
						groupByPartition, "r.myPid", "r.myPartitionIdValue", "r.myResourceId", ids);
				TypedQuery<Tuple> query = myEntityManager.createQuery(
						"SELECT r.myPid, r.myVersion FROM ResourceTable r WHERE " + pidClause.getWhereClause(),
						Tuple.class);
				pidClause.bindTo(query);
				List<Tuple> results = query.getResultList();

				for (Tuple tuple : results) {
					JpaPid pid = tuple.get(0, JpaPid.class);
					Long version = tuple.get(1, Long.class);
					idMap.get(pid).setVersion(version);

					myMemoryCacheService.putAfterCommit(
							MemoryCacheService.CacheEnum.RESOURCE_CONDITIONAL_CREATE_VERSION, pid, version);
				}
			});
		}
	}

	@Override
	@SuppressWarnings("rawtypes")
	protected void postTransactionProcess(TransactionDetails theTransactionDetails) {
		Set<IResourcePersistentId> resourceIds = theTransactionDetails.getUpdatedResourceIds();
		if (resourceIds != null && !resourceIds.isEmpty()) {
			List<JpaPid> ids = resourceIds.stream().map(r -> (JpaPid) r).collect(Collectors.toList());
			myResourceSearchUrlSvc.deleteByResIds(ids);
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private void preFetchResourcesById(
			RequestDetails theRequestDetails,
			TransactionDetails theTransactionDetails,
			List<IBase> theEntries,
			ITransactionProcessorVersionAdapter theVersionAdapter,
			RequestPartitionId theRequestPartitionId,
			Set<JpaPid> theIdsToPreFetchBodiesFor) {

		FhirTerser terser = myFhirContext.newTerser();

		Map<IIdType, PrefetchReasonEnum> idsToPreResolve = new HashMap<>(theEntries.size() * 3);

		for (IBase nextEntry : theEntries) {
			IBaseResource resource = theVersionAdapter.getResource(nextEntry);
			if (resource != null) {
				String verb = theVersionAdapter.getEntryRequestVerb(myFhirContext, nextEntry);

				if ("PUT".equals(verb) || "PATCH".equals(verb)) {
					/*
					 * Pre-fetch any resources that are being updated or patched within
					 * the transaction
					 */
					String requestUrl = theVersionAdapter.getEntryRequestUrl(nextEntry);
					if (countMatches(requestUrl, '?') == 0) {
						IIdType id = myFhirContext.getVersion().newIdType();
						id.setValue(requestUrl);
						IIdType unqualifiedVersionless = id.toUnqualifiedVersionless();
						idsToPreResolve.put(unqualifiedVersionless, PrefetchReasonEnum.DIRECT_TARGET);
					}
				} else if ("POST".equals(verb)) {
					/*
					 * Pre-fetch any resources that are having operations applied to them
					 */
					String requestUrl = theVersionAdapter.getEntryRequestUrl(nextEntry);
					Optional<ParsedRequestOperation> operation = parseUrlForOperationInvocation(requestUrl);
					if (operation.isPresent()) {
						String operationName = operation.get().operationName();
						if (JpaConstants.OPERATION_META_ADD.equals(operationName)
								|| JpaConstants.OPERATION_META_DELETE.equals(operationName)) {
							idsToPreResolve.put(operation.get().targetInstance(), PrefetchReasonEnum.DIRECT_TARGET);
						}
					}
				}

				/*
				 * If there are any resource references anywhere in any resources being
				 * created or updated that point to another target resource directly by
				 * ID, we also want to prefetch the identity of that target ID
				 */
				if ("PUT".equals(verb) || "POST".equals(verb)) {
					for (ResourceReferenceInfo referenceInfo : terser.getAllResourceReferences(resource)) {
						IIdType reference = referenceInfo.getResourceReference().getReferenceElement();
						if (reference != null
								&& !reference.isLocal()
								&& !reference.isUuid()
								&& reference.hasResourceType()
								&& reference.hasIdPart()
								&& !reference.getValue().contains("?")) {

							// We use putIfAbsent here because if we're already fetching
							// as a direct target we don't want to downgrade to just a
							// reference target
							idsToPreResolve.putIfAbsent(
									reference.toUnqualifiedVersionless(), PrefetchReasonEnum.REFERENCE_TARGET);
						}
					}
				}
			}
		}

		/*
		 * If any of the entries in the pre-fetch ID map have a value of REFERENCE_TARGET,
		 * this means we can't rely on cached identities because we need to know the
		 * current deleted status of at least one of them. This is because another thread
		 * (or potentially even another process elsewhere) could have moved the resource
		 * to "deleted", and we can't allow someone to add a reference to a deleted
		 * resource. If deletes are disabled on this server though, we can trust that
		 * nothing has been moved to "deleted" status since it was put in the cache, and
		 * it's safe to use the cache.
		 *
		 * On the other hand, if all resource IDs we want to prefetch have a value of
		 * DIRECT_UPDATE, that means these IDs are all resources we're about to
		 * modify. In that case it doesn't even matter if the resource is currently
		 * deleted because we're going to resurrect it in that case.
		 */
		boolean preFetchIncludesReferences =
				idsToPreResolve.values().stream().anyMatch(t -> t == PrefetchReasonEnum.REFERENCE_TARGET);
		ResolveIdentityMode resolveMode = preFetchIncludesReferences
				? ResolveIdentityMode.includeDeleted().noCacheUnlessDeletesDisabled()
				: ResolveIdentityMode.includeDeleted().cacheOk();

		SetMultimap<RequestPartitionId, IIdType> partitionToIds = null;
		Set<IIdType> referenceTargetIds = new HashSet<>(idsToPreResolve.keySet());
		RequestPartitionId requestPartitionId = theRequestPartitionId;

		/*
		 * If specific resources are on different non-compatible partitions, we will pre-fetch them separately
		 * in a separate transaction that is scoped to the appropriate partition.
		 */
		if (myPartitionSettings.isPartitioningEnabled()) {
			for (Iterator<IIdType> iterator = referenceTargetIds.iterator(); iterator.hasNext(); ) {
				IIdType nextId = iterator.next();
				RequestPartitionId partition = theTransactionDetails.getResolvedPartition(nextId.getValue());
				if (partition == null) {
					ReadPartitionIdRequestDetails readDetails = ReadPartitionIdRequestDetails.forRead(nextId);
					partition = myRequestPartitionHelperSvc.determineReadPartitionForRequest(
							theRequestDetails, readDetails);
				}
				if (!partition.isAllPartitions()
						&& !myHapiTransactionService.isCompatiblePartition(theRequestPartitionId, partition)) {
					iterator.remove();
					if (partitionToIds == null) {
						partitionToIds =
								MultimapBuilder.hashKeys().hashSetValues().build();
					}
					partitionToIds.put(partition, nextId);
				} else {
					requestPartitionId = requestPartitionId.mergeIds(partition);
				}
			}
		}

		doPreFetchResourcesById(
				theTransactionDetails,
				requestPartitionId,
				referenceTargetIds,
				idsToPreResolve,
				resolveMode,
				theIdsToPreFetchBodiesFor);

		if (partitionToIds != null) {
			for (RequestPartitionId nextPartition : partitionToIds.keySet()) {
				Set<IIdType> ids = partitionToIds.get(nextPartition);
				doPreFetchResourcesById(
						theTransactionDetails,
						nextPartition,
						ids,
						idsToPreResolve,
						resolveMode,
						theIdsToPreFetchBodiesFor);
			}
		}
	}

	private void doPreFetchResourcesById(
			TransactionDetails theTransactionDetails,
			RequestPartitionId theRequestPartitionId,
			Set<IIdType> theInputIdsToPreFetch,
			Map<IIdType, PrefetchReasonEnum> theInputIdsToPreResolve,
			ResolveIdentityMode theResolveMode,
			Set<JpaPid> theOutputIdsToPreFetchBodiesFor) {

		Set<String> foundIds = new HashSet<>();

		// If any of the IDs are already resolved in the TransactionDetails, just
		// use the resolution from there
		Map<IIdType, IResourceLookup<JpaPid>> outcomesFromTransactionDetails = null;
		if (theRequestPartitionId.hasPartitionIds()
				&& theRequestPartitionId.getPartitionIds().size() == 1) {
			for (IIdType inputIdToResult : theInputIdsToPreFetch) {
				JpaPid pidResolvedInTransaction = (JpaPid) theTransactionDetails.getResolvedResourceId(inputIdToResult);
				if (pidResolvedInTransaction != null) {
					if (outcomesFromTransactionDetails == null) {
						outcomesFromTransactionDetails = new HashMap<>();
					}
					JpaResourceLookup resourceLookup = new JpaResourceLookup(
							inputIdToResult.getResourceType(),
							inputIdToResult.getIdPart(),
							pidResolvedInTransaction,
							null,
							PartitionablePartitionId.with(theRequestPartitionId.getFirstPartitionIdOrNull(), null));
					outcomesFromTransactionDetails.put(inputIdToResult, resourceLookup);
				}
			}
		}

		Set<IIdType> inputIdsToPreFetch = theInputIdsToPreFetch;
		if (outcomesFromTransactionDetails != null) {
			inputIdsToPreFetch = new HashSet<>(theInputIdsToPreFetch);
			inputIdsToPreFetch.removeAll(outcomesFromTransactionDetails.keySet());
		}

		Map<IIdType, IResourceLookup<JpaPid>> outcomes =
				myIdHelperService.resolveResourceIdentities(theRequestPartitionId, inputIdsToPreFetch, theResolveMode);

		if (outcomesFromTransactionDetails != null) {
			outcomes.putAll(outcomesFromTransactionDetails);
		}

		for (Iterator<Map.Entry<IIdType, IResourceLookup<JpaPid>>> iterator =
						outcomes.entrySet().iterator();
				iterator.hasNext(); ) {
			Map.Entry<IIdType, IResourceLookup<JpaPid>> entry = iterator.next();
			JpaPid next = entry.getValue().getPersistentId();
			IIdType unqualifiedVersionlessId = entry.getKey();
			switch (theInputIdsToPreResolve.get(unqualifiedVersionlessId)) {
				case DIRECT_TARGET -> {
					if (myStorageSettings.getResourceClientIdStrategy() != JpaStorageSettings.ClientIdStrategyEnum.ANY
							|| (next.getAssociatedResourceId() != null
									&& !next.getAssociatedResourceId().isIdPartValidLong())) {
						theOutputIdsToPreFetchBodiesFor.add(next);
					}
				}
				case REFERENCE_TARGET -> {
					if (entry.getValue().getDeleted() != null) {
						iterator.remove();
						continue;
					}
				}
			}

			foundIds.add(unqualifiedVersionlessId.getValue());
			theTransactionDetails.addResolvedResourceId(unqualifiedVersionlessId, next);
		}

		// Any IDs that could not be resolved are presumably not there, so
		// cache that fact so we don't look again later. When unqualified
		// cross-partition references are allowed, a reference target that is
		// not in the partition searched here can still be in another partition,
		// so the reference resolver must be free to look it up there.
		boolean referenceTargetsCanBeInOtherPartitions = myPartitionSettings.isAllowUnqualifiedCrossPartitionReference()
				&& !theRequestPartitionId.isAllPartitions();
		for (IIdType next : theInputIdsToPreFetch) {
			if (!foundIds.contains(next.getValue())) {
				if (referenceTargetsCanBeInOtherPartitions
						&& theInputIdsToPreResolve.get(next) == PrefetchReasonEnum.REFERENCE_TARGET) {
					continue;
				}
				theTransactionDetails.addResolvedResourceId(next.toUnqualifiedVersionless(), null);
			}
		}
	}

	@Override
	protected void handleVerbChangeInTransactionWriteOperations() {
		super.handleVerbChangeInTransactionWriteOperations();

		myEntityManager.flush();
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	private void preFetchConditionalUrls(
			RequestDetails theRequestDetails,
			TransactionDetails theTransactionDetails,
			List<IBase> theEntries,
			ITransactionProcessorVersionAdapter theVersionAdapter,
			RequestPartitionId theRequestPartitionId,
			Set<JpaPid> theIdsToPreFetchBodiesFor,
			Set<JpaPid> theIdsToPreFetchVersionsFor,
			Set<JpaPid> theIdsToPreFetchFhirIdsFor) {

		List<MatchUrlToResolve> searchParameterMapsToResolve = new ArrayList<>();
		for (IBase nextEntry : theEntries) {
			IBaseResource resource = theVersionAdapter.getResource(nextEntry);
			if (resource != null) {
				String verb = theVersionAdapter.getEntryRequestVerb(myFhirContext, nextEntry);
				String requestUrl = theVersionAdapter.getEntryRequestUrl(nextEntry);
				String requestIfNoneExist = theVersionAdapter.getEntryIfNoneExist(nextEntry);
				String resourceType = determineResourceTypeInResourceUrl(myFhirContext, requestUrl);
				if (resourceType == null) {
					resourceType = myFhirContext.getResourceType(resource);
				}
				if (("PUT".equals(verb) || "PATCH".equals(verb)) && requestUrl != null && requestUrl.contains("?")) {
					IBaseResource associatedResource = null;
					if ("PUT".equals(verb)) {
						associatedResource = resource;
					}
					processConditionalUrlForPreFetching(
							theTransactionDetails,
							theRequestPartitionId,
							resourceType,
							associatedResource,
							requestUrl,
							true,
							false,
							theIdsToPreFetchBodiesFor,
							theIdsToPreFetchFhirIdsFor,
							searchParameterMapsToResolve);
				} else if ("POST".equals(verb) && isNotBlank(requestIfNoneExist)) {
					// If-None-Exist may legally omit the resource type ("identifier=..." or "?identifier=...").
					// Qualify it so it pre-fetches — and is recorded in the transaction details — under the
					// same canonical form the write path looks match URLs up by.
					String ifNoneExist = MatchResourceUrlService.massageForStorage(resourceType, requestIfNoneExist);
					processConditionalUrlForPreFetching(
							theTransactionDetails,
							theRequestPartitionId,
							resourceType,
							resource,
							ifNoneExist,
							false,
							true,
							theIdsToPreFetchBodiesFor,
							theIdsToPreFetchFhirIdsFor,
							searchParameterMapsToResolve);
				}

				if (myStorageSettings.isAllowInlineMatchUrlReferences()) {
					List<ResourceReferenceInfo> references =
							myFhirContext.newTerser().getAllResourceReferences(resource);
					for (ResourceReferenceInfo next : references) {
						String referenceUrl = next.getResourceReference()
								.getReferenceElement()
								.getValue();
						String refResourceType = determineResourceTypeInResourceUrl(myFhirContext, referenceUrl);
						if (refResourceType != null) {
							processConditionalUrlForPreFetching(
									theTransactionDetails,
									theRequestPartitionId,
									refResourceType,
									null,
									referenceUrl,
									false,
									false,
									theIdsToPreFetchBodiesFor,
									theIdsToPreFetchFhirIdsFor,
									searchParameterMapsToResolve);
						}
					}
				}
			}
		}

		// group things by match url so we can run them together.
		record MatchTarget(String url, String resourceType) {
			@Nonnull
			static MatchTarget getMatchTarget(MatchUrlToResolve r) {
				return new MatchTarget(r.myRequestUrl, r.myResourceDefinition.getName());
			}
		}

		ListMultimap<RequestPartitionId, MatchUrlToResolve> partitionToMatchUrls = groupMatchTargetListByPartitionId(
				theRequestDetails, searchParameterMapsToResolve, theRequestPartitionId);
		for (RequestPartitionId partitionId : partitionToMatchUrls.keySet()) {
			myHapiTransactionService
					.withRequest(theRequestDetails)
					.withRequestPartitionId(partitionId)
					.execute(() -> {
						List<MatchUrlToResolve> matchUrls = partitionToMatchUrls.get(partitionId);

						/*
						 * Chunk references into query-friendly sizes to resolve in batches.
						 * Note: we can have 1000s of references all using the same url.
						 * E.g. Organization references in big patient bundles. But if
						 * these are scattered among other different URLs within the Bundle,
						 * we don't want to end up resolving the same URL over and over.
						 * So we build batches by url, not by reference.
						 */
						Map<MatchTarget, List<MatchUrlToResolve>> byMatchUrl =
								matchUrls.stream().collect(groupingBy(MatchTarget::getMatchTarget));

						TaskChunker.chunk(byMatchUrl.entrySet(), CONDITIONAL_URL_FETCH_CHUNK_SIZE, nextUrlChunk -> {

							/*
							 * Combine all resolve entries under this chunk of urls. If we have several entries with
							 * the exact same URL, that means we'll have several entries in the following list, but
							 * preFetchSearchParameterMaps(..) will only add one parameter to the SQL it generates for
							 * each URL's SP hash value.
							 */
							List<MatchUrlToResolve> combinedChunk = nextUrlChunk.stream()
									.flatMap(cc -> cc.getValue().stream())
									.toList();

							preFetchSearchParameterMaps(
									theRequestDetails,
									theTransactionDetails,
									partitionId,
									combinedChunk,
									theIdsToPreFetchBodiesFor,
									theIdsToPreFetchVersionsFor);
						});
					});
		}
	}

	/**
	 * Given a collection of {@link MatchUrlToResolve} objects, calculates the read
	 * {@link RequestPartitionId} associated with each one and returns a
	 * map of the partition ID to the list of associated match URLs.
	 * <p>
	 * If two different {@link RequestPartitionId} are considered compatible per the
	 * {@link ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService#isCompatiblePartition(RequestPartitionId, RequestPartitionId)}
	 * method, the two partitions are combined into a single {@link RequestPartitionId} object and all
	 * match URLs associated with both will be returned in a single list associated with the
	 * combined {@link RequestPartitionId}.
	 * </p>
	 */
	@Nonnull
	private ListMultimap<RequestPartitionId, MatchUrlToResolve> groupMatchTargetListByPartitionId(
			RequestDetails theRequestDetails,
			List<MatchUrlToResolve> theMatchUrls,
			RequestPartitionId theOuterRequestPartitionId) {
		ListMultimap<RequestPartitionId, MatchUrlToResolve> retVal =
				MultimapBuilder.hashKeys().arrayListValues().build();

		/*
		 * For each Match URL, calculate the request partition and populate a Multimap
		 */
		for (MatchUrlToResolve next : theMatchUrls) {
			RequestPartitionId partition = RequestPartitionId.allPartitions();
			if (myPartitionSettings.isPartitioningEnabled()) {
				try {
					partition = myRequestPartitionHelperSvc.determineReadPartitionForRequestForSearchType(
							theRequestDetails,
							next.myResourceDefinition.getName(),
							next.myMatchUrlSearchMap,
							next.getAssociatedResource());
				} catch (MethodNotAllowedException e) {
					// A pre-fetch-skippable rejection means the patient reference isn't resolvable yet; leave
					// the partition as allPartitions and let the block below settle it. The real compartment
					// is enforced at create time. Demonstrated by
					// PatientIdPartitionInterceptorR4Test#testTransaction_ConditionallyCreatedPatientAndConditionallyCreatedObservation:
					// the Observation's conditional URL cannot be partition-determined before its patient
					// exists, yet the transaction succeeds and both resources land in the patient's compartment.
					if (!(e instanceof PreFetchSkippableMethodNotAllowedException)) {
						throw e;
					}
				}
				if (partition.isAllPartitions() && !myPartitionSettings.isAllPartitionSearchSupported()) {
					// Keep allPartitions when the infrastructure can fan a search out across all partitions, so
					// the pre-fetch can find the match wherever it lives; otherwise pin to the transaction
					// partition to preserve the single-partition guarantee.
					partition = theOuterRequestPartitionId;
				}
			}

			retVal.put(partition, next);
		}

		/*
		 * Try to combine any request partitions which are considered compatible by the
		 * transaction service. We're just using a brute force way to determine this, which
		 * could probably be optimized some, but it's not expected that we'll typically have
		 * many different partitions in the same transaction so it probably doesn't matter
		 * too much.
		 */
		while (true) {
			boolean changes = false;

			List<RequestPartitionId> partitionUds = new ArrayList<>(retVal.keySet());
			for (int indexA = 0; indexA < partitionUds.size(); indexA++) {
				for (int indexB = 0; indexB < partitionUds.size(); indexB++) {
					if (indexA == indexB) {
						continue;
					}

					RequestPartitionId partitionA = partitionUds.get(indexA);
					RequestPartitionId partitionB = partitionUds.get(indexB);
					if (partitionA == null
							|| partitionA.isAllPartitions()
							|| partitionB == null
							|| partitionB.isAllPartitions()) {
						continue;
					}

					if (myHapiTransactionService.isCompatiblePartition(partitionA, partitionB)) {
						changes = true;
						List<MatchUrlToResolve> matchUrlsA = retVal.removeAll(partitionA);
						List<MatchUrlToResolve> matchUrlsB = retVal.removeAll(partitionB);

						RequestPartitionId partitionBoth = partitionA.mergeIds(partitionB);
						List<MatchUrlToResolve> matchUrlsBoth = ListUtils.union(matchUrlsA, matchUrlsB);

						retVal.putAll(partitionBoth, matchUrlsBoth);
						partitionUds.set(indexA, null);
						partitionUds.set(indexB, null);
					}
				}
			}

			if (!changes) {
				break;
			}
		}
		return retVal;
	}

	/**
	 * This method attempts to resolve a collection of conditional URLs that were found
	 * in a FHIR transaction bundle being processed.
	 *
	 * @param theRequestDetails              The active request
	 * @param theTransactionDetails          The active transaction details
	 * @param theRequestPartitionId          The active partition
	 * @param theInputParameters             These are the conditional URLs that will actually be resolved
	 * @param theOutputPidsToLoadBodiesFor   This list will be added to with any resource PIDs that need to be fully
	 *                                       preloaded (i.e. fetch the actual resource body since we're presumably
	 *                                       going to update it and will need to see its current state eventually)
	 * @param theOutputPidsToLoadVersionsFor This list will be added to with any resource PIDs that need to have
	 *                                       their current version resolved. This is used for conditional creates,
	 *                                       where we don't actually care about the body of the resource, only
	 *                                       the version it has (since the version is returned in the response,
	 *                                       and potentially used if we're auto-versioning references).
	 */
	@VisibleForTesting
	public void preFetchSearchParameterMaps(
			RequestDetails theRequestDetails,
			TransactionDetails theTransactionDetails,
			RequestPartitionId theRequestPartitionId,
			List<MatchUrlToResolve> theInputParameters,
			Set<JpaPid> theOutputPidsToLoadBodiesFor,
			Set<JpaPid> theOutputPidsToLoadVersionsFor) {

		Set<Long> systemAndValueHashes = new HashSet<>();
		Set<Long> valueHashes = new HashSet<>();

		IInterceptorBroadcaster compositeBroadcaster =
				CompositeInterceptorBroadcaster.newCompositeBroadcaster(myInterceptorBroadcaster, theRequestDetails);
		boolean hasPreSearchHook = compositeBroadcaster.hasHooks(Pointcut.STORAGE_PRESEARCH_REGISTERED);

		for (MatchUrlToResolve next : theInputParameters) {

			// Interceptor call: STORAGE_PRESEARCH_REGISTERED
			if (hasPreSearchHook) {
				HookParams params = new HookParams();
				params.add(RequestDetails.class, theRequestDetails);
				params.addIfMatchesType(ServletRequestDetails.class, theRequestDetails);
				params.add(RequestPartitionId.class, theRequestPartitionId);
				params.add(SearchParameterMap.class, next.myMatchUrlSearchMap);
				params.add(ICachedSearchDetails.class, new NonPersistedSearch(next.myResourceDefinition.getName()));
				compositeBroadcaster.callHooks(Pointcut.STORAGE_PRESEARCH_REGISTERED, params);
			}

			Collection<List<List<IQueryParameterType>>> values = next.myMatchUrlSearchMap.values();

			/*
			 * Any conditional URLs that consist of a single token parameter are batched
			 * up into a single query against the HFJ_SPIDX_TOKEN table so that we only
			 * perform one SQL query for all of them.
			 *
			 * We could potentially add other patterns in the future, but it's much more
			 * tricky to implement this when there are multiple parameters, and non-token
			 * parameter types aren't often used on their own in conditional URLs. So for
			 * now we handle single-token only, and that's probably good enough.
			 */
			boolean canBeHandledInAggregateQuery = false;

			if (values.size() == 1) {
				List<List<IQueryParameterType>> andList = values.iterator().next();
				if (andList.size() == 1 && andList.get(0).size() == 1) {
					IQueryParameterType param = andList.get(0).get(0);

					if (param instanceof TokenParam tokenParam) {
						canBeHandledInAggregateQuery = buildHashPredicateFromTokenParam(
								tokenParam, theRequestPartitionId, next, systemAndValueHashes, valueHashes);
					}
				}
			}

			if (!canBeHandledInAggregateQuery) {
				Set<JpaPid> matchUrlResults = myMatchResourceUrlService.processMatchUrl(
						next.myRequestUrl,
						next.myResourceDefinition.getImplementingClass(),
						theTransactionDetails,
						theRequestDetails,
						theRequestPartitionId);
				for (JpaPid matchUrlResult : matchUrlResults) {
					handleFoundPreFetchResourceId(
							theTransactionDetails,
							theOutputPidsToLoadBodiesFor,
							theOutputPidsToLoadVersionsFor,
							next,
							matchUrlResult);
				}
			}
		}

		preFetchSearchParameterMapsToken(
				"myHashSystemAndValue",
				systemAndValueHashes,
				theTransactionDetails,
				theRequestPartitionId,
				theInputParameters,
				theOutputPidsToLoadBodiesFor,
				theOutputPidsToLoadVersionsFor);
		preFetchSearchParameterMapsToken(
				"myHashValue",
				valueHashes,
				theTransactionDetails,
				theRequestPartitionId,
				theInputParameters,
				theOutputPidsToLoadBodiesFor,
				theOutputPidsToLoadVersionsFor);

		// For each SP Map which did not return a result, tag it as not found.
		theInputParameters.stream()
				// No matches
				.filter(match -> !match.myResolved)
				.forEach(match -> {
					ourLog.debug("Was unable to match url {} from database", match.myRequestUrl);
					theTransactionDetails.addResolvedMatchUrl(
							myFhirContext, match.myRequestUrl, TransactionDetails.NOT_FOUND);
				});
	}

	/**
	 * Here we do a select against the {@link ResourceIndexedSearchParamToken} table for any rows that have the
	 * specific sys+val or val hashes we know we need to pre-fetch.
	 * <p>
	 * Note that we do a tuple query for only 2 columns in order to ensure that we can get by with only
	 * the data in the index (ie no need to load the actual table rows).
	 */
	public void preFetchSearchParameterMapsToken(
			String theIndexColumnName,
			Set<Long> theHashesForIndexColumn,
			TransactionDetails theTransactionDetails,
			RequestPartitionId theRequestPartitionId,
			List<MatchUrlToResolve> theInputParameters,
			Set<JpaPid> theOutputPidsToLoadFully,
			Set<JpaPid> theOutputPidsToLoadVersionsFor) {
		if (!theHashesForIndexColumn.isEmpty()) {
			ListMultimap<Long, MatchUrlToResolve> hashToSearchMap =
					buildHashToSearchMap(theInputParameters, theIndexColumnName);
			CriteriaBuilder cb = myEntityManager.getCriteriaBuilder();
			CriteriaQuery<Tuple> cq = cb.createTupleQuery();
			Root<ResourceIndexedSearchParamToken> token = cq.from(ResourceIndexedSearchParamToken.class);
			Join<ResourceIndexedSearchParamToken, ResourceTable> resourceTable = token.join("myResource");

			cq.select(cb.tuple(
					token.get("myPartitionIdValue"),
					token.get("myResourcePid"),
					token.get(theIndexColumnName),
					resourceTable.get("myFhirId"),
					resourceTable.get("myResourceType")));

			Predicate masterPredicate;
			if (theHashesForIndexColumn.size() == 1) {
				masterPredicate = cb.equal(
						token.get(theIndexColumnName),
						theHashesForIndexColumn.iterator().next());
			} else {
				masterPredicate = token.get(theIndexColumnName).in(theHashesForIndexColumn);
			}

			if (myPartitionSettings.isPartitioningEnabled()
					&& !myPartitionSettings.isIncludePartitionInSearchHashes()) {
				if (myRequestPartitionHelperSvc.isDefaultPartition(theRequestPartitionId)
						&& myPartitionSettings.getDefaultPartitionId() == null) {
					Predicate partitionIdCriteria = cb.isNull(token.get("myPartitionIdValue"));
					masterPredicate = cb.and(partitionIdCriteria, masterPredicate);
				} else if (!theRequestPartitionId.isAllPartitions()) {
					Predicate partitionIdCriteria =
							token.get("myPartitionIdValue").in(theRequestPartitionId.getPartitionIds());
					masterPredicate = cb.and(partitionIdCriteria, masterPredicate);
				}
			}

			cq.where(masterPredicate);

			TypedQuery<Tuple> query = myEntityManager.createQuery(cq);

			/*
			 * If we have 10 unique conditional URLs we're resolving, each one should
			 * resolve to 0..1 resources if they are valid as conditional URLs. So we would
			 * expect this query to return 0..10 rows, since conditional URLs for all
			 * conditional operations except DELETE (which isn't being applied here) are
			 * only allowed to resolve to 0..1 resources.
			 *
			 * If a conditional URL matches 2+ resources that is an error, and we'll
			 * be throwing an exception below. This limit is here for safety just to
			 * ensure that if someone uses a conditional URL that matches a million resources,
			 * we don't do a super-expensive fetch.
			 */
			query.setMaxResults(theHashesForIndexColumn.size() + 1);

			List<Tuple> results = query.getResultList();

			for (Tuple nextResult : results) {
				Integer nextPartitionId = nextResult.get(0, Integer.class);
				Long nextResourcePid = nextResult.get(1, Long.class);
				Long nextHash = nextResult.get(2, Long.class);
				String idPart = nextResult.get(3, String.class);
				String resourceType = nextResult.get(4, String.class);

				JpaPid pid = JpaPid.fromId(nextResourcePid, nextPartitionId);
				IIdType fhirId = myFhirContext.getVersion().newIdType(resourceType, idPart);
				theTransactionDetails.addResolvedResourceId(fhirId, pid);

				List<MatchUrlToResolve> matchedSearch = hashToSearchMap.get(nextHash);
				matchedSearch.forEach(matchUrl -> {
					ourLog.debug("Matched url {} from database", matchUrl.myRequestUrl);

					handleFoundPreFetchResourceId(
							theTransactionDetails,
							theOutputPidsToLoadFully,
							theOutputPidsToLoadVersionsFor,
							matchUrl,
							pid);
				});
			}
		}
	}

	private void handleFoundPreFetchResourceId(
			TransactionDetails theTransactionDetails,
			Set<JpaPid> theOutputPidsToLoadFully,
			Set<JpaPid> theOutputPidsToLoadVersionsFor,
			MatchUrlToResolve theMatchUrl,
			JpaPid theFoundPid) {
		if (theMatchUrl.myShouldPreFetchResourceBody) {
			theOutputPidsToLoadFully.add(theFoundPid);
		}
		if (theMatchUrl.myShouldPreFetchResourceVersion) {
			theOutputPidsToLoadVersionsFor.add(theFoundPid);
		}
		myMatchResourceUrlService.matchUrlResolved(
				theTransactionDetails,
				theMatchUrl.myResourceDefinition.getName(),
				theMatchUrl.myRequestUrl,
				theFoundPid);
		theTransactionDetails.addResolvedMatchUrl(myFhirContext, theMatchUrl.myRequestUrl, theFoundPid);
		theMatchUrl.setResolved(true);
	}

	/**
	 * Examines a conditional URL, and potentially adds it to either {@literal theOutputIdsToPreFetchBodiesFor}
	 * or {@literal theOutputSearchParameterMapsToResolve}.
	 * <p>
	 * Note that if {@literal theShouldPreFetchResourceBody} is false, then we'll check if a given match
	 * URL resolves to a resource PID, but we won't actually try to load that resource. If we're resolving
	 * a match URL because it's there for a conditional update, we'll eagerly fetch the
	 * actual resource because we need to know its current state in order to update it. However, if
	 * the match URL is from an inline match URL in a resource body, we really only care about
	 * the PID and don't need the body so we don't load it. This does have a security implication, since
	 * it means that the {@link ca.uhn.fhir.interceptor.api.Pointcut#STORAGE_PRESHOW_RESOURCES} pointcut
	 * isn't fired even though the user has resolved the URL (meaning they may be able to test for
	 * the existence of a resource using a match URL). There is a test for this called
	 * {@literal testTransactionCreateInlineMatchUrlWithAuthorizationDenied()}. This security tradeoff
	 * is acceptable since we're only prefetching things with very simple match URLs (nothing with
	 * a reference in it for example) so it's not really possible to doing anything useful with this.
	 * </p>
	 *
	 * @param theTransactionDetails                 The active transaction details, in which cache-answered resolutions are recorded
	 * @param thePartitionId                        The partition ID of the associated resource (can be null)
	 * @param theResourceType                       The resource type associated with the match URL (ie what resource type should it resolve to)
	 * @param theRequestUrl                         The actual match URL, which could be as simple as just parameters or could include the resource type too
	 * @param theShouldPreFetchResourceBody         Should we also fetch the actual resource body, or just figure out the PID associated with it? See the method javadoc above for some context.
	 * @param theOutputIdsToPreFetchBodiesFor       This will be populated with any resource PIDs that need to be pre-fetched
	 * @param theOutputIdsToPreFetchFhirIdsFor
	 * @param theOutputSearchParameterMapsToResolve This will be populated with any {@link SearchParameterMap} instances corresponding to match URLs we need to resolve
	 */
	private void processConditionalUrlForPreFetching(
			TransactionDetails theTransactionDetails,
			RequestPartitionId thePartitionId,
			String theResourceType,
			@Nullable IBaseResource theAssociatedResource,
			String theRequestUrl,
			boolean theShouldPreFetchResourceBody,
			boolean theShouldPreFetchResourceVersion,
			Set<JpaPid> theOutputIdsToPreFetchBodiesFor,
			Set<JpaPid> theOutputIdsToPreFetchFhirIdsFor,
			List<MatchUrlToResolve> theOutputSearchParameterMapsToResolve) {
		JpaPid cachedId =
				myMatchResourceUrlService.processMatchUrlUsingCacheOnly(theResourceType, theRequestUrl, thePartitionId);
		if (cachedId != null) {
			// Record the resolution the same way the live pre-fetch would: consumers of the transaction
			// details' resolved match URLs (the write path's lookup, partition-mode interceptors) must not
			// see a known-matched URL as never-attempted just because it was answered from the cache.
			myMatchResourceUrlService.matchUrlResolved(theTransactionDetails, theResourceType, theRequestUrl, cachedId);
			if (theShouldPreFetchResourceBody) {
				theOutputIdsToPreFetchBodiesFor.add(cachedId);
			} else {
				theOutputIdsToPreFetchFhirIdsFor.add(cachedId);
			}
		} else if (MATCH_URL_PATTERN.matcher(theRequestUrl).find()) {
			RuntimeResourceDefinition resourceDefinition = myFhirContext.getResourceDefinition(theResourceType);
			SearchParameterMap matchUrlSearchMap =
					myMatchUrlService.translateMatchUrl(theRequestUrl, resourceDefinition);
			assert matchUrlSearchMap != null;
			theOutputSearchParameterMapsToResolve.add(new MatchUrlToResolve(
					theRequestUrl,
					theAssociatedResource,
					matchUrlSearchMap,
					resourceDefinition,
					theShouldPreFetchResourceBody,
					theShouldPreFetchResourceVersion));
		}
	}

	/**
	 * Given a token parameter, build the query predicate based on its hash. Uses system and value if both are available, otherwise just value.
	 * If neither are available, it returns null.
	 *
	 * @return Returns {@literal true} if the param was added to one of the output lists
	 */
	private boolean buildHashPredicateFromTokenParam(
			TokenParam theTokenParam,
			RequestPartitionId theRequestPartitionId,
			MatchUrlToResolve theMatchUrl,
			Set<Long> theOutputSysAndValuePredicates,
			Set<Long> theOutputValuePredicates) {
		// Skip the HFJ_SPIDX_TOKEN batch optimization if write to HFJ_SPIDX_TOKEN is suppressed
		if (mySearchParamIndexProviderRegistry != null
				&& mySearchParamIndexProviderRegistry.isBuiltInIndexWriteSuppressed(
						SearchParamIndexRouting.forParamType(RestSearchParameterTypeEnum.TOKEN))) {
			return false;
		}
		if (isNotBlank(theTokenParam.getValue()) && isNotBlank(theTokenParam.getSystem())) {
			theMatchUrl.myHashSystemAndValue = ResourceIndexedSearchParamToken.calculateHashSystemAndValue(
					myPartitionSettings,
					theRequestPartitionId,
					theMatchUrl.myResourceDefinition.getName(),
					theMatchUrl.myMatchUrlSearchMap.keySet().iterator().next(),
					theTokenParam.getSystem(),
					theTokenParam.getValue());
			theOutputSysAndValuePredicates.add(theMatchUrl.myHashSystemAndValue);
			return true;
		} else if (isNotBlank(theTokenParam.getValue())) {
			theMatchUrl.myHashValue = ResourceIndexedSearchParamToken.calculateHashValue(
					myPartitionSettings,
					theRequestPartitionId,
					theMatchUrl.myResourceDefinition.getName(),
					theMatchUrl.myMatchUrlSearchMap.keySet().iterator().next(),
					theTokenParam.getValue());
			theOutputValuePredicates.add(theMatchUrl.myHashValue);
			return true;
		}

		return false;
	}

	private ListMultimap<Long, MatchUrlToResolve> buildHashToSearchMap(
			List<MatchUrlToResolve> searchParameterMapsToResolve, String theIndex) {
		ListMultimap<Long, MatchUrlToResolve> hashToSearch = ArrayListMultimap.create();
		// Build a lookup map so we don't have to iterate over the searches repeatedly.
		for (MatchUrlToResolve nextSearchParameterMap : searchParameterMapsToResolve) {
			if (nextSearchParameterMap.myHashSystemAndValue != null && theIndex.equals("myHashSystemAndValue")) {
				hashToSearch.put(nextSearchParameterMap.myHashSystemAndValue, nextSearchParameterMap);
			}
			if (nextSearchParameterMap.myHashValue != null && theIndex.equals("myHashValue")) {
				hashToSearch.put(nextSearchParameterMap.myHashValue, nextSearchParameterMap);
			}
		}
		return hashToSearch;
	}

	@Override
	protected void flushSession(
			@Nonnull TransactionDetails theTransactionDetails, Map<IIdType, DaoMethodOutcome> theIdToPersistedOutcome) {
		try {
			int insertionCount;
			int updateCount;
			SessionImpl session = myEntityManager.unwrap(SessionImpl.class);
			if (session != null) {
				insertionCount = session.getActionQueue().numberOfInsertions();
				updateCount = session.getActionQueue().numberOfUpdates();
			} else {
				insertionCount = -1;
				updateCount = -1;
			}

			StopWatch sw = new StopWatch();
			myEntityManager.flush();
			ourLog.debug(
					"Session flush took {}ms for {} inserts and {} updates",
					sw.getMillis(),
					insertionCount,
					updateCount);
		} catch (PersistenceException e) {
			if (myHapiFhirHibernateJpaDialect != null) {
				String transactionTypes = createDescriptionOfResourceTypesInBundle(theIdToPersistedOutcome);
				String message = "Error flushing transaction with resource types: " + transactionTypes;
				throw myHapiFhirHibernateJpaDialect.translate(e, message);
			}
			throw e;
		}
	}

	@VisibleForTesting
	public void setIdHelperServiceForUnitTest(IIdHelperService<JpaPid> theIdHelperService) {
		myIdHelperService = theIdHelperService;
	}

	@VisibleForTesting
	public void setApplicationContextForUnitTest(ApplicationContext theAppCtx) {
		myApplicationContext = theAppCtx;
	}

	/**
	 * Creates a description of resource types in the provided bundle, indicating the types of resources
	 * and their counts within the input map. This is intended only to be helpful for troubleshooting, since
	 * it can be helpful to see details about the transaction which failed in the logs.
	 * <p>
	 * Example output: <code>[Patient (x3), Observation (x14)]</code>
	 * </p>
	 *
	 * @param theIdToPersistedOutcome A map where the key is an {@code IIdType} object representing a resource ID
	 *                                and the value is a {@code DaoMethodOutcome} object representing the outcome
	 *                                of the persistence operation for that resource.
	 * @return A string describing the resource types and their respective counts in a formatted list.
	 */
	@Nonnull
	private static String createDescriptionOfResourceTypesInBundle(
			Map<IIdType, DaoMethodOutcome> theIdToPersistedOutcome) {
		TreeMap<String, Integer> types = new TreeMap<>();
		for (IIdType t : theIdToPersistedOutcome.keySet()) {
			if (t != null) {
				String resourceType = t.getResourceType();
				int count = types.getOrDefault(resourceType, 0);
				types.put(resourceType, count + 1);
			}
		}

		StringBuilder typesBuilder = new StringBuilder();
		typesBuilder.append("[");
		for (Iterator<Map.Entry<String, Integer>> iter = types.entrySet().iterator(); iter.hasNext(); ) {
			Map.Entry<String, Integer> entry = iter.next();
			typesBuilder.append(entry.getKey());
			if (entry.getValue() > 1) {
				typesBuilder.append(" (x").append(entry.getValue()).append(")");
			}
			if (iter.hasNext()) {
				typesBuilder.append(", ");
			}
		}
		typesBuilder.append("]");
		return typesBuilder.toString();
	}

	public static class MatchUrlToResolve {

		private final String myRequestUrl;
		private final SearchParameterMap myMatchUrlSearchMap;
		private final RuntimeResourceDefinition myResourceDefinition;
		private final boolean myShouldPreFetchResourceBody;
		private final boolean myShouldPreFetchResourceVersion;
		private final IBaseResource myAssociatedResource;

		public boolean myResolved;
		private Long myHashValue;
		private Long myHashSystemAndValue;

		public MatchUrlToResolve(
				@Nonnull String theRequestUrl,
				@Nullable IBaseResource theAssociatedResource,
				@Nonnull SearchParameterMap theMatchUrlSearchMap,
				@Nonnull RuntimeResourceDefinition theResourceDefinition,
				boolean theShouldPreFetchResourceBody,
				boolean theShouldPreFetchResourceVersion) {
			Validate.notNull(theRequestUrl, "theRequestUrl must not be null");
			Validate.notNull(theMatchUrlSearchMap, "theMatchUrlSearchMap must not be null");
			Validate.notNull(theResourceDefinition, "theResourceDefinition must not be null");
			myAssociatedResource = theAssociatedResource;
			myRequestUrl = theRequestUrl;
			myMatchUrlSearchMap = theMatchUrlSearchMap;
			myResourceDefinition = theResourceDefinition;
			myShouldPreFetchResourceBody = theShouldPreFetchResourceBody;
			myShouldPreFetchResourceVersion = theShouldPreFetchResourceVersion;
		}

		public IBaseResource getAssociatedResource() {
			return myAssociatedResource;
		}

		public void setResolved(boolean theResolved) {
			myResolved = theResolved;
		}
	}

	enum PrefetchReasonEnum {
		/**
		 * The ID is being prefetched because it is the ID in a resource reference
		 * within a resource being updated. In this case, we care whether the resource
		 * is deleted (since you can't reference a deleted resource), but we don't
		 * need to fetch the body since we don't actually care about its contents.
		 */
		REFERENCE_TARGET,
		/**
		 * The ID is being prefetched because it is the ID of a resource being
		 * updated directly by the transaction. In this case we don't care if it's
		 * deleted (since it's fine to update a deleted resource), and we do need
		 * to prefetch the current body so we can tell how it has changed.
		 */
		DIRECT_TARGET
	}
}
