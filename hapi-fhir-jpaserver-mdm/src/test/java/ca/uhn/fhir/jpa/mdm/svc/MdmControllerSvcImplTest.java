package ca.uhn.fhir.jpa.mdm.svc;

import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.entity.MdmLink;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.mdm.api.MdmConstants;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.mdm.provider.MdmProviderDstu3Plus;
import ca.uhn.fhir.mdm.provider.MdmControllerHelper;
import ca.uhn.fhir.mdm.api.IMdmSubmitSvc;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.mdm.api.IMdmSettings;
import ca.uhn.fhir.mdm.dao.IMdmLinkDao;
import ca.uhn.fhir.mdm.model.MdmClearOutcome;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ca.uhn.fhir.rest.server.provider.ProviderConstants;
import ca.uhn.fhir.jpa.entity.PartitionEntity;
import ca.uhn.fhir.jpa.interceptor.UserRequestRetryVersionConflictsInterceptor;
import ca.uhn.fhir.jpa.mdm.provider.BaseLinkR4Test;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.test.Batch2JobHelper;
import ca.uhn.fhir.mdm.api.IMdmControllerSvc;
import ca.uhn.fhir.mdm.api.IMdmLink;
import ca.uhn.fhir.mdm.api.IMdmLinkSvc;
import ca.uhn.fhir.mdm.api.MdmLinkSourceEnum;
import ca.uhn.fhir.mdm.api.MdmMatchOutcome;
import ca.uhn.fhir.mdm.api.MdmMatchResultEnum;
import ca.uhn.fhir.mdm.api.paging.MdmPageRequest;
import ca.uhn.fhir.mdm.api.params.MdmHistorySearchParameters;
import ca.uhn.fhir.mdm.api.params.MdmQuerySearchParameters;
import ca.uhn.fhir.mdm.batch2.clear.MdmClearStep;
import ca.uhn.fhir.mdm.model.MdmTransactionContext;
import ca.uhn.fhir.mdm.model.mdmevents.MdmLinkJson;
import ca.uhn.fhir.mdm.model.mdmevents.MdmLinkWithRevisionJson;
import ca.uhn.fhir.mdm.rules.config.MdmSettings;
import ca.uhn.fhir.mdm.util.MdmResourceUtil;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import ca.uhn.fhir.rest.server.interceptor.partition.RequestTenantPartitionInterceptor;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.test.concurrency.PointcutLatch;
import org.hl7.fhir.instance.model.api.IBaseParameters;
import org.hl7.fhir.instance.model.api.IPrimitiveType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static ca.uhn.fhir.mdm.provider.MdmProviderDstu3Plus.DEFAULT_PAGE_SIZE;
import static ca.uhn.fhir.mdm.provider.MdmProviderDstu3Plus.MAX_PAGE_SIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class MdmControllerSvcImplTest extends BaseLinkR4Test {
	private static final Logger ourLog = LoggerFactory.getLogger(MdmControllerSvcImplTest.class);
	private static final String PARTITION_GOLDEN = "PARTITION-GOLDEN";

	@Autowired
	IMdmControllerSvc myMdmControllerSvc;

	@MockitoSpyBean
	@Autowired
	IRequestPartitionHelperSvc myRequestPartitionHelperSvc;

	@MockitoSpyBean
	IMdmLinkDao<JpaPid, MdmLink> myMdmLinkDaoSpy;

	@Autowired
	private IInterceptorService myInterceptorService;
	@Autowired
	private Batch2JobHelper myBatch2JobHelper;
	@Autowired
	private MdmControllerHelper myMdmControllerHelper;
	@Autowired
	private IMdmSubmitSvc myMdmSubmitSvc;
	@Autowired
	private IMdmLinkSvc myMdmLinkSvc;
	@Autowired
	private MdmSettings myMdmSettings;
	private UserRequestRetryVersionConflictsInterceptor myUserRequestRetryVersionConflictsInterceptor;
	private final RequestTenantPartitionInterceptor myPartitionInterceptor = new RequestTenantPartitionInterceptor();

	@Override
	@BeforeEach
	public void before() throws Exception {
		super.before();
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionInterceptor.setPartitionSettings(myPartitionSettings);
		myPartitionLookupSvc.createPartition(new PartitionEntity().setId(1).setName(PARTITION_1), null);
		myPartitionLookupSvc.createPartition(new PartitionEntity().setId(2).setName(PARTITION_2), null);
		myInterceptorService.registerInterceptor(myPartitionInterceptor);
		myMdmSettings.setEnabled(true);

		myUserRequestRetryVersionConflictsInterceptor = new UserRequestRetryVersionConflictsInterceptor();
		myInterceptorService.registerInterceptor(myUserRequestRetryVersionConflictsInterceptor);
	}

	@Override
	@AfterEach
	public void after() throws IOException {
		myMdmSettings.setEnabled(false);
		myInterceptorService.unregisterInterceptor(myUserRequestRetryVersionConflictsInterceptor);
		myPartitionSettings.setPartitioningEnabled(false);
		myInterceptorService.unregisterInterceptor(myPartitionInterceptor);
		super.after();
	}

	@Test
	public void testSurvivorshipIsCalledOnMatchingToTheSameGoldenResource() {
		assertLinkCount(1);

		RequestPartitionId requestPartitionId = RequestPartitionId.fromPartitionId(1);

		Patient patient = createPatientAndUpdateLinksOnPartition(buildFrankPatient(), requestPartitionId);

		getGoldenResourceFromTargetResource(patient);

		MdmLink link = myMdmLinkDaoSvc.findMdmLinkBySource(patient).orElseThrow();
		link.setMatchResult(MdmMatchResultEnum.POSSIBLE_MATCH);
		saveLink(link);
		assertEquals(MdmLinkSourceEnum.AUTO, link.getLinkSource());
		assertLinkCount(2);

		MdmPageRequest pageRequest = new MdmPageRequest((Integer) null, null, DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);
		MdmQuerySearchParameters params = new MdmQuerySearchParameters(pageRequest)
			.setSourceId(myPatientId.getIdElement().getValue());

		Page<MdmLinkJson> resultPage = myMdmControllerSvc.queryLinks(params,
			new MdmTransactionContext(MdmTransactionContext.OperationType.QUERY_LINKS),
			new SystemRequestDetails().setRequestPartitionId(RequestPartitionId.fromPartitionId(1)));

		assertEquals(1, resultPage.getContent().size());

		assertEquals(resultPage.getContent().get(0).getSourceId(), patient.getIdElement().getResourceType() + "/" + patient.getIdElement().getIdPart());

		Mockito.verify(myRequestPartitionHelperSvc, Mockito.atLeastOnce()).validateHasPartitionPermissions(any(), eq("Patient"), argThat(new PartitionIdMatcher(requestPartitionId)));
	}

	@Test
	public void testMdmDuplicateGoldenResource() {
		assertLinkCount(1);

		RequestPartitionId requestPartitionId = RequestPartitionId.fromPartitionId(1);

		Patient patient = createPatientAndUpdateLinksOnPartition(buildFrankPatient(), requestPartitionId);

		getGoldenResourceFromTargetResource(patient);

		MdmLink link = myMdmLinkDaoSvc.findMdmLinkBySource(patient).orElseThrow();
		link.setMatchResult(MdmMatchResultEnum.POSSIBLE_DUPLICATE);
		saveLink(link);
		assertEquals(MdmLinkSourceEnum.AUTO, link.getLinkSource());
		assertLinkCount(2);

		runInTransaction(()-> ourLog.info("Links: {}", myMdmLinkDao.findAll().stream().map(MdmLink::toString).collect(Collectors.joining("\n * "))));

		myCaptureQueriesListener.clear();
		Page<MdmLinkJson> resultPage = myMdmControllerSvc.getDuplicateGoldenResources(null,
			new MdmPageRequest((Integer) null, null, DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
			new SystemRequestDetails().setRequestPartitionId(RequestPartitionId.fromPartitionId(1)), null);
		myCaptureQueriesListener.logSelectQueries();

		assertThat(resultPage.getContent()).hasSize(1);
		assertEquals(patient.getIdElement().getResourceType() + "/" + patient.getIdElement().getIdPart(), resultPage.getContent().get(0).getSourceId());

		Mockito.verify(myRequestPartitionHelperSvc, Mockito.atLeastOnce()).validateHasPartitionPermissions(any(), eq("Patient"), argThat(new PartitionIdMatcher(requestPartitionId)));
	}

	// Created by Claude Fable 5.2
	@Test
	void testQueryLinkHistory_sourceIdInAnotherPartition_returnsNoHistory() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));

		MdmHistorySearchParameters params = new MdmHistorySearchParameters()
			.setSourceIds(List.of(toVersionlessId(patientOnPartition2)));

		List<MdmLinkWithRevisionJson> history =
			myMdmControllerSvc.queryLinkHistory(params, requestForTenant(PARTITION_1));

		// A caller on partition 1 must not learn which golden resource a partition 2 patient is linked to.
		assertThat(history).isEmpty();
	}

	// Created by Claude Fable 5.2
	@Test
	void testQueryLinkHistory_goldenResourceIdInAnotherPartition_returnsNoHistory() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);

		MdmHistorySearchParameters params = new MdmHistorySearchParameters()
			.setGoldenResourceIds(List.of(toVersionlessId(goldenOnPartition2)));

		List<MdmLinkWithRevisionJson> history =
			myMdmControllerSvc.queryLinkHistory(params, requestForTenant(PARTITION_1));

		assertThat(history).isEmpty();
	}

	// Created by Claude Fable 5.2
	@Test
	void testQueryLinkHistory_idsInRequestPartition_returnsHistory() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);
		String sourceId = toVersionlessId(patientOnPartition2);
		String goldenId = toVersionlessId(goldenOnPartition2);

		List<MdmLinkWithRevisionJson> historyBySource = myMdmControllerSvc.queryLinkHistory(
			new MdmHistorySearchParameters().setSourceIds(List.of(sourceId)), requestForTenant(PARTITION_2));
		List<MdmLinkWithRevisionJson> historyByGolden = myMdmControllerSvc.queryLinkHistory(
			new MdmHistorySearchParameters().setGoldenResourceIds(List.of(goldenId)), requestForTenant(PARTITION_2));

		// A caller keeps full access to the link history of its own partition.
		assertThat(historyBySource).isNotEmpty();
		assertThat(historyBySource)
			.extracting(revision -> revision.getMdmLink().getGoldenResourceId())
			.containsOnly(goldenId);
		assertThat(historyByGolden)
			.extracting(revision -> revision.getMdmLink().getSourceId())
			.containsOnly(sourceId);
	}

	private static String toVersionlessId(Patient thePatient) {
		return thePatient.getIdElement().toUnqualifiedVersionless().getValue();
	}

	// Created by Claude Fable 5.2
	@Test
	void testUpdateLink_resourcesInAnotherPartition_isRefusedAndLinkIsUnchanged() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));

		Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);
		assertThatThrownBy(() -> myMdmProvider.updateLink(
			idParam(goldenOnPartition2), idParam(patientOnPartition2), NO_MATCH_RESULT, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class);

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(patientOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.containsExactly(MdmMatchResultEnum.MATCH);
	}

	@Test
	void testUpdateLink_resourcesInRequestPartition_updatesLink() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);

		myMdmProvider.updateLink(
			idParam(goldenOnPartition2), idParam(patientOnPartition2), NO_MATCH_RESULT, requestForTenant(PARTITION_2));

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(patientOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.contains(MdmMatchResultEnum.NO_MATCH);
	}

	@Test
	void testCreateLink_resourcesInAnotherPartition_isRefusedAndNoLinkIsCreated() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient sourceOnPartition2 = createPatientOnPartition(
			buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false, requestPartitionId2);

		assertThatThrownBy(() -> myMdmProvider.createLink(
			idParam(goldenOnPartition2), idParam(sourceOnPartition2), MATCH_RESULT, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class);

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition2)).isEmpty();
	}

	@Test
	void testCreateLink_resourcesInRequestPartition_createsLink() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient sourceOnPartition2 = createPatientOnPartition(
			buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false, requestPartitionId2);

		myMdmProvider.createLink(
			idParam(goldenOnPartition2), idParam(sourceOnPartition2), MATCH_RESULT, requestForTenant(PARTITION_2));

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.containsExactly(MdmMatchResultEnum.MATCH);
	}

	@Test
	void testMergeGoldenResources_resourcesInAnotherPartition_isRefusedAndNothingIsMerged() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient fromGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient toGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);

		assertThatThrownBy(() -> myMdmProvider.mergeGoldenResources(
			idParam(fromGoldenOnPartition2), idParam(toGoldenOnPartition2), null, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class);

		Patient storedFromGolden = myPatientDao.read(
			fromGoldenOnPartition2.getIdElement().toUnqualifiedVersionless(), SystemRequestDetails.forAllPartitions());
		assertThat(MdmResourceUtil.isGoldenRecordRedirected(storedFromGolden)).isFalse();
		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(toGoldenOnPartition2)).isEmpty();
	}

	@Test
	void testMergeGoldenResources_resourcesInRequestPartition_merges() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient fromGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient toGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);

		myMdmProvider.mergeGoldenResources(
			idParam(fromGoldenOnPartition2), idParam(toGoldenOnPartition2), null, requestForTenant(PARTITION_2));

		Patient storedFromGolden = myPatientDao.read(
			fromGoldenOnPartition2.getIdElement().toUnqualifiedVersionless(), SystemRequestDetails.forAllPartitions());
		assertThat(MdmResourceUtil.isGoldenRecordRedirected(storedFromGolden)).isTrue();
		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(toGoldenOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.containsExactly(MdmMatchResultEnum.REDIRECT);
	}

	@Test
	void testNotDuplicate_resourcesInAnotherPartition_isRefusedAndLinkIsUnchanged() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient targetGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		myMdmLinkSvc.updateLink(
			goldenOnPartition2, targetGoldenOnPartition2, MdmMatchOutcome.POSSIBLE_DUPLICATE, MdmLinkSourceEnum.AUTO,
			createContextForCreate("Patient"));

		assertThatThrownBy(() -> myMdmProvider.notDuplicate(
			idParam(goldenOnPartition2), idParam(targetGoldenOnPartition2), requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class);

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(targetGoldenOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.containsExactly(MdmMatchResultEnum.POSSIBLE_DUPLICATE);
	}

	@Test
	void testNotDuplicate_resourcesInRequestPartition_marksLinkAsNoMatch() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient targetGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		myMdmLinkSvc.updateLink(
			goldenOnPartition2, targetGoldenOnPartition2, MdmMatchOutcome.POSSIBLE_DUPLICATE, MdmLinkSourceEnum.AUTO,
			createContextForCreate("Patient"));

		myMdmProvider.notDuplicate(
			idParam(goldenOnPartition2), idParam(targetGoldenOnPartition2), requestForTenant(PARTITION_2));

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(targetGoldenOnPartition2))
			.extracting(IMdmLink::getMatchResult)
			.containsExactly(MdmMatchResultEnum.NO_MATCH);
	}

	@Test
	void testUpdateLink_sourceInAnotherPartition_isRefused() {
		Patient goldenOnPartition1 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(1));
		Patient sourceOnPartition2 = createPatientOnPartition(
			buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false,
			RequestPartitionId.fromPartitionId(2));

		assertThatThrownBy(() -> myMdmProvider.updateLink(
			idParam(goldenOnPartition1), idParam(sourceOnPartition2), NO_MATCH_RESULT, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class)
			.hasMessageContaining(toVersionlessId(sourceOnPartition2));
	}

	@Test
	void testCreateLink_sourceInAnotherPartition_isRefusedAndNoLinkIsCreated() {
		Patient goldenOnPartition1 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(1));
		Patient sourceOnPartition2 = createPatientOnPartition(
			buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false,
			RequestPartitionId.fromPartitionId(2));

		assertThatThrownBy(() -> myMdmProvider.createLink(
			idParam(goldenOnPartition1), idParam(sourceOnPartition2), MATCH_RESULT, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class)
			.hasMessageContaining(toVersionlessId(sourceOnPartition2));

		assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition2)).isEmpty();
	}

	@Test
	void testMergeGoldenResources_toGoldenResourceInAnotherPartition_isRefusedAndNothingIsMerged() {
		Patient fromGoldenOnPartition1 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(1));
		Patient toGoldenOnPartition2 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(2));

		assertThatThrownBy(() -> myMdmProvider.mergeGoldenResources(
			idParam(fromGoldenOnPartition1), idParam(toGoldenOnPartition2), null, requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class)
			.hasMessageContaining(toVersionlessId(toGoldenOnPartition2));

		Patient storedFromGolden = myPatientDao.read(
			fromGoldenOnPartition1.getIdElement().toUnqualifiedVersionless(), SystemRequestDetails.forAllPartitions());
		assertThat(MdmResourceUtil.isGoldenRecordRedirected(storedFromGolden)).isFalse();
	}

	@Test
	void testNotDuplicate_targetGoldenResourceInAnotherPartition_isRefused() {
		Patient goldenOnPartition1 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(1));
		Patient targetGoldenOnPartition2 =
			createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(2));

		assertThatThrownBy(() -> myMdmProvider.notDuplicate(
			idParam(goldenOnPartition1), idParam(targetGoldenOnPartition2), requestForTenant(PARTITION_1)))
			.isInstanceOf(ResourceNotFoundException.class)
			.hasMessageContaining(toVersionlessId(targetGoldenOnPartition2));
	}

	@Test
	void testUpdateLink_resolvesTheReadPartitionOfTheRequestOnce() {
		Patient patientOnPartition2 =
			createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);

		myMdmProvider.updateLink(
			idParam(goldenOnPartition2), idParam(patientOnPartition2), NO_MATCH_RESULT, requestForTenant(PARTITION_2));

		verify(myRequestPartitionHelperSvc, times(1))
			.determineReadPartitionForRequestForServerOperation(any(), eq(ProviderConstants.MDM_UPDATE_LINK));
	}

	@Test
	void testMergeGoldenResources_resolvesTheReadPartitionOfTheRequestOnce() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient fromGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient toGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);

		myMdmProvider.mergeGoldenResources(
			idParam(fromGoldenOnPartition2), idParam(toGoldenOnPartition2), null, requestForTenant(PARTITION_2));

		verify(myRequestPartitionHelperSvc, times(1))
			.determineReadPartitionForRequestForServerOperation(
				any(), eq(ProviderConstants.MDM_MERGE_GOLDEN_RESOURCES));
	}

	@Test
	void testNotDuplicate_resolvesTheReadPartitionOfTheRequestOnce() {
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		Patient targetGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
		myMdmLinkSvc.updateLink(
			goldenOnPartition2, targetGoldenOnPartition2, MdmMatchOutcome.POSSIBLE_DUPLICATE, MdmLinkSourceEnum.AUTO,
			createContextForCreate("Patient"));

		myMdmProvider.notDuplicate(
			idParam(goldenOnPartition2), idParam(targetGoldenOnPartition2), requestForTenant(PARTITION_2));

		verify(myRequestPartitionHelperSvc, times(1))
			.determineReadPartitionForRequestForServerOperation(any(), eq(ProviderConstants.MDM_NOT_DUPLICATE));
	}

	/**
	 * With {@link MdmSettings#setSearchAllPartitionForMatch(boolean)} enabled, MDM matches and links resources
	 * across partitions, and a golden resource can be in another partition than its source resources. The
	 * operations that merge golden resources and that create, update or unduplicate links then look up the
	 * resources named in the request in every partition, whichever partition the request is for. A caller whose
	 * request covers one partition can therefore run these operations on resources in any partition.
	 */
	@Nested
	class SearchAllPartitionForMatchEnabled {

		@BeforeEach
		void enableSearchAllPartitionForMatch() {
			myMdmSettings.setSearchAllPartitionForMatch(true);
		}

		@AfterEach
		void restoreMdmSettings() {
			myMdmSettings.setSearchAllPartitionForMatch(false);
			myMdmSettings.setGoldenResourcePartitionName("");
		}

		@Test
		void testUpdateLink_resourcesInAnotherPartition_updatesLink() {
			Patient patientOnPartition2 =
				createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
			Patient goldenOnPartition2 = getGoldenResourceFromTargetResource(patientOnPartition2);

			myMdmProvider.updateLink(
				idParam(goldenOnPartition2), idParam(patientOnPartition2), NO_MATCH_RESULT, requestForTenant(PARTITION_1));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(patientOnPartition2))
				.extracting(IMdmLink::getMatchResult)
				.contains(MdmMatchResultEnum.NO_MATCH);
		}

		@Test
		void testCreateLink_resourcesInAnotherPartition_createsLink() {
			RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
			Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
			Patient sourceOnPartition2 = createPatientOnPartition(
				buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false, requestPartitionId2);

			myMdmProvider.createLink(
				idParam(goldenOnPartition2), idParam(sourceOnPartition2), MATCH_RESULT, requestForTenant(PARTITION_1));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition2))
				.extracting(IMdmLink::getMatchResult)
				.containsExactly(MdmMatchResultEnum.MATCH);
		}

		@Test
		void testMergeGoldenResources_resourcesInAnotherPartition_merges() {
			RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
			Patient fromGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
			Patient toGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);

			myMdmProvider.mergeGoldenResources(
				idParam(fromGoldenOnPartition2), idParam(toGoldenOnPartition2), null, requestForTenant(PARTITION_1));

			Patient storedFromGolden = myPatientDao.read(
				fromGoldenOnPartition2.getIdElement().toUnqualifiedVersionless(), SystemRequestDetails.forAllPartitions());
			assertThat(MdmResourceUtil.isGoldenRecordRedirected(storedFromGolden)).isTrue();
		}

		@Test
		void testNotDuplicate_resourcesInAnotherPartition_marksLinkAsNoMatch() {
			RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
			Patient goldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
			Patient targetGoldenOnPartition2 = createPatientOnPartition(new Patient(), true, false, requestPartitionId2);
			myMdmLinkSvc.updateLink(
				goldenOnPartition2, targetGoldenOnPartition2, MdmMatchOutcome.POSSIBLE_DUPLICATE, MdmLinkSourceEnum.AUTO,
				createContextForCreate("Patient"));

			myMdmProvider.notDuplicate(
				idParam(goldenOnPartition2), idParam(targetGoldenOnPartition2), requestForTenant(PARTITION_1));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(targetGoldenOnPartition2))
				.extracting(IMdmLink::getMatchResult)
				.containsExactly(MdmMatchResultEnum.NO_MATCH);
		}

		@Test
		void testCreateLink_requestForAllPartitions_linksResourcesInDifferentPartitions() {
			Patient goldenOnPartition1 =
				createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(1));
			Patient sourceOnPartition2 = createPatientOnPartition(
				buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false,
				RequestPartitionId.fromPartitionId(2));

			myMdmProvider.createLink(
				idParam(goldenOnPartition1), idParam(sourceOnPartition2), MATCH_RESULT,
				requestForTenant(ProviderConstants.ALL_PARTITIONS_TENANT_NAME));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition2))
				.extracting(IMdmLink::getMatchResult)
				.containsExactly(MdmMatchResultEnum.MATCH);
		}

		@Test
		void testUpdateLink_goldenResourceInDedicatedPartition_requestForSourcePartition_updatesLink() {
			myPartitionLookupSvc.createPartition(new PartitionEntity().setId(3).setName(PARTITION_GOLDEN), null);
			myMdmSettings.setGoldenResourcePartitionName(PARTITION_GOLDEN);
			Patient sourceOnPartition1 =
				createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(1));
			Patient goldenOnGoldenPartition = getGoldenResourceFromTargetResource(sourceOnPartition1);

			myMdmProvider.updateLink(
				idParam(goldenOnGoldenPartition), idParam(sourceOnPartition1), NO_MATCH_RESULT,
				requestForTenant(PARTITION_1));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition1))
				.extracting(IMdmLink::getMatchResult)
				.contains(MdmMatchResultEnum.NO_MATCH);
		}

		@Test
		void testCreateLink_goldenResourceInDedicatedPartition_requestForSourcePartition_createsLink() {
			myPartitionLookupSvc.createPartition(new PartitionEntity().setId(3).setName(PARTITION_GOLDEN), null);
			myMdmSettings.setGoldenResourcePartitionName(PARTITION_GOLDEN);
			Patient goldenOnGoldenPartition =
				createPatientOnPartition(new Patient(), true, false, RequestPartitionId.fromPartitionId(3));
			Patient sourceOnPartition1 = createPatientOnPartition(
				buildPatientWithNameAndId("PatientGiven", "ID.PatientGiven.123"), true, false,
				RequestPartitionId.fromPartitionId(1));

			myMdmProvider.createLink(
				idParam(goldenOnGoldenPartition), idParam(sourceOnPartition1), MATCH_RESULT,
				requestForTenant(PARTITION_1));

			assertThat(myMdmLinkDaoSvc.findMdmLinksBySourceResource(sourceOnPartition1))
				.extracting(IMdmLink::getMatchResult)
				.containsExactly(MdmMatchResultEnum.MATCH);
		}
	}

	private static StringType idParam(Patient thePatient) {
		return new StringType(toVersionlessId(thePatient));
	}

	@Test
	public void testMdmClearWithProvidedResources() {
		assertLinkCount(1);

		RequestPartitionId requestPartitionId1 = RequestPartitionId.fromPartitionId(1);
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), requestPartitionId1);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), requestPartitionId2);
		assertLinkCount(3);

		List<String> urls = new ArrayList<>();
		urls.add("Practitioner");
		IPrimitiveType<BigDecimal> batchSize = new DecimalType(new BigDecimal(100));
		ServletRequestDetails details = new ServletRequestDetails();
		details.setTenantId(PARTITION_2);
		IBaseParameters clearJob = myMdmControllerSvc.submitMdmClearJob(urls, batchSize, details);
		Parameters.ParametersParameterComponent parameter = ((Parameters) clearJob).getParameter("jobId");
		String jobId = ((StringType) parameter.getValue()).getValueAsString();
		myBatch2JobHelper.awaitJobCompletion(jobId);

		assertLinkCount(2);
	}

	@Test
	public void testMdmClearWithWriteConflict() {
		AtomicBoolean haveFired = new AtomicBoolean(false);
		MdmClearStep.setClearCompletionCallbackForUnitTest(()->{
			if (!haveFired.getAndSet(true)) {
				throw new ResourceVersionConflictException("Conflict");
			}
		});

		assertLinkCount(1);

		RequestPartitionId requestPartitionId1 = RequestPartitionId.fromPartitionId(1);
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), requestPartitionId1);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), requestPartitionId2);
		assertLinkCount(3);

		List<String> urls = new ArrayList<>();
		urls.add("Practitioner");
		IPrimitiveType<BigDecimal> batchSize = new DecimalType(new BigDecimal(100));
		ServletRequestDetails details = new ServletRequestDetails();
		details.setTenantId(PARTITION_2);
		IBaseParameters clearJob = myMdmControllerSvc.submitMdmClearJob(urls, batchSize, details);
		String jobId = ((StringType) ((Parameters) clearJob).getParameterValue("jobId")).getValueAsString();
		myBatch2JobHelper.awaitJobCompletion(jobId);

		assertLinkCount(2);
	}
	 @Test
	void testMdmSubmitPartitioning() throws Exception {
		// setup
		assertLinkCount(1);

		// create two copies of the Practitioner on each partition, but don't link anything yet
		RequestPartitionId requestPartitionId1 = RequestPartitionId.fromPartitionId(1);
		RequestPartitionId requestPartitionId2 = RequestPartitionId.fromPartitionId(2);
		Practitioner practitioner1a = createPractitionerOnPartition(buildJanePractitioner(), requestPartitionId1);
		Practitioner practitioner1b = createPractitionerOnPartition(buildJanePractitioner(), requestPartitionId1);
		Practitioner practitioner2a = createPractitionerOnPartition(buildJanePractitioner(), requestPartitionId2);
		Practitioner practitioner2b = createPractitionerOnPartition(buildJanePractitioner(), requestPartitionId2);

		 assertLinkCount(1);

		 // create the request
		 List<String> urls = new ArrayList<>();
		 urls.add("Practitioner?");
		 IPrimitiveType<BigDecimal> batchSize = new DecimalType(new BigDecimal(100));
		 ServletRequestDetails details = new ServletRequestDetails();
		 details.setTenantId(PARTITION_1);

		 // set up the latch
		 PointcutLatch afterMdmLatch = new PointcutLatch(Pointcut.MDM_AFTER_PERSISTED_RESOURCE_CHECKED);
		 myInterceptorService.registerAnonymousInterceptor(Pointcut.MDM_AFTER_PERSISTED_RESOURCE_CHECKED, afterMdmLatch);

		 // execute
		 afterMdmLatch.runWithExpectedCount(2, () -> {
			 IBaseParameters submitJob = myMdmControllerSvc.submitMdmSubmitJob(urls, batchSize, details);
			 String jobId = ((StringType) ((Parameters) submitJob).getParameterValue("jobId")).getValueAsString();
			 myBatch2JobHelper.awaitJobCompletion(jobId);
		 });

		 // validate

		 // The Practitioners on partition 1 have been linked
		 Optional<MdmLink> link1a = myMdmLinkDaoSvc.findMdmLinkBySource(practitioner1a);
		 assertThat(link1a).isPresent();
		 Optional<MdmLink> link1b = myMdmLinkDaoSvc.findMdmLinkBySource(practitioner1b);
		 assertThat(link1b).isPresent();

		 // The Practitioners on partition 2 have not
		 Optional<MdmLink> link2a = myMdmLinkDaoSvc.findMdmLinkBySource(practitioner2a);
		 assertThat(link2a).isEmpty();
		 Optional<MdmLink> link2b = myMdmLinkDaoSvc.findMdmLinkBySource(practitioner2b);
		 assertThat(link2b).isEmpty();
	 }

	@Test
	void testSyncMdmClear_clearsOnlyTheRequestPartition() {
		assertLinkCount(1);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(1));
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(2));
		assertLinkCount(3);

		MdmClearOutcome outcome = myMdmControllerSvc.clearMdmLinksSynchronously(
			List.of("Practitioner"), 60, requestForTenant(PARTITION_2));

		assertThat(outcome.status()).isEqualTo(MdmClearOutcome.Status.COMPLETED);
		assertThat(outcome.resourcesCleared()).isEqualTo(1);
		assertLinkCount(2);
		assertThat(myMdmLinkDao.findAll())
			.extracting(link -> link.getPartitionId() == null ? null : link.getPartitionId().getPartitionId())
			.doesNotContain(2);
	}

	@Test
	void testSyncMdmClear_withoutBatchSize_clearsInChunksOf500() {
		createThreeUnmatchedPractitionersOnPartition2();

		MdmClearOutcome outcome = myMdmControllerSvc.clearMdmLinksSynchronously(
			List.of("Practitioner"), 60, requestForTenant(PARTITION_2));

		assertThat(outcome.resourcesCleared()).isEqualTo(3);
		ArgumentCaptor<List<JpaPid>> chunks = ArgumentCaptor.forClass(List.class);
		verify(myMdmLinkDaoSpy).deleteLinksWithAnyReferenceToPids(chunks.capture());
		assertThat(chunks.getValue()).hasSize(3);
	}

	private void createThreeUnmatchedPractitionersOnPartition2() {
		RequestPartitionId partition2 = RequestPartitionId.fromPartitionId(2);
		createPractitionerAndUpdateLinksOnPartition(buildPractitionerWithNameAndId("Anne", "ANNE"), partition2);
		createPractitionerAndUpdateLinksOnPartition(buildPractitionerWithNameAndId("Boris", "BORIS"), partition2);
		createPractitionerAndUpdateLinksOnPartition(buildPractitionerWithNameAndId("Celine", "CELINE"), partition2);
	}

	@Test
	void testSyncMdmClear_maxLinkCountAppliesPerPartition() {
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(1));
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(1));
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(2));
		myMdmSettings.setSyncMdmClearMaxLinkCount(1);
		try {
			assertThatThrownBy(() -> myMdmControllerSvc.clearMdmLinksSynchronously(
				List.of("Practitioner"), 60, requestForTenant(PARTITION_1)))
				.isInstanceOf(UnprocessableEntityException.class);

			MdmClearOutcome outcome = myMdmControllerSvc.clearMdmLinksSynchronously(
				List.of("Practitioner"), 60, requestForTenant(PARTITION_2));
			assertThat(outcome.status()).isEqualTo(MdmClearOutcome.Status.COMPLETED);
		} finally {
			myMdmSettings.setSyncMdmClearMaxLinkCount(IMdmSettings.DEFAULT_SYNC_MDM_CLEAR_MAX_LINK_COUNT);
		}
	}

	@Test
	void testSyncMdmClear_maxLinkCountCountsDefaultPartitionLinks() {
		assertLinkCount(1);
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.defaultPartition(myPartitionSettings));
		assertLinkCount(2);
		myMdmSettings.setSyncMdmClearMaxLinkCount(1);
		try {
			assertThatThrownBy(() -> myMdmControllerSvc.clearMdmLinksSynchronously(
				List.of("Practitioner"), 60, requestForTenant(ProviderConstants.DEFAULT_PARTITION_NAME)))
				.isInstanceOf(UnprocessableEntityException.class)
				.hasMessageContaining("holds 2 MDM links");
		} finally {
			myMdmSettings.setSyncMdmClearMaxLinkCount(IMdmSettings.DEFAULT_SYNC_MDM_CLEAR_MAX_LINK_COUNT);
		}
		assertLinkCount(2);
	}

	@Test
	void testSyncMdmClear_notFinishedWithinWait_returnsInProgressAndConcurrentRequestJoins() throws InterruptedException {
		createPractitionerAndUpdateLinksOnPartition(buildJanePractitioner(), RequestPartitionId.fromPartitionId(2));
		createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		assertLinkCount(3);

		CountDownLatch clearStarted = new CountDownLatch(1);
		CountDownLatch releaseClear = new CountDownLatch(1);
		AtomicInteger clearsStarted = new AtomicInteger();
		doAnswer(theInvocation -> {
			clearsStarted.incrementAndGet();
			clearStarted.countDown();
			assertThat(releaseClear.await(60, TimeUnit.SECONDS)).isTrue();
			return theInvocation.callRealMethod();
		}).when(myMdmLinkDaoSpy).deleteLinksWithAnyReferenceToPids(anyList());

		try {
			ServletRequestDetails firstRequest = providerRequestForTenant(PARTITION_2, "wait=1");
			Parameters first = (Parameters) newMdmProvider().clearMdmLinks(
				List.of(new StringType("Practitioner")), null, firstRequest);
			assertThat(((MockHttpServletResponse) firstRequest.getServletResponse()).getStatus())
				.isEqualTo(Constants.STATUS_HTTP_202_ACCEPTED);
			assertThat(first.getParameter()).extracting(Parameters.ParametersParameterComponent::getName)
				.containsExactly("status", "message");
			assertThat(first.getParameterValue("status")).isInstanceOf(StringType.class)
				.extracting(t -> ((StringType) t).getValue()).isEqualTo("IN_PROGRESS");
			assertThat(first.getParameterValue("message")).isInstanceOf(StringType.class)
				.extracting(t -> ((StringType) t).getValue())
				.isEqualTo("The $mdm-clear operation is still running in the background. "
					+ "Check server logs for completion status.");
			assertThat(clearStarted.await(60, TimeUnit.SECONDS)).isTrue();

			MdmClearOutcome joined = myMdmControllerSvc.clearMdmLinksSynchronously(
				List.of("Patient"), 1, requestForTenant(PARTITION_2));
			assertThat(joined.status()).isEqualTo(MdmClearOutcome.Status.IN_PROGRESS);
		} finally {
			releaseClear.countDown();
		}

		await().until(() -> myMdmLinkDao.count() == 2);
		assertThat(clearsStarted).hasValue(1);
		assertThat(myMdmLinkDao.findAll())
			.extracting(MdmLink::getMdmSourceType)
			.containsOnly("Patient");
	}

	@Test
	void testSyncMdmClear_failurePartWay_rollsBackTheWholeClear() {
		createThreeUnmatchedPractitionersOnPartition2();
		createPatientAndUpdateLinksOnPartition(buildFrankPatient(), RequestPartitionId.fromPartitionId(2));
		assertLinkCount(5);
		AtomicInteger deleteCalls = new AtomicInteger();
		doAnswer(theInvocation -> {
			if (deleteCalls.incrementAndGet() == 2) {
				throw new IllegalStateException("Simulated failure clearing the second resource type");
			}
			return theInvocation.callRealMethod();
		}).when(myMdmLinkDaoSpy).deleteLinksWithAnyReferenceToPids(anyList());

		assertThatThrownBy(() -> myMdmControllerSvc.clearMdmLinksSynchronously(
			List.of("Practitioner", "Patient"), 60, requestForTenant(PARTITION_2)))
			.hasMessageContaining("Simulated failure clearing the second resource type");

		assertLinkCount(5);
		assertThat(countGoldenPractitioners()).isEqualTo(3);
	}

	@Test
	void testSyncMdmClear_versionConflict_isNotRetried() {
		createThreeUnmatchedPractitionersOnPartition2();
		doThrow(new ResourceVersionConflictException("Simulated conflict"))
			.when(myMdmLinkDaoSpy).deleteLinksWithAnyReferenceToPids(anyList());

		assertThatThrownBy(() -> myMdmControllerSvc.clearMdmLinksSynchronously(
			List.of("Practitioner"), 60, requestForTenant(PARTITION_2)))
			.isInstanceOf(ResourceVersionConflictException.class);

		verify(myMdmLinkDaoSpy, times(1)).deleteLinksWithAnyReferenceToPids(anyList());
		assertLinkCount(4);
	}

	private int countGoldenPractitioners() {
		SearchParameterMap map = SearchParameterMap.newSynchronous()
			.add(Constants.PARAM_TAG, new TokenParam(MdmConstants.SYSTEM_GOLDEN_RECORD_STATUS, MdmConstants.CODE_GOLDEN_RECORD));
		return myPractitionerDao.search(map, SystemRequestDetails.forAllPartitions()).size();
	}

	private MdmProviderDstu3Plus newMdmProvider() {
		return new MdmProviderDstu3Plus(
			myFhirContext, myMdmControllerSvc, myMdmControllerHelper, myMdmSubmitSvc, myInterceptorService, myMdmSettings);
	}

	private ServletRequestDetails providerRequestForTenant(String theTenantId, String thePrefer) {
		ServletRequestDetails details = requestForTenant(theTenantId);
		details.setServletRequest(new MockHttpServletRequest());
		details.setServletResponse(new MockHttpServletResponse());
		details.addHeader(Constants.HEADER_PREFER, thePrefer);
		return details;
	}

	private ServletRequestDetails requestForTenant(String theTenantId) {
		ServletRequestDetails details = new ServletRequestDetails();
		details.setTenantId(theTenantId);
		return details;
	}

	private class PartitionIdMatcher implements ArgumentMatcher<RequestPartitionId> {
		private final RequestPartitionId myRequestPartitionId;

		PartitionIdMatcher(RequestPartitionId theRequestPartitionId) {
			myRequestPartitionId = theRequestPartitionId;
		}

		@Override
		public boolean matches(RequestPartitionId theRequestPartitionId) {
			return myRequestPartitionId.getPartitionIds().equals(theRequestPartitionId.getPartitionIds());
		}
	}

}
