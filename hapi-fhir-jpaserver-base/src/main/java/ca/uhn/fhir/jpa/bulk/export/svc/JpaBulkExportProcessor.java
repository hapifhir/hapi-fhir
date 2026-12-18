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
package ca.uhn.fhir.jpa.bulk.export.svc;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.RuntimeResourceDefinition;
import ca.uhn.fhir.context.RuntimeSearchParam;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.api.svc.IIdHelperService;
import ca.uhn.fhir.jpa.api.svc.ResolveIdentityMode;
import ca.uhn.fhir.jpa.bulk.export.api.IBulkExportProcessor;
import ca.uhn.fhir.jpa.bulk.export.model.ExportPIDIteratorParameters;
import ca.uhn.fhir.jpa.dao.IResultIterator;
import ca.uhn.fhir.jpa.dao.ISearchBuilder;
import ca.uhn.fhir.jpa.dao.SearchBuilderFactory;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.search.SearchBuilderLoadIncludesParameters;
import ca.uhn.fhir.jpa.model.search.SearchRuntimeDetails;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.util.QueryChunker;
import ca.uhn.fhir.mdm.svc.MdmExpandersHolder;
import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.model.primitive.IdDt;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.api.server.bulk.BulkExportJobParameters;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.HasOrListParam;
import ca.uhn.fhir.rest.param.HasParam;
import ca.uhn.fhir.rest.param.ReferenceOrListParam;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.rest.param.TokenOrListParam;
import ca.uhn.fhir.rest.server.util.ISearchParamRegistry;
import ca.uhn.fhir.util.Logs;
import ca.uhn.fhir.util.SearchParameterUtil;
import ca.uhn.fhir.util.TaskChunker;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import org.apache.commons.lang3.Validate;
import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseReference;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static ca.uhn.fhir.rest.api.Constants.PARAM_ID;

public class JpaBulkExportProcessor implements IBulkExportProcessor<JpaPid> {
	private static final Logger ourLog = LoggerFactory.getLogger(JpaBulkExportProcessor.class);

	public static final int QUERY_CHUNK_SIZE = 100;
	public static final List<String> PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES =
			List.of("Practitioner", "Organization");

	private FhirContext myContext;
	private BulkExportHelperService myBulkExportHelperSvc;
	private JpaStorageSettings myStorageSettings;
	private DaoRegistry myDaoRegistry;
	protected SearchBuilderFactory<JpaPid> mySearchBuilderFactory;
	private IIdHelperService<JpaPid> myIdHelperService;
	private EntityManager myEntityManager;
	private IHapiTransactionService myHapiTransactionService;
	private ISearchParamRegistry mySearchParamRegistry;
	private MdmExpandersHolder myMdmExpandersHolder;
	private final PartitionSettings myPartitionSettings;
	private final IRequestPartitionHelperSvc myRequestPartitionHelperSvc;

	/**
	 * @deprecated Use {@link #JpaBulkExportProcessor(FhirContext, BulkExportHelperService, JpaStorageSettings, DaoRegistry, SearchBuilderFactory, IIdHelperService, EntityManager, IHapiTransactionService, ISearchParamRegistry, MdmExpandersHolder, PartitionSettings, IRequestPartitionHelperSvc)},
	 * without which Organizations and Practitioners referenced across partitions are not exported
	 */
	@Deprecated(since = "9.2.0", forRemoval = true)
	public JpaBulkExportProcessor(
			FhirContext theContext,
			BulkExportHelperService theBulkExportHelperSvc,
			JpaStorageSettings theStorageSettings,
			DaoRegistry theDaoRegistry,
			SearchBuilderFactory<JpaPid> theSearchBuilderFactory,
			IIdHelperService<JpaPid> theIdHelperService,
			EntityManager theEntityManager,
			IHapiTransactionService theHapiTransactionService,
			ISearchParamRegistry theSearchParamRegistry,
			MdmExpandersHolder theMdmExpandersHolder) {
		this(
				theContext,
				theBulkExportHelperSvc,
				theStorageSettings,
				theDaoRegistry,
				theSearchBuilderFactory,
				theIdHelperService,
				theEntityManager,
				theHapiTransactionService,
				theSearchParamRegistry,
				theMdmExpandersHolder,
				null,
				null);
	}

