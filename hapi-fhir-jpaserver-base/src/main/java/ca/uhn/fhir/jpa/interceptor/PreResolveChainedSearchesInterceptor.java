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
package ca.uhn.fhir.jpa.interceptor;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.RuntimeSearchParam;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.HookParams;
import ca.uhn.fhir.interceptor.api.IInterceptorBroadcaster;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.search.StorageProcessingMessage;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.model.api.IQueryParameterType;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenOrListParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.rest.server.util.CompositeInterceptorBroadcaster;
import ca.uhn.fhir.rest.server.util.ICachedSearchDetails;
import ca.uhn.fhir.rest.server.util.ISearchParamRegistry;
import jakarta.annotation.Nonnull;
import org.apache.commons.lang3.Validate;
import org.hl7.fhir.instance.model.api.IIdType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.hl7.fhir.r4.model.Patient.SP_IDENTIFIER;

/**
 * DESIGN NOTE: this interceptor repeats decisions of the query builder (which search parameter
 * and index serve a chained parameter), so each such rule must be kept in step here. See #9003.
 */

/// This interceptor looks at searches which combine chained identifier parameters
/// with at least one other parameter, e.g.:
/// `Observation?status=final&subject.identifier=http://foo|123`
/// and pre-resolves the chained identifier parameter(s), so that the search is
/// performed using a direct resource ID search, e.g.
/// `Observation?status=final&subject=Patient/ABC`.
///
/// This should generally improve performance for this kind of search at
/// large-scale, since the resulting query has fewer joins and is therefore
/// easier for the database query planner to execute efficiently.
///
/// In database partition mode, a search whose only parameter is a chained identifier
/// is pre-resolved too, since on a sharded database the chain's join runs across shards.
/// This also covers conditional operations, whose match URLs are resolved as searches.
///
/// The identifier is looked up against the reference's target type when it has only one,
/// against each target type when it has a few and none of them is Patient, and against
/// Patient alone when Patient is one of a few targets. When the lookup checked every
/// possible target type and found nothing, the search is marked to return nothing
/// (see [SearchParameterMap#setReturnNothing()]) and no query is run. A Patient-only
/// lookup that finds nothing leaves the chain in place, since another target type may
/// still match.
///
/// When references may cross partitions, the lookup searches all partitions. Chains are not
/// pre-resolved when contained resources are indexed, since a contained target has no ID to
/// resolve to, or when the chain is served by an uplifted refchain, which needs no join.
/// A parameter that is an active search parameter with a dotted code (e.g. `claimresponse.identifier`)
/// is not pre-resolved either, since it is not a chain.
///
/// @since 8.14.0
@Interceptor
public class PreResolveChainedSearchesInterceptor {

	/**
	 * Use a very high order because other listeners on the same pointcut
	 * could potentially widen the results.
	 * This resolution will terminate querying if nothing is returned.
	 * Don't use max_value_ so test can listen on this hook and check the results of
	 * *this* interceptor.
	 */
	private static final int STORAGE_PRESEARCH_EXECUTED_ORDER = Integer.MAX_VALUE - 100;

	enum PreResolveStatus {
		/**
		 * When all resource identifiers are resolved to resource ids
		 */
		RESOLVED,
		/**
		 * All the resource identifiers were resolved, but
		 * there are no resource ids that match anything.
		 * Only true if the search was exhaustive on all resource types
		 * referenced by the identifiers
		 */
		MATCHES_NOTHING,
		/**
		 * The chain can't be replaced, so the search runs with it as written: either the
		 * lookups returned too many resource ids to pre-resolve, or a lookup that wasn't
		 * exhaustive (Patient only) found nothing, so another target type may still match.
		 */
		NOT_RESOLVED;
	}

	record PreResolution(PreResolveStatus status, List<String> referenceIds) {}

