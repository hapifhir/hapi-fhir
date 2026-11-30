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
package ca.uhn.fhir.jpa.term;

import ca.uhn.fhir.batch2.api.IJobCoordinator;
import ca.uhn.fhir.batch2.api.IJobPersistence;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.JobInstanceStartRequest;
import ca.uhn.fhir.batch2.model.StatusEnum;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.TerminologyConstants;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetCleanupParameters;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetJobAppCtx;
import ca.uhn.fhir.jpa.batch2.jobs.term.valueset.preexpand.PreExpandValueSetParameters;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetConceptDao;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetConceptDesignationDao;
import ca.uhn.fhir.jpa.dao.data.ITermValueSetDao;
import ca.uhn.fhir.jpa.dao.tx.HapiTransactionService;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConcept;
import ca.uhn.fhir.jpa.entity.TermValueSetConceptDesignation;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.entity.PartitionablePartitionId;
import ca.uhn.fhir.jpa.model.entity.ResourceIndexedSearchParamUri;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.term.api.ITermReadSvc;
import ca.uhn.fhir.jpa.term.api.ITermValueSetStorageSvc;
import ca.uhn.fhir.jpa.util.QueryChunker;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ca.uhn.fhir.util.IntCounter;
import ca.uhn.fhir.util.StopWatch;
import ca.uhn.fhir.util.UrlUtil;
import ca.uhn.fhir.util.ValidateUtil;
import ca.uhn.hapi.converters.canonical.VersionCanonicalizer;
import com.google.common.collect.Iterables;
import com.google.common.collect.MultimapBuilder;
import com.google.common.collect.SetMultimap;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.apache.commons.lang3.Validate;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.ValueSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.transaction.annotation.Propagation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static ca.uhn.fhir.jpa.term.TermReadSvcImpl.isPlaceholder;
import static org.apache.commons.lang3.ObjectUtils.getIfNull;
import static org.apache.commons.lang3.StringUtils.defaultIfBlank;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

public class TermValueSetStorageSvcImpl implements ITermValueSetStorageSvc {
	public static final String INTENDED_VERSION_ID_NULL = "(null)";
	private static final Logger ourLog = LoggerFactory.getLogger(TermValueSetStorageSvcImpl.class);
	private static final int RUNNING_JOBS_PAGE_SIZE = 100;

	@Autowired
	private JpaStorageSettings myStorageSettings;

	@Autowired
	private FhirContext myContext;

	@Autowired
	private ITermReadSvc myTermReadSvc;

	@Autowired
	private EntityManager myEntityManager;

	@Autowired
	private ITermValueSetDao myTermValueSetDao;

	@Autowired
	private ITermValueSetConceptDao myTermValueSetConceptDao;

	@Autowired
	private ITermValueSetConceptDesignationDao myTermValueSetConceptDesignationDao;

	@Autowired
	private IHapiTransactionService myTxService;

	@Autowired
	private ApplicationContext myApplicationContext;

	@Autowired
	private IJobCoordinator myJobCoordinator;

	/**
	 * Lazy because the batch2 configuration autowires the bean that it declares: resolving it while this service is
	 * being created can close a circular dependency.
	 */
	@Lazy
	@Autowired
	private IJobPersistence myJobPersistence;

	@Autowired
	private PartitionSettings myPartitionSettings;

	private IValidationSupport myValidationSupport;

	@Deprecated(since = "9.2.0", forRemoval = true)
	@Nonnull
	@Override
	public String startStagingVersion(@Nonnull String theUrl, @Nullable String theVersion) {
		return startStagingVersion(theUrl, theVersion, UUID.randomUUID().toString());
	}

	@Nonnull
	@Override
	public String startStagingVersion(
			@Nonnull String theUrl, @Nullable String theVersion, @Nonnull String theStagingVersionId) {
		Validate.notBlank(theStagingVersionId, "theStagingVersionId must not be blank");

		return myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			Optional<TermValueSet> existingStagingValueSet = fetchTermValueSetOpt(theUrl, theStagingVersionId);
			if (existingStagingValueSet.isPresent() && isStagingVersion(existingStagingValueSet.get())) {
				ourLog.atInfo()
						.setMessage("Reusing staging version for ValueSet Url[{}] Version[{}] with staging version: {}")
						.addArgument(theUrl)
						.addArgument(theVersion)
						.addArgument(theStagingVersionId)
						.log();
				return theStagingVersionId;
			}

			TermValueSet valueSet = fetchTermValueSet(theUrl, theVersion);
			valueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.EXPANSION_IN_PROGRESS);
			valueSet.setExpansionError(null);
			valueSet.setExpansionTimestamp(null);
			myTermValueSetDao.save(valueSet);