	@Autowired
	public JpaBulkExportProcessor(
			FhirContext theContext,
			BulkExportHelperService theBulkExportHelperSvc,
			JpaStorageSettings theStorageSettings,
			DaoRegistry theDaoRegistry,
			SearchBuilderFactory<JpaPid> theSearchBuilderFactory,
			IIdHelperService<JpaPid> theIdHelperService,
			EntityManager theEntityManager,
			IHapiTransactionService theHapiTransactionService,
			ISearchParamRegistry theSearchParamRegistry,
			MdmExpandersHolder theMdmExpandersHolder,
			@Nullable PartitionSettings thePartitionSettings,
			@Nullable IRequestPartitionHelperSvc theRequestPartitionHelperSvc) {
		myPartitionSettings = thePartitionSettings;
		myRequestPartitionHelperSvc = theRequestPartitionHelperSvc;
		myContext = theContext;
		myBulkExportHelperSvc = theBulkExportHelperSvc;
		myStorageSettings = theStorageSettings;
		myDaoRegistry = theDaoRegistry;
		mySearchBuilderFactory = theSearchBuilderFactory;
		myIdHelperService = theIdHelperService;
		myEntityManager = theEntityManager;
		myHapiTransactionService = theHapiTransactionService;
		mySearchParamRegistry = theSearchParamRegistry;
		myMdmExpandersHolder = theMdmExpandersHolder;
	}

	@Override
	public Iterator<JpaPid> getResourcePidIterator(ExportPIDIteratorParameters theParams) {
		return myHapiTransactionService
				.withRequest(theParams.getRequestDetails())
				.withRequestPartitionId(theParams.getPartitionIdOrAllPartitions())
				.readOnly()
				.execute(() -> {
					String resourceType = theParams.getResourceType();
					String jobId = theParams.getInstanceId();
					String chunkId = theParams.getChunkId();
					RuntimeResourceDefinition def = myContext.getResourceDefinition(resourceType);

					Collection<JpaPid> pids;
					if (theParams.getExportStyle() == BulkExportJobParameters.ExportStyle.PATIENT) {
						ExportPidsInternalParams params = new ExportPidsInternalParams();
						params.setExportPidsInternalParams(theParams)
								.setJobId(jobId)
								.setChunkId(chunkId)
								.setRuntimeResourceDefinition(def);
						pids = getPidsForPatientStyleExport(params);
					} else if (theParams.getExportStyle() == BulkExportJobParameters.ExportStyle.GROUP) {
						pids = getPidsForGroupStyleExport(theParams, resourceType, def);
					} else {
						pids = getPidsForSystemStyleExport(theParams, jobId, chunkId, def);
					}

					ourLog.debug("Finished expanding resource pids to export, size is {}", pids.size());
					return pids.iterator();
				});
	}

	@SuppressWarnings("unchecked")
	private LinkedHashSet<JpaPid> getPidsForPatientStyleExport(ExportPidsInternalParams theInternalParams)
			throws IOException {
		LinkedHashSet<JpaPid> pids = new LinkedHashSet<>();

		Set<String> expandedPatientIds = getPatientSetForPatientExport(theInternalParams.getExportPidIteratorParams());

		if (theInternalParams.getResourceType().equalsIgnoreCase("Patient")) {
			// If we are in a patient-style export, and finding PIDs of patients, we don't need to bother with checking
			// compartment membership, we can simply perform the searches.
			List<SearchParameterMap> maps = myBulkExportHelperSvc.createSearchParameterMapsForResourceType(
					theInternalParams.getRuntimeResourceDefinition(),
					theInternalParams.getExportPidIteratorParams(),
					true);
			for (SearchParameterMap map : maps) {
				ExportPidsInternalParams copyParams = theInternalParams.copy();
				copyParams.setPids(pids);
				copyParams.setMap(map);
				copyParams.setExpandedPatientIds(expandedPatientIds);

				validateAndEvaluateSearch(copyParams);
			}
		} else {
			Set<String> patientSearchParams =
					getPatientActiveSearchParamsForResourceType(theInternalParams.getResourceType());
			for (String patientSearchParam : patientSearchParams) {
				// Rebuild maps per iteration: validateAndEvaluateSearch mutates each map by adding the patient
				// compartment search param, and reusing a mutated map on the next iteration trips HAPI-0796.
				List<SearchParameterMap> maps = myBulkExportHelperSvc.createSearchParameterMapsForResourceType(
						theInternalParams.getRuntimeResourceDefinition(),
						theInternalParams.getExportPidIteratorParams(),
						true);
				for (SearchParameterMap map : maps) {
					ExportPidsInternalParams copyParams = theInternalParams.copy();
					copyParams
							.setPids(pids)
							.setMap(map)
							.setExpandedPatientIds(expandedPatientIds)
							.setPatientSearchParam(patientSearchParam);
					validateAndEvaluateSearch(copyParams);
				}
			}
		}
		return pids;
	}