	public static final int IDENTIFIER_CAP = 100;
	/**
	 * The number of targets assumed to be "small" for performance reasons
	 */
	public static final int SMALL_TARGET_CAP = 20;
	/**
	 * Chains on references with fewer target (resource) types than this, none of them Patient, are pre-resolved.
	 * Each type is one lookup, so at or above this the chain is left for the database to join.
	 */
	public static final int MULTIPLE_TARGET_TYPE_CAP = 10;

	private final ISearchParamRegistry mySearchParamRegistry;
	private final FhirContext myContext;
	private final DaoRegistry myDaoRegistry;
	private final IInterceptorService myInterceptorService;

	private final PartitionSettings myPartitionSettings;
	private final JpaStorageSettings myStorageSettings;

	/**
	 * Constructor
	 */
	public PreResolveChainedSearchesInterceptor(
			@Nonnull FhirContext theContext,
			@Nonnull IInterceptorService theInterceptorService,
			@Nonnull ISearchParamRegistry theSearchParamRegistry,
			@Nonnull DaoRegistry theDaoRegistry,
			@Nonnull PartitionSettings thePartitionSettings,
			@Nonnull JpaStorageSettings theStorageSettings) {
		Validate.notNull(theContext, "theContext must not be null");
		Validate.notNull(theSearchParamRegistry, "theSearchParamRegistry must not be null");
		Validate.notNull(theDaoRegistry, "theDaoRegistry must not be null");
		Validate.notNull(theInterceptorService, "theInterceptorService must not be null");
		Validate.notNull(thePartitionSettings, "Partition settings must not be null");
		Validate.notNull(theStorageSettings, "Storage settings must not be null");

		myContext = theContext;
		mySearchParamRegistry = theSearchParamRegistry;
		myDaoRegistry = theDaoRegistry;
		myInterceptorService = theInterceptorService;
		myPartitionSettings = thePartitionSettings;
		myStorageSettings = theStorageSettings;
	}

