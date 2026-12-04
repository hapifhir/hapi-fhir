package ca.uhn.fhir.jpa.mdm.svc;

import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.svc.IGoldenResourceSearchSvc;
import ca.uhn.fhir.jpa.api.svc.IMdmClearHelperSvc;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.mdm.api.IMdmSettings;
import ca.uhn.fhir.mdm.api.params.MdmQuerySearchParameters;
import ca.uhn.fhir.mdm.dao.IMdmLinkDao;
import ca.uhn.fhir.mdm.model.MdmClearOutcome;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageImpl;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Created by claude-opus-5-5
@SuppressWarnings({"rawtypes", "unchecked"})
class MdmSyncClearSvcTest {

	private final CountDownLatch myClearStarted = new CountDownLatch(1);
	private final CountDownLatch myReleaseClear = new CountDownLatch(1);
	private MdmSyncClearSvc mySvc;

	@BeforeEach
	void before() throws Exception {
		IMdmSettings settings = mock(IMdmSettings.class);
		when(settings.getSyncMdmClearMaxLinkCount()).thenReturn(IMdmSettings.DEFAULT_SYNC_MDM_CLEAR_MAX_LINK_COUNT);

		IMdmLinkDao linkDao = mock(IMdmLinkDao.class);
		when(linkDao.search(any(MdmQuerySearchParameters.class))).thenReturn(new PageImpl<>(List.of()));

		IHapiTransactionService.IExecutionBuilder countTx = mock(IHapiTransactionService.IExecutionBuilder.class);
		when(countTx.withRequestPartitionId(any())).thenReturn(countTx);
		when(countTx.readOnly()).thenReturn(countTx);
		when(countTx.execute(any(Callable.class))).thenAnswer(theInvocation -> ((Callable) theInvocation.getArgument(0)).call());

		IHapiTransactionService.IExecutionBuilder clearTx = mock(IHapiTransactionService.IExecutionBuilder.class);
		when(clearTx.withTransactionDetails(any())).thenReturn(clearTx);
		when(clearTx.execute(any(Callable.class))).thenAnswer(theInvocation -> {
			myClearStarted.countDown();
			assertThat(myReleaseClear.await(60, TimeUnit.SECONDS)).isTrue();
			return 0;
		});

		IHapiTransactionService txService = mock(IHapiTransactionService.class);
		when(txService.withSystemRequest()).thenReturn(countTx);
		when(txService.withRequest(any(RequestDetails.class))).thenReturn(clearTx);

		mySvc = new MdmSyncClearSvc(
			settings, linkDao, mock(IGoldenResourceSearchSvc.class), mock(IMdmClearHelperSvc.class), txService, 1, 0);
	}

	@AfterEach
	void after() {
		myReleaseClear.countDown();
		mySvc.destroy();
	}

	@Test
	void testClear_queueFull_isRefusedImmediately() throws InterruptedException {
		MdmClearOutcome first = mySvc.clear(List.of("Patient"), RequestPartitionId.fromPartitionId(1), 0);
		assertThat(first.status()).isEqualTo(MdmClearOutcome.Status.IN_PROGRESS);
		assertThat(myClearStarted.await(60, TimeUnit.SECONDS)).isTrue();

		long start = System.currentTimeMillis();
		assertThatThrownBy(() -> mySvc.clear(List.of("Patient"), RequestPartitionId.fromPartitionId(2), 60))
			.isInstanceOf(BaseServerResponseException.class)
			.hasMessageContaining("HAPI-3100")
			.extracting(e -> ((BaseServerResponseException) e).getStatusCode())
			.isEqualTo(Constants.STATUS_HTTP_503_SERVICE_UNAVAILABLE);
		assertThat(System.currentTimeMillis() - start).isLessThan(TimeUnit.SECONDS.toMillis(30));
	}

	@Test
	void testClear_afterRefusal_partitionCanStartAClearOnceCapacityFrees() throws InterruptedException {
		mySvc.clear(List.of("Patient"), RequestPartitionId.fromPartitionId(1), 0);
		assertThat(myClearStarted.await(60, TimeUnit.SECONDS)).isTrue();
		assertThatThrownBy(() -> mySvc.clear(List.of("Patient"), RequestPartitionId.fromPartitionId(2), 0))
			.isInstanceOf(BaseServerResponseException.class);

		myReleaseClear.countDown();

		MdmClearOutcome retried = await()
			.ignoreExceptionsInstanceOf(BaseServerResponseException.class)
			.until(() -> mySvc.clear(List.of("Patient"), RequestPartitionId.fromPartitionId(2), 60), Objects::nonNull);
		assertThat(retried.status()).isEqualTo(MdmClearOutcome.Status.COMPLETED);
	}

	@ParameterizedTest
	@CsvSource({
		"0, 0",
		"30, 30",
		"300, 300",
		"301, 300",
		"100000, 300"
	})
	void testWaitIsCappedAt300Seconds(int theRequestedWait, int theExpectedWait) {
		assertThat(MdmSyncClearSvc.capWaitSeconds(theRequestedWait)).isEqualTo(theExpectedWait);
	}
}