	private void validateAndEvaluateSearch(ExportPidsInternalParams theInternalParams) throws IOException {
		ExportPIDIteratorParameters theParams = theInternalParams.getExportPidIteratorParams();
		String resourceType = theParams.getResourceType();
		String theJobId = theInternalParams.getJobId();
		String theChunkId = theInternalParams.getChunkId();
		String patientSearchParam = theInternalParams.getPatientSearchParam();
		SearchParameterMap map = theInternalParams.getMap();
		Set<String> expandedPatientIds = theInternalParams.getExpandedPatientIds();
		LinkedHashSet<JpaPid> pids = theInternalParams.getPids();
		RequestPartitionId partitionId =
				theInternalParams.getExportPidIteratorParams().getPartitionIdOrAllPartitions();

		// Ensure users did not monkey with the patient compartment search parameter.
		validateSearchParametersForPatient(map, theParams);

		ISearchBuilder<JpaPid> searchBuilder = getSearchBuilderForResourceType(theParams.getResourceType());

		filterBySpecificPatient(expandedPatientIds, resourceType, patientSearchParam, map);

		SearchRuntimeDetails searchRuntime = new SearchRuntimeDetails(theJobId);

		Logs.getBatchTroubleshootingLog()
				.atInfo()
				.setMessage("Executing query for bulk export job[{}] chunk[{}]: {}{}")
				.addArgument(theJobId)
				.addArgument(theChunkId)
				.addArgument(resourceType)
				.addArgument(map.toNormalizedQueryString())
				.log();

		try (IResultIterator<JpaPid> resultIterator =
				searchBuilder.createQuery(map, searchRuntime, theParams.getRequestDetails(), partitionId)) {
			int pidCount = 0;
			while (resultIterator.hasNext()) {
				if (pidCount % 10000 == 0) {
					Logs.getBatchTroubleshootingLog()
							.atDebug()
							.setMessage("Bulk export job[{}] chunk[{}] has loaded {} pids")
							.addArgument(theJobId)
							.addArgument(theChunkId)
							.addArgument(pidCount)
							.log();
				}
				pidCount++;
				pids.add(resultIterator.next());
			}
		}
	}

	private void filterBySpecificPatient(
			Set<String> theExpandedPatientIds, String resourceType, String patientSearchParam, SearchParameterMap map) {
		if (resourceType.equalsIgnoreCase("Patient")) {
			if (theExpandedPatientIds != null) {
				ReferenceOrListParam referenceOrListParam =
						makeReferenceOrListParam(new ArrayList<>(theExpandedPatientIds));
				map.add(PARAM_ID, referenceOrListParam);
			}
		} else {
			if (theExpandedPatientIds != null) {
				ReferenceOrListParam referenceOrListParam =
						makeReferenceOrListParam(new ArrayList<>(theExpandedPatientIds));
				map.add(patientSearchParam, referenceOrListParam);
			} else {
				map.add(patientSearchParam, new ReferenceParam().setMissing(false));
			}
		}
	}

	@Nonnull
	private ReferenceOrListParam makeReferenceOrListParam(@Nonnull List<String> thePatientIds) {
		final ReferenceOrListParam referenceOrListParam = new ReferenceOrListParam();
		thePatientIds.forEach(patientId -> referenceOrListParam.addOr(new ReferenceParam(patientId)));
		return referenceOrListParam;
	}

	@SuppressWarnings("unchecked")
	private LinkedHashSet<JpaPid> getPidsForSystemStyleExport(
			ExportPIDIteratorParameters theParams, String theJobId, String theChunkId, RuntimeResourceDefinition theDef)
			throws IOException {
		LinkedHashSet<JpaPid> pids = new LinkedHashSet<>();
		// System
		List<SearchParameterMap> maps =
				myBulkExportHelperSvc.createSearchParameterMapsForResourceType(theDef, theParams, true);
		ISearchBuilder<JpaPid> searchBuilder = getSearchBuilderForResourceType(theParams.getResourceType());

		for (SearchParameterMap map : maps) {
			Logs.getBatchTroubleshootingLog()
					.atDebug()
					.setMessage("Executing query for bulk export job[{}] chunk[{}]: {}")
					.addArgument(theJobId)
					.addArgument(theChunkId)
					.addArgument(map.toNormalizedQueryString());

			// requires a transaction
			try (IResultIterator<JpaPid> resultIterator = searchBuilder.createQuery(
					map, new SearchRuntimeDetails(theJobId), null, theParams.getPartitionIdOrAllPartitions())) {
				int pidCount = 0;
				while (resultIterator.hasNext()) {
					if (pidCount % 10000 == 0) {
						Logs.getBatchTroubleshootingLog()
								.debug(
										"Bulk export job[{}] chunk[{}] has loaded {} pids",
										theJobId,
										theChunkId,
										pidCount);
					}
					pidCount++;
					pids.add(resultIterator.next());
				}
			}
		}
		return pids;
	}