			TermValueSet stagingValueSet = new TermValueSet();
			stagingValueSet.setPartitionId(valueSet.getPartitionId());
			stagingValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.EXPANSION_IN_PROGRESS);
			stagingValueSet.setUrl(valueSet.getUrl());
			stagingValueSet.setVersion(theStagingVersionId);
			stagingValueSet.setName(valueSet.getName());
			stagingValueSet.setIntendedVersionId(getIfNull(theVersion, INTENDED_VERSION_ID_NULL));
			stagingValueSet.setResource(valueSet.getResource());
			myTermValueSetDao.save(stagingValueSet);

			ourLog.atInfo()
					.setMessage("Starting staging version for ValueSet Url[{}] Version[{}] with staging version: {}")
					.addArgument(valueSet.getUrl())
					.addArgument(valueSet.getVersion())
					.addArgument(theStagingVersionId)
					.log();

			return theStagingVersionId;
		});
	}

	@Nonnull
	@Override
	public UploadStatistics addConceptsToExpansion(@Nonnull ValueSet theDelta, int theStartingOrder) {
		StopWatch sw = new StopWatch();
		UploadStatistics statistics = new UploadStatistics();
		String url = theDelta.getUrl();
		String version = theDelta.getVersion();

		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			FlattenedValueSet flattenedValueSet = flattenValueSet(theDelta);
			IntCounter order = new IntCounter(theStartingOrder);
			Map<SystemAndCode, TermValueSetConcept> codeToStorageConcept = new HashMap<>();

			TermValueSet termValueSet = fetchTermValueSet(url, version);

			statistics.setTarget(termValueSet.getResource().getIdDt());

			/*
			 * Concepts
			 */
			for (UrlUtil.CanonicalUrlParts system :
					flattenedValueSet.systemToCodes().keySet()) {

				Map<String, TermValueSetConcept> codeToExistingConcept =
						fetchExistingConcepts(system, flattenedValueSet, termValueSet);
				Set<Integer> existingOrders = codeToExistingConcept.values().stream()
						.map(TermValueSetConcept::getOrder)
						.collect(Collectors.toSet());

				Set<ValueSet.ValueSetExpansionContainsComponent> conceptsToAdd =
						flattenedValueSet.systemToConcepts().get(system);
				for (ValueSet.ValueSetExpansionContainsComponent conceptToAdd : conceptsToAdd) {
					storeConcept(
							conceptToAdd,
							termValueSet,
							order,
							existingOrders,
							statistics,
							codeToExistingConcept,
							codeToStorageConcept);
				}
			}
		});

		updateValueSetStatisticsWithPessimisticLock(url, version, statistics);

		ourLog.atInfo()
				.setMessage("Added to ValueSet URL[{}] Version[{}] in {}: {}")
				.addArgument(url)
				.addArgument(version)
				.addArgument(sw)
				.addArgument(statistics)
				.log();

		return statistics;
	}

	private void storeConcept(
			ValueSet.ValueSetExpansionContainsComponent theConceptToAdd,
			TermValueSet theTargetTermValueSet,
			IntCounter theOrderCounter,
			Set<Integer> theExistingOrderMap,
			UploadStatistics theStatisticsToPopulate,
			Map<String, TermValueSetConcept> theCodeToExistingConceptMap,
			Map<SystemAndCode, TermValueSetConcept> theCodeToStorageConceptMap) {
		boolean shouldSave = false;
		TermValueSetConcept storageConcept = theCodeToExistingConceptMap.get(theConceptToAdd.getCode());
		if (storageConcept == null) {
			storageConcept = new TermValueSetConcept();
			storageConcept.setCode(theConceptToAdd.getCode());
			storageConcept.setDisplay(theConceptToAdd.getDisplay());
			storageConcept.setSystem(theConceptToAdd.getSystem());
			storageConcept.setSystemVersion(theConceptToAdd.getVersion());
			storageConcept.setValueSet(theTargetTermValueSet);

			while (theExistingOrderMap.contains(theOrderCounter.get())) {
				theOrderCounter.increment();
			}
			storageConcept.setOrder(theOrderCounter.getAndIncrement());

			theStatisticsToPopulate.incrementConceptsAddedCount();

			ourLog.atTrace()
					.setMessage("Added Concept[{}] to ValueSet[{}] with order: {}")
					.addArgument(storageConcept.getCode())
					.addArgument(theTargetTermValueSet.getUrl())
					.addArgument(storageConcept.getOrder())
					.log();
			shouldSave = true;
		}

		if (isNotBlank(theConceptToAdd.getDisplay())
				&& !theConceptToAdd.getDisplay().equals(storageConcept.getDisplay())) {
			storageConcept.setDisplay(theConceptToAdd.getDisplay());
			shouldSave = true;
		}

		Extension sourceConceptPidExtension =
				theConceptToAdd.getExtensionByUrl(TerminologyConstants.EXTENSION_SOURCE_CONCEPT_PID);
		if (sourceConceptPidExtension != null) {
			Long sourceConceptPid = ((DecimalType) sourceConceptPidExtension.getValue())
					.getValue()
					.longValue();
			if (!sourceConceptPid.equals(storageConcept.getSourceConceptPid())) {
				storageConcept.setSourceConceptPid(sourceConceptPid);
				shouldSave = true;
			}
		}

		String directParentPids =
				theConceptToAdd.getExtensionString(TerminologyConstants.EXTENSION_SOURCE_CONCEPT_DIRECT_PARENT_PIDS);
		if (isNotBlank(directParentPids)
				&& !directParentPids.equals(storageConcept.getSourceConceptDirectParentPids())) {
			storageConcept.setSourceConceptDirectParentPids(directParentPids);
			shouldSave = true;
		}

		if (shouldSave) {
			storageConcept = myTermValueSetConceptDao.save(storageConcept);
		}

		SystemAndCode systemAndCode =
				new SystemAndCode(theConceptToAdd.getSystem(), theConceptToAdd.getVersion(), theConceptToAdd.getCode());
		theCodeToStorageConceptMap.put(systemAndCode, storageConcept);

		if (!theConceptToAdd.getDesignation().isEmpty()) {
			Set<LanguageAndDesignation> existingDesignations = storageConcept.getDesignations().stream()
					.map(t ->
							new LanguageAndDesignation(t.getLanguage(), t.getValue(), t.getUseSystem(), t.getUseCode()))
					.collect(Collectors.toSet());
			for (ValueSet.ConceptReferenceDesignationComponent designationToAdd : theConceptToAdd.getDesignation()) {
				if (!existingDesignations.contains(new LanguageAndDesignation(
						designationToAdd.getLanguage(),
						designationToAdd.getValue(),
						designationToAdd.getUse().getSystem(),
						designationToAdd.getUse().getCode()))) {

					TermValueSetConceptDesignation designation = new TermValueSetConceptDesignation();
					designation.setPartitionId(storageConcept.getPartitionId());
					designation.setConcept(storageConcept);
					designation.setValueSet(theTargetTermValueSet);
					designation.setLanguage(designationToAdd.getLanguage());
					designation.setValue(designationToAdd.getValue());
					designation.setUseSystem(designationToAdd.getUse().getSystem());
					designation.setUseCode(designationToAdd.getUse().getCode());
					designation.setUseDisplay(designationToAdd.getUse().getDisplay());

					theStatisticsToPopulate.incrementDesignationsAddedCount();
					myTermValueSetConceptDesignationDao.save(designation);
				}
			}
		}
	}

	@Nonnull
	@Override
	public UploadStatistics removeConceptsFromExpansion(ValueSet theDelta) {
		StopWatch sw = new StopWatch();
		UploadStatistics statistics = new UploadStatistics();

		String url = theDelta.getUrl();
		String version = theDelta.getVersion();

		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			TermValueSet termValueSet = fetchTermValueSet(url, version);
			FlattenedValueSet flattenedValueSet = flattenValueSet(theDelta);
			statistics.setTarget(termValueSet.getResource().getIdDt());

			for (UrlUtil.CanonicalUrlParts system :
					flattenedValueSet.systemToCodes().keySet()) {

				Map<String, TermValueSetConcept> codeToExistingConcept =
						fetchExistingConcepts(system, flattenedValueSet, termValueSet);
				String excludeVersion = system.versionId().orElse(null);
				for (TermValueSetConcept next : codeToExistingConcept.values()) {
					if (TermReadSvcUtil.excludeAppliesToVersion(excludeVersion, next.getSystemVersion())) {
						deleteConceptAndChildren(next, statistics);
					}
				}
			}
		});

		updateValueSetStatisticsWithPessimisticLock(url, version, statistics);

		ourLog.atInfo()
				.setMessage("Removed from ValueSet URL[{}] Version[{}] in {}: {}")
				.addArgument(url)
				.addArgument(version)
				.addArgument(sw)
				.addArgument(statistics)
				.log();

		return statistics;
	}

	@Override
	public void activateStagingVersion(String theValueSetUrl, String theStagingVersionId) {
		String versionToDelete = myTxService
				.withSystemRequestOnDefaultPartition()
				.execute(() -> {
					TermValueSet stagingValueSet = fetchTermValueSet(theValueSetUrl, theStagingVersionId);
					if (stagingValueSet.getIntendedVersionId() == null) {
						throw new InvalidRequestException(Msg.code(2988) + "ValueSet URL[" + theValueSetUrl
								+ "] Version[" + theStagingVersionId + "] is not a staging version");
					}

					/*
					 * A CodeSystem update while this pre-expansion ran invalidated the staging copy and deleted
					 * its concepts. Activating it would replace the expansion of any newer pre-expansion, so it is
					 * deleted instead.
					 */
					if (stagingValueSet.getExpansionStatus()
							!= TermValueSetPreExpansionStatusEnum.EXPANSION_IN_PROGRESS) {
						ourLog.info(
								"Not activating staging version {} of ValueSet[url={}] because it was invalidated while it was expanded",
								theStagingVersionId,
								theValueSetUrl);
						return theStagingVersionId;
					}

					String intendedVersion = stagingValueSet.getIntendedVersionId();
					if (intendedVersion.equals(INTENDED_VERSION_ID_NULL)) {
						intendedVersion = null;
					}

					TermValueSet currentValueSet = fetchTermValueSet(theValueSetUrl, intendedVersion);
					String temporaryVersion = currentValueSet.getVersion() + "_" + UUID.randomUUID();
					currentValueSet.setVersion(temporaryVersion);
					myTermValueSetDao.saveAndFlush(currentValueSet);

					stagingValueSet.setExpansionTimestamp(new Date());
					stagingValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.EXPANDED);
					stagingValueSet.setVersion(intendedVersion);
					myTermValueSetDao.saveAndFlush(stagingValueSet);

					return temporaryVersion;
				});

		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			ourLog.atInfo()
					.setMessage("Deleting former version of ValueSet[url={}, version={}]")
					.addArgument(theValueSetUrl)
					.addArgument(versionToDelete)
					.log();

			TermValueSet valueSet = fetchTermValueSet(theValueSetUrl, versionToDelete);
			deleteTermValueSet(valueSet);
		});
	}

	@Override
	public void dropStagingVersion(String theUrl, String theVersion) {
		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			dropStagingVersion(fetchTermValueSet(theUrl, theVersion));
		});
	}

	@Override
	public boolean dropStagingVersionIfExists(@Nonnull String theUrl, @Nonnull String theStagingVersionId) {
		if (isBlank(theStagingVersionId)) {
			// A blank version would address the live row of a ValueSet that has no version
			return false;
		}

		return myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			// Locked, so that the row cannot become the live one while its concepts are being deleted
			Optional<TermValueSet> valueSet = fetchAndLockTermValueSetOpt(theUrl, theStagingVersionId);
			valueSet.ifPresent(this::dropStagingVersion);
			return valueSet.isPresent();
		});
	}

	private void dropStagingVersion(TermValueSet theValueSet) {
		HapiTransactionService.requireTransaction();

		if (!isStagingVersion(theValueSet)) {
			throw new InvalidRequestException(
					Msg.code(2989) + "Cannot drop staging version of ValueSet[url=" + theValueSet.getUrl()
							+ ", version=" + theValueSet.getVersion() + "] because it is not a staging version");
		}

		deleteTermValueSet(theValueSet);
	}

	/**
	 * A staging version has an intended version and a version of its own that differs from it. The intended
	 * version alone does not identify one, because {@link #activateStagingVersion(String, String)} renames
	 * the staging version to its intended version and keeps the intended version. The live row of a
	 * pre-expanded ValueSet therefore has one too.
	 */
	private static boolean isStagingVersion(TermValueSet theValueSet) {
		String intendedVersionId = theValueSet.getIntendedVersionId();
		String version = theValueSet.getVersion();
		return intendedVersionId != null && version != null && !version.equals(intendedVersionId);
	}

	/**
	 * Fetches existing concepts mapped by system URL. This method does not
	 * consider the system version, since we don't currently allow duplicate codes for
	 * different versions of the same system.
	 */
	@Nonnull
	private Map<String, TermValueSetConcept> fetchExistingConcepts(
			UrlUtil.CanonicalUrlParts system, FlattenedValueSet flattenedValueSet, TermValueSet termValueSet) {
		Collection<String> codes = flattenedValueSet.systemToCodes().get(system);

		return QueryChunker.chunk(codes.stream())
				.flatMap(t ->
						myTermValueSetConceptDao.findByCodesForTermValueSet(termValueSet, system.url(), t).stream())
				.collect(Collectors.toMap(TermValueSetConcept::getCode, Function.identity()));
	}

	private void updateValueSetStatisticsWithPessimisticLock(String url, String version, UploadStatistics statistics) {
		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			TermValueSet termValueSet = fetchTermValueSet(url, version);
			myEntityManager.lock(termValueSet, LockModeType.PESSIMISTIC_WRITE);

			termValueSet.setTotalConcepts(termValueSet.getTotalConcepts() + statistics.getAddedConceptCount());
			termValueSet.setTotalConcepts(termValueSet.getTotalConcepts() - statistics.getRemovedConceptCount());
			termValueSet.setTotalConceptDesignations(
					termValueSet.getTotalConceptDesignations() + statistics.getAddedDesignationCount());
			termValueSet.setTotalConceptDesignations(
					termValueSet.getTotalConceptDesignations() - statistics.getRemovedDesignationCount());
			myTermValueSetDao.save(termValueSet);
		});
	}

	private void deleteConceptAndChildren(TermValueSetConcept theConceptToDelete, UploadStatistics theStatistics) {
		for (TermValueSetConceptDesignation designation : theConceptToDelete.getDesignations()) {
			theStatistics.incrementDesignationsRemovedCount();
			myTermValueSetConceptDesignationDao.delete(designation);
		}

		myTermValueSetConceptDao.delete(theConceptToDelete);
		theStatistics.incrementConceptsRemovedCount();
	}

	private FlattenedValueSet flattenValueSet(@Nonnull ValueSet theValueSet) {
		SetMultimap<UrlUtil.CanonicalUrlParts, String> systemToCodes =
				MultimapBuilder.linkedHashKeys().linkedHashSetValues().build();
		SetMultimap<UrlUtil.CanonicalUrlParts, ValueSet.ValueSetExpansionContainsComponent> systemToConcepts =
				MultimapBuilder.linkedHashKeys().linkedHashSetValues().build();
		SetMultimap<SystemAndCode, SystemAndCode> childCodeToParentCodes =
				MultimapBuilder.linkedHashKeys().linkedHashSetValues().build();

		List<ValueSet.ValueSetExpansionContainsComponent> containsList =
				theValueSet.getExpansion().getContains();
		flattenValueSetInto(containsList, null, systemToCodes, systemToConcepts, childCodeToParentCodes);

		return new FlattenedValueSet(systemToCodes, systemToConcepts, childCodeToParentCodes);
	}

	@Nonnull
	private TermValueSet fetchTermValueSet(String theUrl, @Nullable String theVersion) {
		Optional<TermValueSet> valueSetOpt = fetchTermValueSetOpt(theUrl, theVersion);

		if (valueSetOpt.isEmpty()) {
			throw new ResourceNotFoundException(Msg.code(2990) + "No ValueSet found with URL[" + theUrl
					+ "] and Version[" + getIfNull(theVersion, "(none)") + "]");
		}

		return valueSetOpt.get();
	}

	private Optional<TermValueSet> fetchTermValueSetOpt(String theUrl, @Nullable String theVersion) {
		HapiTransactionService.requireTransaction();

		Optional<TermValueSet> valueSetOpt;
		if (isBlank(theVersion)) {
			valueSetOpt = myTermValueSetDao.findTermValueSetByUrlAndNullVersion(theUrl);
		} else {
			valueSetOpt = myTermValueSetDao.findTermValueSetByUrlAndVersion(theUrl, theVersion);
		}
		return valueSetOpt;
	}

	/**
	 * Fetches a row and locks it until the transaction ends. The row is locked by its primary key, which names
	 * the partition of the row: Citus requires that for a {@code FOR UPDATE}. Locking also reloads the row,
	 * because {@link #activateStagingVersion(String, String)} renames rows: one that no longer has the
	 * requested version by then is not the row that was asked for, and is not returned.
	 */
	private Optional<TermValueSet> fetchAndLockTermValueSetOpt(String theUrl, @Nullable String theVersion) {
		return fetchTermValueSetOpt(theUrl, theVersion).filter(valueSet -> {
			myEntityManager.refresh(valueSet, LockModeType.PESSIMISTIC_WRITE);
			return Objects.equals(defaultIfBlank(theVersion, null), defaultIfBlank(valueSet.getVersion(), null));
		});
	}

	private static void flattenValueSetInto(
			List<ValueSet.ValueSetExpansionContainsComponent> theSourceConcepts,
			SystemAndCode theSourceParentConcept,
			SetMultimap<UrlUtil.CanonicalUrlParts, String> theTargetSystemToCodes,
			SetMultimap<UrlUtil.CanonicalUrlParts, ValueSet.ValueSetExpansionContainsComponent>
					theTargetSystemToConcepts,
			SetMultimap<SystemAndCode, SystemAndCode> theTargetChildCodeToParentCodes) {
		for (ValueSet.ValueSetExpansionContainsComponent contains : theSourceConcepts) {
			String code = contains.getCode();
			if (isNotBlank(code)) {
				String systemUrl = contains.getSystem();
				if (isBlank(systemUrl)) {
					throw new InvalidRequestException(Msg.code(2991) + "ValueSet contains a code with no system: "
							+ UrlUtil.sanitizeUrlPart(code));
				}

				String systemVersion = contains.getVersion();
				UrlUtil.CanonicalUrlParts system = UrlUtil.parseCanonicalUrl(systemUrl, systemVersion);
				theTargetSystemToCodes.put(system, code);
				theTargetSystemToConcepts.put(system, contains);

				SystemAndCode systemAndCode = new SystemAndCode(system, code);
				if (theSourceParentConcept != null) {
					theTargetChildCodeToParentCodes.put(systemAndCode, theSourceParentConcept);
				}

				// Recurse
				flattenValueSetInto(
						contains.getContains(),
						systemAndCode,
						theTargetSystemToCodes,
						theTargetSystemToConcepts,
						theTargetChildCodeToParentCodes);
			}
		}
	}

	/**
	 * The job coordinator stores the ID of the job it creates on the request it is given. This passes it on to the
	 * request that stored the ValueSet, where it is available to interceptors as it is for any other job.
	 */
	private static void copyJobInstanceId(
			RequestDetails theJobRequestDetails, @Nullable RequestDetails theCallerRequest) {
		Object jobInstanceId = theJobRequestDetails.getUserData().get(IJobCoordinator.USER_DATA_KEY_JOB_INSTANCE_ID);
		if (theCallerRequest != null && jobInstanceId != null) {
			theCallerRequest.getUserData().put(IJobCoordinator.USER_DATA_KEY_JOB_INSTANCE_ID, jobInstanceId);
		}
	}

	@Override
	public void deleteValueSetAndChildren(ResourceTable theResourceTable) {
		myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			deleteValueSetForResource(theResourceTable);
			myTermReadSvc.invalidateValueSetCaches();
		});
	}

	@Override
	public void storeTermValueSet(
			RequestDetails theRequestDetails,
			ResourceTable theResourceTable,
			org.hl7.fhir.r4.model.ValueSet theValueSet) {
		HapiTransactionService.requireTransaction();

		// If we're in a transaction, we need to flush now so that we can correctly detect
		// duplicates if there are multiple ValueSets in the same TX with the same URL
		// (which is an error, but we need to catch it). It'd be better to catch this by
		// inspecting the URLs in the bundle or something, since flushing hurts performance
		// but it's not expected that loading valuesets is going to be a huge high frequency
		// thing so it probably doesn't matter
		myEntityManager.flush();

		ValidateUtil.isTrueOrThrowInvalidRequest(theResourceTable != null, "No resource supplied");
		if (isPlaceholder(theValueSet)) {
			ourLog.info(
					"Not storing TermValueSet for placeholder {}",
					theValueSet.getIdElement().toVersionless().getValueAsString());
			return;
		}

		ValidateUtil.isNotBlankOrThrowUnprocessableEntity(
				theValueSet.getUrl(), "ValueSet has no value for ValueSet.url");
		ourLog.info(
				"Storing TermValueSet for {}",
				theValueSet.getIdElement().toVersionless().getValueAsString());

		/*
		 * Get CodeSystem and validate CodeSystemVersion
		 */
		TermValueSet termValueSet = new TermValueSet();
		termValueSet.setResource(theResourceTable);
		termValueSet.setUrl(theValueSet.getUrl());
		termValueSet.setVersion(theValueSet.getVersion());
		termValueSet.setName(theValueSet.hasName() ? theValueSet.getName() : null);

		if (theValueSet.getStatus() != null && theValueSet.getStatus() != Enumerations.PublicationStatus.ACTIVE) {
			termValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.NOT_ACTIVE);
			termValueSet.setExpansionTimestamp(null);
			termValueSet.setExpansionError(null);
		} else if (isPreExpansionTaskEnabled()) {
			/*
			 * If we're saving an active ValueSet, automatically create a batch job to precalculate the
			 * expansion.
			 */
			ourLog.info(
					"Submitting pre-expansion job for ValueSet[url={}, version={}]",
					theValueSet.getUrl(),
					theValueSet.getVersion());
			SystemRequestDetails jobRequestDetails = startPreExpansionJobInCurrentTransaction(
					theValueSet.getIdElement().toUnqualifiedVersionless().getValue(),
					theResourceTable.getPartitionId());
			copyJobInstanceId(jobRequestDetails, theRequestDetails);
		}

		// Delete version being replaced
		List<TermValueSet> deletedTrmValueSets = deleteValueSetForResource(theResourceTable);

		/*
		 * Do the upload.
		 */
		String url = termValueSet.getUrl();
		String version = termValueSet.getVersion();
		Optional<TermValueSet> optionalExistingTermValueSetByUrl;

		if (deletedTrmValueSets.stream()
				.anyMatch(t -> Objects.equals(t.getUrl(), url) && Objects.equals(t.getVersion(), version))) {
			// If we just deleted the valueset marker, we don't need to check if it exists
			// in the database
			optionalExistingTermValueSetByUrl = Optional.empty();
		} else {
			optionalExistingTermValueSetByUrl = fetchTermValueSetOpt(url, version);
		}

		if (optionalExistingTermValueSetByUrl.isEmpty()) {

			myEntityManager.persist(termValueSet);

		} else {
			TermValueSet existingTermValueSet = optionalExistingTermValueSetByUrl.get();
			String msg;
			if (version != null) {
				msg = myContext
						.getLocalizer()
						.getMessage(
								TermReadSvcImpl.class,
								"cannotCreateDuplicateValueSetUrlAndVersion",
								url,
								version,
								existingTermValueSet
										.getResource()
										.getIdDt()
										.toUnqualifiedVersionless()
										.getValue());
			} else {
				msg = myContext
						.getLocalizer()
						.getMessage(
								TermReadSvcImpl.class,
								"cannotCreateDuplicateValueSetUrl",
								url,
								existingTermValueSet
										.getResource()
										.getIdDt()
										.toUnqualifiedVersionless()
										.getValue());
			}
			throw new UnprocessableEntityException(Msg.code(902) + msg);
		}
		myTermReadSvc.invalidateValueSetCaches();
	}

	private List<TermValueSet> deleteValueSetForResource(ResourceTable theResourceTable) {
		HapiTransactionService.requireTransaction();

		// Get existing entity so it can be deleted.
		List<TermValueSet> termValueSets = myTermValueSetDao.findByResourcePid(theResourceTable.getId());

		termValueSets.forEach(this::deleteTermValueSet);

		return termValueSets;
	}

	private void deleteTermValueSet(TermValueSet theTermValueSet) {
		HapiTransactionService.requireTransaction();

		ourLog.info("Deleting existing TermValueSet[{}] and its children...", theTermValueSet.getId());
		deletePreCalculatedValueSetContents(theTermValueSet);
		myTermValueSetDao.deleteById(theTermValueSet.getPartitionedId());

		/*
		 * If we're updating an existing ValueSet within a transaction, we need to make
		 * sure to manually flush now since otherwise we'll try to create a new
		 * TermValueSet entity and fail with a constraint error on the URL, since
		 * this one won't be deleted yet
		 */
		myTermValueSetDao.flush();

		ourLog.info("Done deleting existing TermValueSet[{}] and its children.", theTermValueSet.getId());
	}

	// Generated by claude-sonnet-4-6
	@Override
	public int invalidatePreCalculatedExpansionOfValueSetsContainingCodeSystem(String theCodeSystemUrl) {
		return invalidateExpansionsContainingCodeSystem(theCodeSystemUrl).size();
	}

	/**
	 * Returns the ValueSets whose pre-calculated expansion was invalidated.
	 */
	private List<TermValueSet> invalidateExpansionsContainingCodeSystem(String theCodeSystemUrl) {
		return myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			List<TermValueSet> affectedValueSets = new ArrayList<>(myTermValueSetDao.findExpandedByCodeSystemUrl(
					theCodeSystemUrl,
					List.of(
							TermValueSetPreExpansionStatusEnum.EXPANDED,
							TermValueSetPreExpansionStatusEnum.EXPANSION_IN_PROGRESS)));
			affectedValueSets.addAll(findExpansionsMissingIncludedCodeSystem(theCodeSystemUrl));

			if (affectedValueSets.isEmpty()) {
				return affectedValueSets;
			}

			for (TermValueSet termValueSet : affectedValueSets) {
				ourLog.info(
						"Invalidating pre-calculated expansion of ValueSet {} due to update of CodeSystem {}",
						termValueSet.getUrl(),
						theCodeSystemUrl);
				deletePreCalculatedValueSetContents(termValueSet);
				termValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);
				termValueSet.setExpansionTimestamp(null);
				myEntityManager.merge(termValueSet);
			}

			afterValueSetExpansionStatusChange();

			return affectedValueSets;
		});
	}

	/**
	 * Returns the {@code EXPANDED} ValueSets that include the given CodeSystem directly but whose stored expansion
	 * holds none of its codes, such as one pre-expanded while the CodeSystem was a {@code content=not-present} stub.
	 * Having none of its codes, such an expansion is not found by
	 * {@link ITermValueSetDao#findExpandedByCodeSystemUrl(String, Collection)}.
	 */
	// Created by Claude Opus 5.5
	private List<TermValueSet> findExpansionsMissingIncludedCodeSystem(String theCodeSystemUrl) {
		return findIncludingCodeSystemWithoutItsCodes(theCodeSystemUrl, TermValueSetPreExpansionStatusEnum.EXPANDED);
	}

	/**
	 * Returns the ValueSets with the given status that include the given CodeSystem directly, found through the
	 * ValueSet {@code reference} search parameter, and whose stored expansion holds none of its codes.
	 */
	private List<TermValueSet> findIncludingCodeSystemWithoutItsCodes(
			String theCodeSystemUrl, TermValueSetPreExpansionStatusEnum theExpansionStatus) {
		long hashUri = ResourceIndexedSearchParamUri.calculateHashUri(
				myPartitionSettings,
				myPartitionSettings.getDefaultRequestPartitionId(),
				"ValueSet",
				ValueSet.SP_REFERENCE,
				theCodeSystemUrl);
		return myTermValueSetDao.findByIncludedSystemWithoutItsConcepts(theExpansionStatus, hashUri, theCodeSystemUrl);
	}

	// Created by Claude Opus 5.5
	@Override
	public int reExpandValueSetsUsingCodeSystem(String theCodeSystemUrl) {
		Integer retVal = myTxService
				.withSystemRequestOnDefaultPartition()
				.execute(() -> doReExpandValueSetsUsingCodeSystem(theCodeSystemUrl));
		return retVal != null ? retVal : 0;
	}

	private int doReExpandValueSetsUsingCodeSystem(String theCodeSystemUrl) {
		List<TermValueSet> invalidated = invalidateExpansionsContainingCodeSystem(theCodeSystemUrl);
		if (!invalidated.isEmpty()) {
			ourLog.info(
					"Invalidated {} pre-calculated ValueSet expansion(s) due to update of CodeSystem: {}",
					invalidated.size(),
					theCodeSystemUrl);
		}

		if (!isPreExpansionTaskEnabled()) {
			return 0;
		}

		/*
		 * A NOT_EXPANDED ValueSet that includes the CodeSystem directly holds no stored expansion to invalidate, but its
		 * expansion was cleared earlier, such as by each chunk of a delta upload of the CodeSystem.
		 */
		List<TermValueSet> notExpanded = findIncludingCodeSystemWithoutItsCodes(
				theCodeSystemUrl, TermValueSetPreExpansionStatusEnum.NOT_EXPANDED);

		/*
		 * Keyed by the ValueSet resource: a staging row, written by a pre-expansion that is still running, belongs to
		 * the same resource as the ValueSet it will replace.
		 */
		Map<String, TermValueSet> valueSets = new LinkedHashMap<>();
		for (TermValueSet next :
				Iterables.concat(invalidated, notExpanded, findFailedValueSetsUsingCodeSystem(theCodeSystemUrl))) {
			valueSets.putIfAbsent(
					next.getResource().getIdDt().toUnqualifiedVersionless().getValue(), next);
		}

		for (Map.Entry<String, TermValueSet> valueSet : valueSets.entrySet()) {
			ourLog.info(
					"Pre-expanding {} (ValueSet[url={}]) again because CodeSystem {} was stored",
					valueSet.getKey(),
					valueSet.getValue().getUrl(),
					theCodeSystemUrl);
			startPreExpansionJobInCurrentTransaction(
					valueSet.getKey(), valueSet.getValue().getResource().getPartitionId());
		}
		return valueSets.size();
	}

	private boolean isPreExpansionTaskEnabled() {
		return myStorageSettings.isPreExpandValueSets() && myStorageSettings.isEnableTaskPreExpandValueSets();
	}

	/**
	 * Creates a pre-expansion job for a stored ValueSet in the current transaction, so that it starts once that
	 * transaction commits and is not created if it is rolled back. It is started by ID, because a lookup by URL would
	 * cache a ValueSet that may still be rolled back, and with a system request on the partition of the ValueSet,
	 * because starting it reads the ValueSet, which the caller may not be allowed to read.
	 *
	 * @return the request details the job was started with, which hold the ID of its job instance
	 */
	private SystemRequestDetails startPreExpansionJobInCurrentTransaction(
			String theValueSetId, @Nullable PartitionablePartitionId thePartitionId) {
		JobInstanceStartRequest startRequest = new JobInstanceStartRequest();
		startRequest.setJobDefinitionId(PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET);

		PreExpandValueSetParameters parameters = new PreExpandValueSetParameters();
		parameters.setId(theValueSetId);
		startRequest.setParameters(parameters);

		SystemRequestDetails jobRequestDetails = SystemRequestDetails.forRequestPartitionId(
				PartitionablePartitionId.toRequestPartitionId(thePartitionId, myPartitionSettings));
		myJobCoordinator.startInstanceInCurrentTransaction(jobRequestDetails, startRequest);
		return jobRequestDetails;
	}

	/**
	 * Returns the {@link TermValueSetPreExpansionStatusEnum#FAILED_TO_EXPAND FAILED_TO_EXPAND} ValueSets whose compose
	 * has an include or exclude naming the given CodeSystem.
	 * <p>
	 * ValueSets that reach the CodeSystem only through a ValueSet they include are not returned: when an included
	 * ValueSet fails to expand, the pre-expansion of the ValueSet including it does not end
	 * {@code FAILED_TO_EXPAND}, so there is no failed ValueSet to find that way.
	 * </p>
	 */
	// Created by Claude Opus 5.5
	private List<TermValueSet> findFailedValueSetsUsingCodeSystem(String theCodeSystemUrl) {
		VersionCanonicalizer versionCanonicalizer = new VersionCanonicalizer(myContext);
		return myTxService.withSystemRequestOnDefaultPartition().execute(() -> {
			List<TermValueSet> retVal = new ArrayList<>();
			Pageable page = PageRequest.of(0, 1000);
			Slice<TermValueSet> slice;
			do {
				slice = myTermValueSetDao.findByExpansionStatus(
						page, TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
				for (TermValueSet termValueSet : slice) {
					IBaseResource valueSet =
							provideValidationSupport().fetchValueSet(termValueSet.getUrl(), termValueSet.getVersion());
					if (usesCodeSystem(versionCanonicalizer, valueSet, theCodeSystemUrl)) {
						retVal.add(termValueSet);
					}
				}
				page = slice.nextPageable();
			} while (slice.hasNext());
			return retVal;
		});
	}

	// Created by Claude Opus 5.5
	private static boolean usesCodeSystem(
			VersionCanonicalizer theVersionCanonicalizer,
			@Nullable IBaseResource theValueSet,
			String theCodeSystemUrl) {
		if (theValueSet == null) {
			return false;
		}
		ValueSet.ValueSetComposeComponent compose =
				theVersionCanonicalizer.valueSetToCanonical(theValueSet).getCompose();
		for (ValueSet.ConceptSetComponent next : Iterables.concat(compose.getInclude(), compose.getExclude())) {
			if (theCodeSystemUrl.equals(next.getSystem())) {
				return true;
			}
		}
		return false;
	}

	public void markValueSetAsFailedToExpand(String theUrl, String theVersion, String theFailureMessage) {
		myTxService.withSystemRequestOnDefaultPartition().execute(() -> fetchTermValueSetOpt(theUrl, theVersion)
				.ifPresent(theValueSet -> {
					theValueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
					theValueSet.setExpansionError(theFailureMessage);
					myEntityManager.merge(theValueSet);
				}));
	}

	@Override
	public boolean markValueSetAsFailedToExpandIfStaged(
			@Nonnull String theUrl,
			@Nullable String theVersion,
			@Nonnull String theStagingVersionId,
			@Nonnull String theFailureMessage) {
		if (isBlank(theStagingVersionId)) {
			return false;
		}

		// A new transaction, because this is also called after the commit of the one that ended the job
		return myTxService
				.withSystemRequestOnDefaultPartition()
				.withPropagation(Propagation.REQUIRES_NEW)
				.execute(() -> {
					Optional<TermValueSet> stagingValueSet = fetchTermValueSetOpt(theUrl, theStagingVersionId);
					if (stagingValueSet.isEmpty() || !isStagingVersion(stagingValueSet.get())) {
						return false;
					}

					// Locked, so that an activation cannot rename the row between this read and the write
					Optional<TermValueSet> valueSetOpt = fetchAndLockTermValueSetOpt(theUrl, theVersion);
					if (valueSetOpt.isEmpty()) {
						return false;
					}

					TermValueSet valueSet = valueSetOpt.get();
					TermValueSetPreExpansionStatusEnum status = valueSet.getExpansionStatus();
					if (status == TermValueSetPreExpansionStatusEnum.EXPANDED
							|| status == TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND) {
						return false;
					}

					valueSet.setExpansionStatus(TermValueSetPreExpansionStatusEnum.FAILED_TO_EXPAND);
					valueSet.setExpansionError(theFailureMessage);
					return true;
				});
	}

	@Override
	public boolean handlePreExpansionJobIfEnded(
			@Nonnull RequestDetails theRequestDetails,
			@Nonnull String theUrl,
			@Nullable String theVersion,
			@Nonnull String theJobInstanceId) {
		Optional<JobInstance> jobInstance = fetchJobInstance(theJobInstanceId);
		if (jobInstance.isEmpty()) {
			return false;
		}

		StatusEnum jobStatus = jobInstance.get().getStatus();
		if (jobStatus != StatusEnum.FAILED && jobStatus != StatusEnum.CANCELLED) {
			return false;
		}

		String failureMessage = defaultIfBlank(
				jobInstance.get().getErrorMessage(),
				"Pre-expansion job " + theJobInstanceId + " ended with status " + jobStatus);
		boolean marked = markValueSetAsFailedToExpandIfStaged(theUrl, theVersion, theJobInstanceId, failureMessage);
		ourLog.atInfo()
				.setMessage(
						"Pre-expansion job {} for ValueSet[url={}, version={}] ended with status {}. Marked as failed to expand: {}")
				.addArgument(theJobInstanceId)
				.addArgument(theUrl)
				.addArgument(theVersion)
				.addArgument(jobStatus)
				.addArgument(marked)
				.log();

		startCleanupOfAbandonedStagingVersions(theRequestDetails, theUrl, theVersion, null);
		return true;
	}

	@Override
	public void startCleanupOfAbandonedStagingVersions(
			@Nonnull RequestDetails theRequestDetails,
			@Nonnull String theUrl,
			@Nullable String theVersion,
			@Nullable String theCallingJobInstanceId) {
		List<String> abandonedStagingVersionIds =
				findAbandonedStagingVersionIds(theUrl, theVersion, theCallingJobInstanceId);
		if (abandonedStagingVersionIds.isEmpty()) {
			return;
		}

		PreExpandValueSetCleanupParameters parameters = new PreExpandValueSetCleanupParameters();
		parameters.setUrl(theUrl);
		parameters.setStagingVersionIds(abandonedStagingVersionIds);

		JobInstanceStartRequest startRequest = new JobInstanceStartRequest();
		startRequest.setJobDefinitionId(PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET_CLEANUP);
		startRequest.setParameters(parameters);

		ourLog.atInfo()
				.setMessage("Submitting cleanup job for abandoned staging versions {} of ValueSet[url={}, version={}]")
				.addArgument(abandonedStagingVersionIds)
				.addArgument(theUrl)
				.addArgument(theVersion)
				.log();
		myJobCoordinator.startInstance(theRequestDetails, startRequest);
	}

	/**
	 * Returns the staging versions of the given ValueSet that no running pre-expansion job owns. A staging
	 * version named after a job instance is abandoned once that job has ended. One that matches no job
	 * instance, such as one staged before staging versions were named after their job, is abandoned only
	 * when no other pre-expansion job for the ValueSet is running.
	 */
	private List<String> findAbandonedStagingVersionIds(
			String theUrl, @Nullable String theVersion, @Nullable String theCallingJobInstanceId) {
		String intendedVersionId = getIfNull(theVersion, INTENDED_VERSION_ID_NULL);
		List<String> stagingVersionIds = myTxService
				.withSystemRequestOnDefaultPartition()
				.withPropagation(Propagation.REQUIRES_NEW)
				.execute(() -> myTermValueSetDao.findStagingVersions(theUrl, intendedVersionId).stream()
						.map(TermValueSet::getVersion)
						.toList());

		List<String> retVal = new ArrayList<>();
		Boolean anotherJobRunning = null;
		for (String stagingVersionId : stagingVersionIds) {
			if (stagingVersionId.equals(theCallingJobInstanceId)) {
				continue;
			}

			boolean abandoned;
			Optional<JobInstance> owner = fetchJobInstance(stagingVersionId);
			if (owner.isPresent()) {
				abandoned = owner.get().getStatus().isEnded();
			} else {
				if (anotherJobRunning == null) {
					anotherJobRunning = isAnotherPreExpansionJobRunning(theUrl, theVersion, theCallingJobInstanceId);
				}
				abandoned = !anotherJobRunning;
			}

			if (abandoned) {
				retVal.add(stagingVersionId);
			}
		}
		return retVal;
	}

	private boolean isAnotherPreExpansionJobRunning(
			String theUrl, @Nullable String theVersion, @Nullable String theCallingJobInstanceId) {
		Set<StatusEnum> notEndedStatuses = StatusEnum.getNotEndedStatuses();
		for (int pageIndex = 0; ; pageIndex++) {
			int currentPageIndex = pageIndex;
			List<JobInstance> jobInstances = myTxService
					.withSystemRequestOnDefaultPartition()
					.withPropagation(Propagation.REQUIRES_NEW)
					.execute(() -> myJobPersistence.fetchInstancesByJobDefinitionIdAndStatus(
							PreExpandValueSetJobAppCtx.JOB_ID_PRE_EXPAND_VALUESET,
							notEndedStatuses,
							RUNNING_JOBS_PAGE_SIZE,
							currentPageIndex));

			for (JobInstance jobInstance : jobInstances) {
				if (jobInstance.getInstanceId().equals(theCallingJobInstanceId)) {
					continue;
				}
				PreExpandValueSetParameters parameters = jobInstance.getParameters(PreExpandValueSetParameters.class);
				if (theUrl.equals(parameters.getUrl())
						&& Objects.equals(
								defaultIfBlank(theVersion, null), defaultIfBlank(parameters.getVersion(), null))) {
					return true;
				}
			}

			if (jobInstances.size() < RUNNING_JOBS_PAGE_SIZE) {
				return false;
			}
		}
	}

	/**
	 * Reads the job instance in a new transaction, because this is also called after the commit of the
	 * transaction that ended the job, where joining that transaction would not read committed data.
	 */
	private Optional<JobInstance> fetchJobInstance(String theJobInstanceId) {
		return myTxService
				.withSystemRequestOnDefaultPartition()
				.withPropagation(Propagation.REQUIRES_NEW)
				.execute(() -> myJobPersistence.fetchInstance(theJobInstanceId));
	}

	/*
	 * If a ValueSet has just finished pre-expanding, let's flush the caches. This is
	 * kind of a blunt tool, but it should ensure that users don't get unpredictable
	 * results while they test changes, which is probably a worthwhile sacrifice
	 */
	private void afterValueSetExpansionStatusChange() {
		provideValidationSupport().invalidateCaches();
	}

	private void deletePreCalculatedValueSetContents(TermValueSet theValueSet) {
		myTermValueSetConceptDesignationDao.deleteByTermValueSet(theValueSet);
		myTermValueSetConceptDao.deleteByTermValueSet(theValueSet);
	}

	@Nonnull
	protected IValidationSupport provideValidationSupport() {
		IValidationSupport validationSupport = myValidationSupport;
		if (validationSupport == null) {
			validationSupport = myApplicationContext.getBean(IValidationSupport.class);
			myValidationSupport = validationSupport;
		}
		return validationSupport;
	}

	private record LanguageAndDesignation(String language, String designation, String useSystem, String useCode) {}

	private record FlattenedValueSet(
			SetMultimap<UrlUtil.CanonicalUrlParts, String> systemToCodes,
			SetMultimap<UrlUtil.CanonicalUrlParts, ValueSet.ValueSetExpansionContainsComponent> systemToConcepts,
			SetMultimap<SystemAndCode, SystemAndCode> childCodeToParentCodes) {}
}