	@Hook(value = Pointcut.STORAGE_PRESEARCH_EXECUTED, order = STORAGE_PRESEARCH_EXECUTED_ORDER)
	void preResolveChainedSearches(
			ICachedSearchDetails theSearchDetails,
			SearchParameterMap theParamMap,
			RequestDetails theRequestDetails,
			RequestPartitionId theRequestPartitionId) {
		// With contained resource indexing, a chain also matches contained resources, which have no ID to resolve to
		boolean preResolve = !myStorageSettings.isIndexOnContainedResources()
				&& (theParamMap.size() >= 2 || myPartitionSettings.isDatabasePartitionMode());
		if (!preResolve) {
			return;
		}

		IInterceptorBroadcaster compositeBroker =
				CompositeInterceptorBroadcaster.newCompositeBroadcaster(myInterceptorService, theRequestDetails);

		boolean intermediateQueryMatchedNothing = false;
		for (Map.Entry<String, List<List<IQueryParameterType>>> paramAndList : theParamMap.entrySet()) {
			String paramName = paramAndList.getKey();
			for (List<IQueryParameterType> paramOrList : paramAndList.getValue()) {

				if (!paramOrList.isEmpty()
						&& paramOrList.get(0) instanceof ReferenceParam firstParam
						&& SP_IDENTIFIER.equals(firstParam.getChain())) {

					if (isUpliftedRefchain(theSearchDetails.getResourceType(), paramName, firstParam.getChain())) {
						// the chain is already searched on the source resource's own index, without a join
						continue;
					}

					if (hasSearchParameterWithDottedCode(
							theSearchDetails.getResourceType(), paramName, firstParam.getChain())) {
						// the search uses that search parameter, not the chain
						continue;
					}

					Set<TokenParam> tokens = new HashSet<>();
					Set<String> targetResourceTypes =
							extractTargetResourceTypes(theSearchDetails, paramOrList, paramName, tokens);

					if (targetResourceTypes != null) {
						if (targetResourceTypes.size() == 1) {
							/*
							 * If the chained parameter can only resolve to a single target type, try to
							 * pre-resolve it
							 */
							PreResolution resolution = lookupIdentifiers(
									theRequestDetails,
									compositeBroker,
									tokens,
									targetResourceTypes,
									paramName,
									firstParam.getChain(),
									theRequestPartitionId,
									true);
							switch (resolution.status()) {
								case RESOLVED -> replaceWithReferences(paramOrList, resolution.referenceIds());
								case MATCHES_NOTHING -> intermediateQueryMatchedNothing = true;
								case NOT_RESOLVED -> {
									// no resolution; search must continue as written
								}
							}
						} else if (targetResourceTypes.size() < SMALL_TARGET_CAP
								&& targetResourceTypes.contains("Patient")) {
							/*
							 * If the list of target resource types is small enough, and includes Patient, we'll check if the identifiers
							 * can be resolved as Patient identifiers. We do this because in most real-world cases, parameters like
							 * Encounter?subject.identifier will be using Patient identifiers almost always. If the pre-resolution
							 * fails to find any matches, it leaves the parameters alone so that the regular matching algorithm
							 * (which will match all types) will fire instead.
							 *
							 * This does have one drawback- If a request like Observation?subject.identifier=http://foo|123 is made, and the
							 * given identifier matches multiple types (e.g. the same identifier is used by both a Patient and a Group, and there
							 * is a separate Observation with each one as a subject, we'll only end up pre-resolving the Patient and the Observation
							 * pointing to the group will be missed. But this is such an incredibly rare scenario that the benefits still
							 * seem worth it.
							 *
							 * Note, search is "non-exhaustive" here as a result.
							 */
							PreResolution resolution = lookupIdentifiers(
									theRequestDetails,
									compositeBroker,
									tokens,
									Set.of("Patient"),
									paramName,
									firstParam.getChain(),
									theRequestPartitionId,
									false);
							switch (resolution.status()) {
								case RESOLVED -> replaceWithReferences(paramOrList, resolution.referenceIds());
								case MATCHES_NOTHING -> intermediateQueryMatchedNothing = true;
								case NOT_RESOLVED -> {
									// no resolution; search must continue as written
								}
							}
						} else if (targetResourceTypes.size() < MULTIPLE_TARGET_TYPE_CAP) {
							/*
							 * If the chained parameter can resolve to a few types, none of them Patient
							 * (e.g. Observation?based-on.identifier), try each of them
							 */
							PreResolution resolution = lookupIdentifiers(
									theRequestDetails,
									compositeBroker,
									tokens,
									targetResourceTypes,
									paramName,
									firstParam.getChain(),
									theRequestPartitionId,
									true);
							switch (resolution.status()) {
								case RESOLVED -> replaceWithReferences(paramOrList, resolution.referenceIds());
								case MATCHES_NOTHING -> intermediateQueryMatchedNothing = true;
								case NOT_RESOLVED -> {
									// no resolution; search must continue as written
								}
							}
						}
					}
				}

				if (intermediateQueryMatchedNothing) {
					break;
				}
			}

			if (intermediateQueryMatchedNothing) {
				break;
			}
		}

		// Set the result at the end
		// to avoid concurrent map altering errors
		if (intermediateQueryMatchedNothing) {
			theParamMap.setReturnNothing();
		}
	}

	private Set<String> extractTargetResourceTypes(
			ICachedSearchDetails theSearchDetails,
			List<IQueryParameterType> paramOrList,
			String paramName,
			Set<TokenParam> tokens) {
		Set<String> targetResourceTypes = null;
		for (IQueryParameterType param : paramOrList) {
			if (param instanceof ReferenceParam refParam) {
				Validate.isTrue("identifier".equals(refParam.getChain()));

				String resourceType = refParam.getResourceType();
				if (isNotBlank(resourceType)) {
					targetResourceTypes = Set.of(resourceType);
				} else {
					RuntimeSearchParam sourceParam = mySearchParamRegistry.getActiveSearchParam(
							theSearchDetails.getResourceType(),
							paramName,
							ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH);
					if (sourceParam == null) {
						break;
					}
					targetResourceTypes = sourceParam.getTargets();
					if (targetResourceTypes.isEmpty() || targetResourceTypes.size() > 100) {
						targetResourceTypes = null;
						break;
					}
				}

				TokenParam token = new TokenParam();
				token.setValueAsQueryToken(myContext, refParam.getChain(), null, refParam.getValue());
				tokens.add(token);
			}
		}
		return targetResourceTypes;
	}