	private Collection<JpaPid> getPidsForGroupStyleExport(
			ExportPIDIteratorParameters theParams, String theResourceType, RuntimeResourceDefinition theDef) {
		Collection<JpaPid> pids;

		if (theResourceType.equalsIgnoreCase("Patient")) {
			pids = translatePatientIdsToPids(theParams, true);
		} else if (theResourceType.equalsIgnoreCase("Group")) {
			pids = getSingletonGroupList(theParams);
		} else {
			pids = getRelatedResourceTypePids(theParams, theDef);
		}
		return pids;
	}

	private LinkedHashSet<JpaPid> getRelatedResourceTypePids(
			ExportPIDIteratorParameters theParams, RuntimeResourceDefinition theDef) {
		LinkedHashSet<JpaPid> pids = new LinkedHashSet<>();
		// Check if the patient compartment search parameter is active to enable export of this resource
		RuntimeSearchParam activeSearchParam =
				getActivePatientSearchParamForCurrentResourceType(theParams.getResourceType());
		if (activeSearchParam != null) {
			List<JpaPid> expandedMemberResourceIds = translatePatientIdsToPids(theParams, false);
			Logs.getBatchTroubleshootingLog()
					.debug("{} has been expanded to members:[{}]", theParams.getGroupId(), expandedMemberResourceIds);

			// for each patient pid ->
			//	search for the target resources, with their correct patient references, chunked.
			// The results will be jammed into myReadPids
			TaskChunker.chunk(expandedMemberResourceIds, QUERY_CHUNK_SIZE, idChunk -> {
				try {
					queryResourceTypeWithReferencesToPatients(pids, idChunk, theParams, theDef);
				} catch (IOException ex) {
					// we will never see this;
					// SearchBuilder#QueryIterator does not (nor can ever) throw
					// an IOException... but Java requires the check,
					// so we'll put a log here (just in the off chance)
					ourLog.error("Couldn't close query iterator ", ex);
					throw new RuntimeException(Msg.code(2346) + "Couldn't close query iterator", ex);
				}
			});
		} else {
			ourLog.warn(
					"No active patient compartment search parameter(s) for resource type {}",
					theParams.getResourceType());
		}
		return pids;
	}

	@Nonnull
	private List<JpaPid> translatePatientIdsToPids(
			ExportPIDIteratorParameters theParams, boolean theConsiderDateRange) {
		RequestPartitionId partitionId = theParams.getPartitionIdOrAllPartitions();
		List<IIdType> patientIds;

		if (theConsiderDateRange && (theParams.getStartDate() != null || theParams.getEndDate() != null)) {
			patientIds = new ArrayList<>(theParams.getPatientIds().size());
			QueryChunker.chunk(theParams.getPatientIds(), QUERY_CHUNK_SIZE, patientIdsChunk -> {
				SearchParameterMap map = new SearchParameterMap();
				map.setLoadSynchronous(true);
				map.add(
						IAnyResource.SP_RES_ID,
						new TokenOrListParam(null, theParams.getPatientIds().toArray(new String[0])));
				map.setLastUpdated(new DateRangeParam(theParams.getStartDate(), theParams.getEndDate()));
				List<IIdType> chunkPatientIds = myDaoRegistry
						.getResourceDao("Patient")
						.searchForResourceIds(
								map,
								SystemRequestDetails.forRequestPartitionId(theParams.getPartitionIdOrAllPartitions()));
				patientIds.addAll(chunkPatientIds);
			});
		} else {
			patientIds = theParams.getPatientIds().stream()
					.map(t -> myContext.getVersion().newIdType(t))
					.toList();
		}

		return myIdHelperService.resolveResourcePids(
				partitionId, patientIds, ResolveIdentityMode.excludeDeleted().cacheOk());
	}

	private List<JpaPid> getSingletonGroupList(ExportPIDIteratorParameters theParams) {
		RequestPartitionId partitionId = theParams.getPartitionIdOrAllPartitions();
		IBaseResource group = myDaoRegistry
				.getResourceDao("Group")
				.read(new IdDt(theParams.getGroupId()), SystemRequestDetails.forRequestPartitionId(partitionId));
		JpaPid pidOrNull = myIdHelperService.getPidOrNull(partitionId, group);
		List<JpaPid> pids = new ArrayList<>(1);
		pids.add(pidOrNull);
		return pids;
	}

	/**
	 * Get a ISearchBuilder for the given resource type.
	 */
	protected ISearchBuilder<JpaPid> getSearchBuilderForResourceType(String theResourceType) {
		RuntimeResourceDefinition def = myContext.getResourceDefinition(theResourceType);
		Class<? extends IBaseResource> typeClass = def.getImplementingClass();
		return mySearchBuilderFactory.newSearchBuilder(theResourceType, typeClass);
	}

	protected RuntimeSearchParam getPatientSearchParamForCurrentResourceType(String theResourceType) {
		RuntimeSearchParam searchParam = null;
		Optional<RuntimeSearchParam> onlyPatientSearchParamForResourceType =
				SearchParameterUtil.getOnlyPatientSearchParamForResourceType(myContext, theResourceType);
		if (onlyPatientSearchParamForResourceType.isPresent()) {
			searchParam = onlyPatientSearchParamForResourceType.get();
		}
		return searchParam;
	}

	/**
	 * Note: This is only used for the V2 job
	 */
	@Override
	public void expandMdmResources(List<IBaseResource> theResources) {
		for (IBaseResource resource : theResources) {
			if (!PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES.contains(resource.fhirType())) {
				myMdmExpandersHolder.getBulkExportMDMResourceExpanderInstance().annotateResource(resource);
			}
		}
	}

	/**
	 * For Patient
	 **/
	private RuntimeSearchParam validateSearchParametersForPatient(
			SearchParameterMap expandedSpMap, ExportPIDIteratorParameters theParams) {
		RuntimeSearchParam runtimeSearchParam =
				getPatientSearchParamForCurrentResourceType(theParams.getResourceType());
		if (expandedSpMap.get(runtimeSearchParam.getName()) != null) {
			throw new IllegalArgumentException(Msg.code(796)
					+ String.format(
							"Patient Bulk Export manually modifies the Search Parameter called [%s], so you may not include this search parameter in your _typeFilter!",
							runtimeSearchParam.getName()));
		}
		return runtimeSearchParam;
	}

	/**
	 * for group exports
	 **/
	private void validateSearchParametersForGroup(SearchParameterMap expandedSpMap, String theResourceType) {
		// we only validate for certain types
		if (!PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES.contains(theResourceType)) {
			RuntimeSearchParam runtimeSearchParam = getPatientSearchParamForCurrentResourceType(theResourceType);
			if (expandedSpMap.get(runtimeSearchParam.getName()) != null) {
				throw new IllegalArgumentException(Msg.code(792)
						+ String.format(
								"Group Bulk Export manually modifies the Search Parameter called [%s], so you may not include this search parameter in your _typeFilter!",
								runtimeSearchParam.getName()));
			}
		}
	}

	/**
	 * Given the local myGroupId, perform an expansion to retrieve all resource IDs of member patients.
	 * If myMdmEnabled is set to true, we also expand into MDM-matched patients.
	 *
	 * @param theParameters - export parameters containing group ID and MDM flag
	 * @return a Set of resource IDs representing all member patients
	 */
	@Override
	public Set<String> getPatientSetForGroupExport(ExportPIDIteratorParameters theParameters) {

		Set<String> members = getMembersFromGroup(theParameters);
		ourLog.debug(
				"Group with ID [{}] has {} members, member IDs: {}",
				theParameters.getGroupId(),
				members.size(),
				members);

		if (theParameters.isExpandMdm()) {
			RequestPartitionId partitionId = theParameters.getPartitionIdOrAllPartitions();

			Set<JpaPid> singlePatientExpandedSet = myMdmExpandersHolder
					.getBulkExportMDMResourceExpanderInstance()
					.expandGroup(theParameters.getGroupId(), partitionId);

			Set<String> resourceIds = myIdHelperService.translatePidsToFhirResourceIds(singlePatientExpandedSet);
			members.addAll(resourceIds);

			ourLog.atDebug()
					.setMessage("Group with ID [{}] has been expanded to {} members, member JpaIds: {}")
					.addArgument(theParameters.getGroupId())
					.addArgument(singlePatientExpandedSet.size())
					.addArgument(singlePatientExpandedSet)
					.log();
		}

		return members;
	}

	@Override
	public Set<String> getPatientSetForPatientExport(ExportPIDIteratorParameters theParams) {
		if (theParams.hasExpandedPatientIdsForPatientExport()) {
			ourLog.debug(
					"Using cached expanded patient ID set with {} patients",
					theParams.getExpandedPatientIdsForPatientExport().size());
			return theParams.getExpandedPatientIdsForPatientExport();
		} else {
			return computeAndCachePatientIdForPatientExport(theParams);
		}
	}