	/**
	 * Resolves the resource references via lookup.
	 * No mutation of inputs occurs
	 * @param theRequestDetails request details object
	 * @param theInterceptorBroadcaster the interceptor broadcaster
	 * @param theTokensToPreResolve the set of identifiers to resolve
	 * @param theTargetResourceTypes the resources types identifiers are referencing
	 * @param theTopLevelParameterName the parameter name
	 * @param theChainedParameterName the chained parameter name
	 * @param theRequestPartitionId the partition id
	 * @param theSearchIsExhaustive whether or not this search will find everything
	 * @return a PreResolution result specifying the resolution status as well as the
	 * 				list of resolved ids.
	 */
	private PreResolution lookupIdentifiers(
			RequestDetails theRequestDetails,
			IInterceptorBroadcaster theInterceptorBroadcaster,
			Set<TokenParam> theTokensToPreResolve,
			Set<String> theTargetResourceTypes,
			String theTopLevelParameterName,
			String theChainedParameterName,
			RequestPartitionId theRequestPartitionId,
			boolean theSearchIsExhaustive) {
		// There is no guarantee that identifiers are unique to a single patient. In order
		// to avoid unbounded queries, we put an arbitrary limit on the number that we'll
		// pre-resolve.
		int searchResultLimit = theTokensToPreResolve.size() + IDENTIFIER_CAP;

		// The lookup uses the containing search's partition, unless references may cross partitions,
		// in which case a target can be in any partition
		SystemRequestDetails srd = new SystemRequestDetails();
		srd.setRequestPartitionId(
				myPartitionSettings.isAllowUnqualifiedCrossPartitionReference()
						? RequestPartitionId.allPartitions()
						: theRequestPartitionId);

		List<IIdType> nextRoundResourceIds = new ArrayList<>();
		for (String targetResourceType : theTargetResourceTypes) {
			if (theTargetResourceTypes.size() > 1 && !isChainSearchable(targetResourceType, theChainedParameterName)) {
				// No resource of this type can match the chain
				continue;
			}
			IFhirResourceDao<?> dao = myDaoRegistry.getResourceDao(targetResourceType);

			SearchParameterMap paramMap = new SearchParameterMap();
			paramMap.setLoadSynchronousUpTo(searchResultLimit - nextRoundResourceIds.size());
			paramMap.add(theChainedParameterName, new TokenOrListParam(theTokensToPreResolve));

			nextRoundResourceIds.addAll(dao.searchForResourceIds(paramMap, srd));
			if (nextRoundResourceIds.size() >= searchResultLimit) {
				break;
			}
		}

		boolean tooMany = nextRoundResourceIds.size() >= searchResultLimit;

		PreResolveStatus status;
		List<String> referenceIds;
		/*
		 * Cases:
		 * 1 too many matches (regardless of resources being looked at) -> we didn't resolve everything
		 * 2 no matches and we're looking at all resource types -> nothing matches
		 * 3 no matches and we're only looking at some resource types -> we didn't resolve everything
		 * 					(there could be other resources linked through the chain; we just don't know)
		 * 4 not too many matches and looking at all resource types -> everything is resolved
		 */
		if (tooMany) {
			// 1
			status = PreResolveStatus.NOT_RESOLVED;
			referenceIds = List.of();
		} else if (nextRoundResourceIds.isEmpty()) {
			// 2 & 3
			status = theSearchIsExhaustive ? PreResolveStatus.MATCHES_NOTHING : PreResolveStatus.NOT_RESOLVED;
			referenceIds = List.of();
		} else {
			// 4
			status = PreResolveStatus.RESOLVED;
			referenceIds = nextRoundResourceIds.stream()
					.map(id -> id.toUnqualifiedVersionless().getValue())
					.distinct()
					.toList();
		}

		// logging
		String targetTypes = String.join(", ", theTargetResourceTypes);
		if (nextRoundResourceIds.isEmpty()) {
			firePerformanceLoggingAtInfoLevel(
					theRequestDetails,
					theInterceptorBroadcaster,
					() -> "Unwrapping chained search parameter[" + theTopLevelParameterName + "."
							+ theChainedParameterName + "] did not find any matching results for " + targetTypes
							+ " targets");
		} else if (nextRoundResourceIds.size() >= searchResultLimit) {
			firePerformanceLoggingAtInfoLevel(
					theRequestDetails,
					theInterceptorBroadcaster,
					() -> "Unwrapping chained search parameter[" + theTopLevelParameterName + "."
							+ theChainedParameterName + "] found too many matching results for " + targetTypes
							+ " targets (>= " + searchResultLimit + ")");
			nextRoundResourceIds.clear();
		} else {
			firePerformanceLoggingAtInfoLevel(
					theRequestDetails,
					theInterceptorBroadcaster,
					() -> "Pre-resolved " + nextRoundResourceIds.size()
							+ " resource IDs to unwrap chained search parameter[" + theTopLevelParameterName + "."
							+ theChainedParameterName + "]");
		}
		// end logging

		return new PreResolution(status, referenceIds);
	}

	/**
	 * Whether the chain is searched through an uplifted refchain, which indexes the target's value on the source
	 * resource itself.
	 */
	private boolean isUpliftedRefchain(String theResourceType, String theParamName, String theChain) {
		if (!myStorageSettings.isIndexOnUpliftedRefchains()) {
			return false;
		}
		RuntimeSearchParam param = mySearchParamRegistry.getActiveSearchParam(
				theResourceType, theParamName, ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH);
		return param != null && param.hasUpliftRefchain(theChain);
	}

	/**
	 * Whether an active search parameter has the full dotted code of the parameter and its chain, e.g.
	 * {@literal claimresponse.identifier}.
	 */
	private boolean hasSearchParameterWithDottedCode(String theResourceType, String theParamName, String theChain) {
		return mySearchParamRegistry.getActiveSearchParam(
						theResourceType,
						theParamName + "." + theChain,
						ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH)
				!= null;
	}

	/**
	 * Replaces chained params with the resource references.
	 */
	private void replaceWithReferences(List<IQueryParameterType> theParameterOrList, List<String> theReferenceIds) {
		theParameterOrList.clear();
		theReferenceIds.stream().map(ReferenceParam::new).forEach(theParameterOrList::add);
	}

	private boolean isChainSearchable(String theResourceType, String theChainedParameterName) {
		return myDaoRegistry.isResourceTypeSupported(theResourceType)
				&& mySearchParamRegistry.getActiveSearchParam(
								theResourceType,
								theChainedParameterName,
								ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH)
						!= null;
	}

	private static void firePerformanceLoggingAtInfoLevel(
			RequestDetails theRequestDetails,
			IInterceptorBroadcaster theCompositeBroker,
			Supplier<String> theMessageSupplier) {
		theCompositeBroker.ifHasCallHooks(Pointcut.JPA_PERFTRACE_INFO, () -> {
			StorageProcessingMessage message = new StorageProcessingMessage();
			message.setMessage(theMessageSupplier.get());
			return new HookParams()
					.add(RequestDetails.class, theRequestDetails)
					.addIfMatchesType(ServletRequestDetails.class, theRequestDetails)
					.add(StorageProcessingMessage.class, message);
		});
	}
}