	/**
	 * Expands patient IDs for Patient-style bulk export.
	 * If MDM expansion is enabled, expands each patient to include their MDM-linked patients.
	 *
	 * CACHING: Results are cached in theParams.myExpandedPatientIdsForPatientExport to avoid redundant expansion
	 * across multiple resource type iterations.
	 *
	 * @param theParams - export parameters containing patient IDs and MDM flag
	 * @return HashSet of String patient IDs for all patients (original + MDM-expanded)
	 *
	 * Created by Claude 4.5 Sonnet
	 */
	private Set<String> computeAndCachePatientIdForPatientExport(ExportPIDIteratorParameters theParams) {
		HashSet<String> expandedPatientIds = new HashSet<>();

		List<String> patientIds = theParams.getPatientIds();

		if (patientIds == null || patientIds.isEmpty()) {
			return expandedPatientIds;
		}

		expandedPatientIds.addAll(patientIds);

		RequestPartitionId partitionId = theParams.getPartitionIdOrAllPartitions();

		if (theParams.isExpandMdm()) {
			ourLog.debug("MDM expansion enabled - expanding {} patients", patientIds.size());

			for (String patientId : patientIds) {

				Set<String> mdmExpandedIds = myHapiTransactionService
						.withSystemRequest()
						.withRequestPartitionId(partitionId)
						.execute(() -> myMdmExpandersHolder
								.getBulkExportMDMResourceExpanderInstance()
								.expandPatient(patientId, partitionId));
				expandedPatientIds.addAll(mdmExpandedIds);
			}
		}

		ourLog.debug("Patient expansion resulted in {} total patient IDs", expandedPatientIds.size());

		theParams.setExpandedPatientIdsForPatientExport(expandedPatientIds);

		return expandedPatientIds;
	}

	/**
	 * Given the parameters, find all members' patient references in the group
	 *
	 * @return A list of strings representing the Patient IDs of the members (e.g. ["P1", "P2", "P3"]
	 */
	private Set<String> getMembersFromGroup(ExportPIDIteratorParameters theParameters) {
		Validate.notBlank(theParameters.getGroupId(), "Group ID must be specified");
		Set<String> retVal = new HashSet<>();

		String groupIdString = theParameters.getGroupId();
		IIdType groupId = myContext.getVersion().newIdType(groupIdString);

		IFhirResourceDao groupDap = myDaoRegistry.getResourceDao("Group");
		IBaseResource group = groupDap.read(
				groupId, SystemRequestDetails.forRequestPartitionId(theParameters.getPartitionIdOrAllPartitions()));

		List<IBaseReference> references = myContext.newTerser().getValues(group, "member.entity", IBaseReference.class);
		for (IBaseReference reference : references) {
			if ("Patient".equals(reference.getReferenceElement().getResourceType())) {
				if (reference.getReferenceElement().hasIdPart()) {
					retVal.add(reference
							.getReferenceElement()
							.toUnqualifiedVersionless()
							.getValue());
				}
			}
		}

		return retVal;
	}

	// gets all the resources related to each patient provided in the list of thePatientPids
	private void queryResourceTypeWithReferencesToPatients(
			Set<JpaPid> theReadPids,
			List<JpaPid> thePatientPids,
			ExportPIDIteratorParameters theParams,
			RuntimeResourceDefinition theDef)
			throws IOException {

		// Convert Resource Persistent IDs to actual client IDs.
		Set<JpaPid> pidSet = new HashSet<>(thePatientPids);
		Set<String> patientIds = myIdHelperService.translatePidsToFhirResourceIds(pidSet);

		// Build SP map
		// First, inject the _typeFilters and _since from the export job
		List<SearchParameterMap> expandedSpMaps =
				myBulkExportHelperSvc.createSearchParameterMapsForResourceType(theDef, theParams, true);
		for (SearchParameterMap expandedSpMap : expandedSpMaps) {

			// Since we are in a bulk job, we have to ensure the user didn't jam in a patient search param, since we
			// need to manually set that.
			validateSearchParametersForGroup(expandedSpMap, theParams.getResourceType());

			// Fetch and cache a search builder for this resource type
			// filter by ResourceType
			ISearchBuilder<JpaPid> searchBuilder = getSearchBuilderForResourceType(theParams.getResourceType());

			// Now, further filter the query with patient references defined by the chunk of IDs we have.
			// filter by PatientIds
			if (PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES.contains(theParams.getResourceType())) {
				filterSearchByHasParam(patientIds, expandedSpMap, theParams);
			} else {
				filterSearchByResourceIds(patientIds, expandedSpMap, theParams);
			}

			// Execute query and all found pids to our local iterator.
			RequestPartitionId partitionId = getPartitionIdForResourcesPatientRefersTo(theParams);
			try (IResultIterator<JpaPid> resultIterator = searchBuilder.createQuery(
					expandedSpMap,
					new SearchRuntimeDetails(theParams.getInstanceId()),
					theParams.getRequestDetails(),
					partitionId)) {
				while (resultIterator.hasNext()) {
					theReadPids.add(resultIterator.next());
				}
			}

			// Construct our Includes filter
			// We use this to recursively fetch resources of interest
			// (but should only request those the user has requested/can see)
			Set<Include> includes = new HashSet<>();
			for (String resourceType : theParams.getRequestedResourceTypes()) {
				includes.add(new Include(resourceType + ":*", true));
			}

			SystemRequestDetails requestDetails =
					SystemRequestDetails.forRequestPartitionId(theParams.getPartitionIdOrAllPartitions());
			SearchBuilderLoadIncludesParameters<JpaPid> loadIncludesParameters =
					new SearchBuilderLoadIncludesParameters<>();
			loadIncludesParameters.setFhirContext(myContext);
			loadIncludesParameters.setMatches(theReadPids);
			loadIncludesParameters.setEntityManager(myEntityManager);
			loadIncludesParameters.setRequestDetails(requestDetails);
			loadIncludesParameters.setIncludeFilters(includes);
			loadIncludesParameters.setReverseMode(false);
			loadIncludesParameters.setLastUpdated(expandedSpMap.getLastUpdated());
			loadIncludesParameters.setSearchIdOrDescription(theParams.getInstanceId());
			loadIncludesParameters.setDesiredResourceTypes(theParams.getRequestedResourceTypes());
			ISearchBuilder.FetchedIncludes<JpaPid> includeIds = searchBuilder.loadIncludes(loadIncludesParameters);

			// gets rid of the Patient duplicates
			theReadPids.addAll(includeIds.pids().stream()
					.filter(id -> !id.getResourceType().equals("Patient"))
					.collect(Collectors.toSet()));
		}
	}

	/**
	 * The work package partition holds the Patients. Organizations and Practitioners they reference
	 * can be in other partitions when cross-partition references are allowed.
	 */
	private RequestPartitionId getPartitionIdForResourcesPatientRefersTo(ExportPIDIteratorParameters theParams) {
		RequestPartitionId partitionId = theParams.getPartitionIdOrAllPartitions();
		if (!PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES.contains(theParams.getResourceType())
				|| myPartitionSettings == null
				|| myRequestPartitionHelperSvc == null
				|| !myPartitionSettings.isAllowUnqualifiedCrossPartitionReference()) {
			return partitionId;
		}
		return myRequestPartitionHelperSvc
				.determineReadPartitionForRequestForSearchType(
						theParams.getRequestDetails(), theParams.getResourceType())
				.mergeIds(partitionId);
	}

	private RuntimeSearchParam getActivePatientSearchParamForCurrentResourceType(String theResourceType) {
		String activeSearchParamName = "";
		String resourceToCheck = theResourceType;
		if (!PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES.contains(theResourceType)) {
			activeSearchParamName =
					getPatientSearchParamForCurrentResourceType(theResourceType).getName();
		} else if ("Practitioner".equalsIgnoreCase(theResourceType)) {
			resourceToCheck = "Patient";
			activeSearchParamName = "general-practitioner";
		} else if ("Organization".equalsIgnoreCase(theResourceType)) {
			resourceToCheck = "Patient";
			activeSearchParamName = "organization";
		}
		return mySearchParamRegistry.getActiveSearchParam(
				resourceToCheck, activeSearchParamName, ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH);
	}

	/**
	 * Must not be called for resources types listed in PATIENT_BULK_EXPORT_FORWARD_REFERENCE_RESOURCE_TYPES
	 *
	 * @param idChunk
	 * @param expandedSpMap
	 * @param theParams
	 */
	private void filterSearchByResourceIds(
			Set<String> idChunk, SearchParameterMap expandedSpMap, ExportPIDIteratorParameters theParams) {
		ReferenceOrListParam orList = new ReferenceOrListParam();
		idChunk.forEach(id -> orList.add(new ReferenceParam(id)));
		RuntimeSearchParam patientSearchParamForCurrentResourceType =
				getPatientSearchParamForCurrentResourceType(theParams.getResourceType());
		expandedSpMap.add(patientSearchParamForCurrentResourceType.getName(), orList);
	}

	/**
	 * @param idChunk
	 * @param expandedSpMap
	 */
	private void filterSearchByHasParam(
			Set<String> idChunk, SearchParameterMap expandedSpMap, ExportPIDIteratorParameters theParams) {
		HasOrListParam hasOrListParam = new HasOrListParam();
		idChunk.stream().forEach(id -> hasOrListParam.addOr(buildHasParam(id, theParams.getResourceType())));
		expandedSpMap.add("_has", hasOrListParam);
	}

	private HasParam buildHasParam(String theResourceId, String theResourceType) {
		if ("Practitioner".equalsIgnoreCase(theResourceType)) {
			return new HasParam("Patient", "general-practitioner", "_id", theResourceId);
		} else if ("Organization".equalsIgnoreCase(theResourceType)) {
			return new HasParam("Patient", "organization", "_id", theResourceId);
		} else {
			throw new IllegalArgumentException(
					Msg.code(2077) + " We can't handle forward references onto type " + theResourceType);
		}
	}

	private Set<String> getPatientActiveSearchParamsForResourceType(String theResourceType) {
		Set<String> allPatientSearchParams =
				SearchParameterUtil.getPatientSearchParamsForResourceType(myContext, theResourceType);

		// Only consider the search params that are active
		Set<String> patientSearchParams = allPatientSearchParams.stream()
				.filter(s -> mySearchParamRegistry.hasActiveSearchParam(
						theResourceType, s, ISearchParamRegistry.SearchParamLookupContextEnum.SEARCH))
				.collect(Collectors.toSet());

		if (patientSearchParams.isEmpty()) {
			String errorMessage = String.format(
					"Resource type [%s] is not eligible for this type of export, as it contains no active patient compartment search parameters.",
					theResourceType);
			throw new IllegalArgumentException(Msg.code(2817) + errorMessage);
		}
		return patientSearchParams;
	}

	private static class ExportPidsInternalParams {

		private ExportPIDIteratorParameters myExportPidIteratorParams;
		private String myJobId;
		private String myChunkId;
		private String myPatientSearchParam;
		private SearchParameterMap myMap;
		private Set<String> myExpandedPatientIds;
		private LinkedHashSet<JpaPid> myPids;
		private RuntimeResourceDefinition myRuntimeResourceDefinition;

		public ExportPidsInternalParams copy() {
			ExportPidsInternalParams params = new ExportPidsInternalParams();
			params.setPids(myPids);
			params.setJobId(myJobId);
			params.setMap(myMap);
			params.setExportPidsInternalParams(myExportPidIteratorParams);
			params.setChunkId(myChunkId);
			params.setExpandedPatientIds(myExpandedPatientIds);
			params.setRuntimeResourceDefinition(myRuntimeResourceDefinition);
			params.setPatientSearchParam(myPatientSearchParam);

			return params;
		}

		public ExportPIDIteratorParameters getExportPidIteratorParams() {
			return myExportPidIteratorParams;
		}

		public ExportPidsInternalParams setExportPidsInternalParams(ExportPIDIteratorParameters theParams) {
			myExportPidIteratorParams = theParams;
			return this;
		}

		public String getResourceType() {
			return myRuntimeResourceDefinition.getName();
		}

		public String getJobId() {
			return myJobId;
		}

		public ExportPidsInternalParams setJobId(String theJobId) {
			myJobId = theJobId;
			return this;
		}

		public String getChunkId() {
			return myChunkId;
		}

		public ExportPidsInternalParams setChunkId(String theChunkId) {
			myChunkId = theChunkId;
			return this;
		}

		public String getPatientSearchParam() {
			return myPatientSearchParam;
		}

		public ExportPidsInternalParams setPatientSearchParam(String thePatientSearchParam) {
			myPatientSearchParam = thePatientSearchParam;
			return this;
		}

		public SearchParameterMap getMap() {
			return myMap;
		}

		public ExportPidsInternalParams setMap(SearchParameterMap theMap) {
			myMap = theMap;
			return this;
		}

		public Set<String> getExpandedPatientIds() {
			return myExpandedPatientIds;
		}

		public ExportPidsInternalParams setExpandedPatientIds(Set<String> theExpandedPatientIds) {
			myExpandedPatientIds = theExpandedPatientIds;
			return this;
		}

		public LinkedHashSet<JpaPid> getPids() {
			return myPids;
		}

		public ExportPidsInternalParams setPids(LinkedHashSet<JpaPid> thePids) {
			myPids = thePids;
			return this;
		}

		public RuntimeResourceDefinition getRuntimeResourceDefinition() {
			return myRuntimeResourceDefinition;
		}

		public ExportPidsInternalParams setRuntimeResourceDefinition(
				RuntimeResourceDefinition theRuntimeResourceDefinition) {
			myRuntimeResourceDefinition = theRuntimeResourceDefinition;
			return this;
		}
	}
}
