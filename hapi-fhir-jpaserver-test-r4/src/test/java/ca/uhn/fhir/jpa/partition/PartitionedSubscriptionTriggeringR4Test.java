package ca.uhn.fhir.jpa.partition;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.api.model.DaoMethodOutcome;
import ca.uhn.fhir.jpa.api.model.ExpungeOptions;
import ca.uhn.fhir.jpa.entity.PartitionEntity;
import ca.uhn.fhir.jpa.interceptor.RequestHeaderPartitionInterceptor;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.config.SubscriptionSettings;
import ca.uhn.fhir.jpa.subscription.BaseSubscriptionsR4Test;
import ca.uhn.fhir.jpa.subscription.resthook.RestHookTestR4Test;
import ca.uhn.fhir.jpa.subscription.triggering.ISubscriptionTriggeringSvc;
import ca.uhn.fhir.jpa.subscription.triggering.SubscriptionTriggeringSvcImpl;
import ca.uhn.fhir.jpa.test.util.StoppableSubscriptionDeliveringRestHookListener;
import ca.uhn.fhir.jpa.util.SqlQuery;
import ca.uhn.fhir.model.primitive.StringDt;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.PatchTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.RestfulServer;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import ca.uhn.fhir.util.HapiExtensions;
import jakarta.servlet.ServletException;
import org.awaitility.core.ConditionTimeoutException;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.instance.model.api.IPrimitiveType;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Subscription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

public class PartitionedSubscriptionTriggeringR4Test extends BaseSubscriptionsR4Test {
	private static final Logger ourLog = LoggerFactory.getLogger(RestHookTestR4Test.class);

	@Autowired
    StoppableSubscriptionDeliveringRestHookListener myStoppableSubscriptionDeliveringRestHookListener;

	@Autowired
	private ISubscriptionTriggeringSvc mySubscriptionTriggeringSvc;

	static final String PARTITION_1 = "PART-1";
	public static final RequestPartitionId REQ_PART_1 = RequestPartitionId.fromPartitionNames(PARTITION_1);
	static final String PARTITION_2 = "PART-2";
	public static final RequestPartitionId REQ_PART_2 = RequestPartitionId.fromPartitionNames(PARTITION_2);
	public static final RequestPartitionId REQ_PART_DEFAULT = RequestPartitionId.fromPartitionId(null);

	private static final String SUBSCRIPTION_PARTITION_HEADER = "X-Subscription-Partition";

	protected MyReadWriteInterceptor myPartitionInterceptor;
	private RequestHeaderPartitionInterceptor myRequestHeaderPartitionInterceptor;
	protected LocalDate myPartitionDate;
	protected LocalDate myPartitionDate2;
	protected int myPartitionId;
	protected int myPartitionId2;


	@BeforeEach
	public void beforeEach() throws ServletException {
		mySubscriptionSettings.setCrossPartitionSubscriptionEnabled(true);
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setIncludePartitionInSearchHashes(new PartitionSettings().isIncludePartitionInSearchHashes());

		myStorageSettings.setUniqueIndexesEnabled(true);

		myStorageSettings.setDefaultSearchParamsCanBeOverridden(true);

		myPartitionDate = LocalDate.of(2020, Month.JANUARY, 14);
		myPartitionDate2 = LocalDate.of(2020, Month.JANUARY, 15);
		myPartitionId = 1;
		myPartitionId2 = 2;

		myPartitionInterceptor = new MyReadWriteInterceptor();
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		registerInterceptor(myPartitionInterceptor);

		myPartitionConfigSvc.createPartition(new PartitionEntity().setId(1).setName(PARTITION_1), null);
		myPartitionConfigSvc.createPartition(new PartitionEntity().setId(2).setName(PARTITION_2), null);
		myStorageSettings.setIndexMissingFields(JpaStorageSettings.IndexEnabledEnum.ENABLED);
	}

	@AfterEach
	@Override
	public void afterUnregisterRestHookListener() {
		if (myRequestHeaderPartitionInterceptor != null) {
			unregisterInterceptor(myRequestHeaderPartitionInterceptor);
			myRequestHeaderPartitionInterceptor = null;
			registerInterceptor(myPartitionInterceptor);
		}
		myStoppableSubscriptionDeliveringRestHookListener.setCountDownLatch(null);
		myStoppableSubscriptionDeliveringRestHookListener.resume();
		mySubscriptionSettings.setTriggerSubscriptionsForNonVersioningChanges(new SubscriptionSettings().isTriggerSubscriptionsForNonVersioningChanges());

		mySubscriptionSettings.setCrossPartitionSubscriptionEnabled(false);
		myPartitionSettings.setPartitioningEnabled(false);
		myPartitionSettings.setUnnamedPartitionMode(false);

		myStorageSettings.setExpungeEnabled(true);
		myStorageSettings.setAllowMultipleDelete(true);
		myDaoRegistry.getSystemDao().expunge(new ExpungeOptions().setExpungeEverything(true), SystemRequestDetails.forAllPartitions());
		myStorageSettings.setExpungeEnabled(new JpaStorageSettings().isExpungeEnabled());
		myStorageSettings.setAllowMultipleDelete(new JpaStorageSettings().isAllowMultipleDelete());

		await().until(() -> {
			mySubscriptionTriggeringSvc.runDeliveryPass();
			return ((SubscriptionTriggeringSvcImpl) mySubscriptionTriggeringSvc).getActiveJobCount() == 0;
		});

		super.afterUnregisterRestHookListener();
	}

	@Test
	public void testCreateSubscriptionInPartition() throws Exception {
		String payload = "application/fhir+json";

		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";
		Subscription subscription = newSubscription(criteria1, payload);

		myDaoRegistry.getResourceDao("Subscription").create(subscription, mySrd);

		waitForActivatedSubscriptionCount(1);

		Observation observation = buildBaseObservation(code, "SNOMED-CT");
		myDaoRegistry.getResourceDao("Observation").create(observation, mySrd);

		// Should see 1 subscription notification
		waitForQueueToDrain();
		assertEquals(0, BaseSubscriptionsR4Test.ourObservationProvider.getCountCreate());
		BaseSubscriptionsR4Test.ourObservationProvider.waitForUpdateCount(1);

		assertEquals(Constants.CT_FHIR_JSON_NEW, BaseSubscriptionsR4Test.ourRestfulServer.getRequestContentTypes().get(0));
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testCreateSubscriptionInPartitionAndResourceInDifferentPartition(boolean theIsCrossPartitionEnabled) throws Exception {
		mySubscriptionSettings.setCrossPartitionSubscriptionEnabled(theIsCrossPartitionEnabled);
		String payload = "application/fhir+json";

		String criteria1 = "Patient?active=true";
		Subscription subscription = newSubscription(criteria1, payload);
		subscription.addExtension(HapiExtensions.EXTENSION_SUBSCRIPTION_CROSS_PARTITION, new org.hl7.fhir.r4.model.BooleanType().setValue(true));

		myDaoRegistry.getResourceDao("Subscription").create(subscription,
			new SystemRequestDetails().setRequestPartitionId(myPartitionSettings.getDefaultRequestPartitionId()));

		waitForActivatedSubscriptionCount(1);

		Patient patient = new Patient();
		patient.setActive(true);
		myDaoRegistry.getResourceDao("Patient").create(patient, new SystemRequestDetails().setRequestPartitionId(
			RequestPartitionId.fromPartitionId(2)));

		// Should see 0 subscription notification
		waitForQueueToDrain();
		assertEquals(0, BaseSubscriptionsR4Test.ourPatientProvider.getCountCreate());

		try {
			BaseSubscriptionsR4Test.ourPatientProvider.waitForUpdateCount(1);
			if (!theIsCrossPartitionEnabled) {
				fail("Expecting a timeout and 0 matching subscriptions and thus a timeout if cross partition is DISabled");
			}
			assertEquals(1, BaseSubscriptionsR4Test.ourRestfulServer.getRequestContentTypes().size());
		} catch (ConditionTimeoutException e) {
			if (theIsCrossPartitionEnabled) {
				fail("Expecting no timeout and 1 matching subscriptions and thus a timeout if cross partition is enabled");
			} else {
				// Should have 0 matching subscription, if we get 1 update count then the test fails
				assertEquals(0, BaseSubscriptionsR4Test.ourRestfulServer.getRequestContentTypes().size());
			}
		}
	}

	@Test
	public void testManualTriggeredSubscriptionDoesNotMatchOnAllPartitions() throws Exception {
		String payload = "application/fhir+json";
		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";

		//Given: We store a resource in partition 2
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_2);
		final IFhirResourceDao observation = myDaoRegistry.getResourceDao("Observation");
		IIdType observationIdPartitionTwo = observation.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We store a similar resource in partition 1
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		IIdType observationIdPartitionOne = observation.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We create a subscription on partition 1
		Subscription subscription = newSubscription(criteria1, payload);
		IIdType subscriptionId = myDaoRegistry.getResourceDao("Subscription").create(subscription, mySrd).getId();
		waitForActivatedSubscriptionCount(1);

		ArrayList<IPrimitiveType<String>> searchUrlList = new ArrayList<>();
		searchUrlList.add(new StringDt("Observation?"));

		myCaptureQueriesListener.clear();
		Parameters resultParameters = (Parameters) mySubscriptionTriggeringSvc.triggerSubscription(null, searchUrlList, subscriptionId, mySrd);
		mySubscriptionTriggeringSvc.runDeliveryPass();

		// Verify
		for (SqlQuery selectQuery : myCaptureQueriesListener.getSelectQueries()) {
			assertThat(selectQuery.getRequestPartitionId().getPartitionIds()).containsExactly(1);
		}

		waitForQueueToDrain();
		List<Observation> resourceUpdates = BaseSubscriptionsR4Test.ourObservationProvider.getResourceUpdates();

		assertEquals(1, resourceUpdates.size());
		assertEquals(observationIdPartitionOne.toString(), resourceUpdates.get(0).getId());

		String responseValue = resultParameters.getParameter().get(0).getValue().primitiveValue();
		assertThat(responseValue).contains("Subscription triggering job submitted as JOB ID");
	}

	@Test
	public void testManualTriggeredCrossPartitinedSubscriptionDoesMatchOnAllPartitions() throws Exception {
		mySubscriptionSettings.setCrossPartitionSubscriptionEnabled(true);
		String payload = "application/fhir+json";
		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";

		//Given: We store a resource in partition 2
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_2);
		final IFhirResourceDao observation = myDaoRegistry.getResourceDao("Observation");
		IIdType observationIdPartitionTwo = observation.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We store a similar resource in partition 1
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		IIdType observationIdPartitionOne = observation.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We create a subscription on the default partition
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_DEFAULT);
		Subscription subscription = newSubscription(criteria1, payload);
		subscription.addExtension(HapiExtensions.EXTENSION_SUBSCRIPTION_CROSS_PARTITION, new org.hl7.fhir.r4.model.BooleanType().setValue(true));
		IIdType subscriptionId = myDaoRegistry.getResourceDao("Subscription").create(subscription, mySrd).getId();
		waitForActivatedSubscriptionCount(1);

		ArrayList<IPrimitiveType<String>> searchUrlList = new ArrayList<>();
		searchUrlList.add(new StringDt("Observation?"));

		Parameters resultParameters = (Parameters) mySubscriptionTriggeringSvc.triggerSubscription(null, searchUrlList, subscriptionId, mySrd);
		mySubscriptionTriggeringSvc.runDeliveryPass();

		waitForQueueToDrain();
		List<Observation> resourceUpdates = BaseSubscriptionsR4Test.ourObservationProvider.getResourceUpdates();

		assertEquals(2, resourceUpdates.size());
		assertEquals(Stream.of(observationIdPartitionOne, observationIdPartitionTwo).map(Object::toString).sorted().toList(),
			resourceUpdates.stream().map(Resource::getId).sorted().toList());

		String responseValue = resultParameters.getParameter().get(0).getValue().primitiveValue();
		assertThat(responseValue).contains("Subscription triggering job submitted as JOB ID");
	}

	@Test
	public void testManualTriggeredSubscriptionWithCrossPartitionChecksBothPartitions() throws Exception {
		String payload = "application/fhir+json";
		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";

		//Given: We store a resource in partition 2
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_2);
		myDaoRegistry.getResourceDao("Observation").create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We store a similar resource in partition 1
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		myDaoRegistry.getResourceDao("Observation").create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId();

		//Given: We create a subscription on default partition
		Subscription theResource = newSubscription(criteria1, payload);
		theResource.addExtension(HapiExtensions.EXTENSION_SUBSCRIPTION_CROSS_PARTITION, new BooleanType(Boolean.TRUE));
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_DEFAULT);
		IIdType subscriptionId = myDaoRegistry.getResourceDao("Subscription").create(theResource, mySrd).getId();
		waitForActivatedSubscriptionCount(1);

		ArrayList<IPrimitiveType<String>> searchUrlList = new ArrayList<>();
		searchUrlList.add(new StringDt("Observation?"));

		myPartitionInterceptor.setRequestPartitionId(REQ_PART_DEFAULT);
		mySubscriptionTriggeringSvc.triggerSubscription(null, searchUrlList, subscriptionId, mySrd);
		mySubscriptionTriggeringSvc.runDeliveryPass();

		waitForQueueToDrain();
		List<Observation> resourceUpdates = BaseSubscriptionsR4Test.ourObservationProvider.getResourceUpdates();
		assertThat(resourceUpdates).hasSize(2);
	}

	@Test
	public void testManualTriggeredSubscriptionInPartition() throws Exception {
		String payload = "application/fhir+json";
		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";

		// Create the resource first
		DaoMethodOutcome observationOutcome = myDaoRegistry.getResourceDao("Observation").create(buildBaseObservation(code, "SNOMED-CT"), mySrd);

		Observation observation = (Observation) observationOutcome.getResource();

		// Create the subscription now
		DaoMethodOutcome subscriptionOutcome = myDaoRegistry.getResourceDao("Subscription").create(newSubscription(criteria1, payload), mySrd);

		Subscription subscription = (Subscription) subscriptionOutcome.getResource();

		waitForActivatedSubscriptionCount(1);

		ArrayList<IPrimitiveType<String>> resourceIdList = new ArrayList<>();
		resourceIdList.add(observation.getIdElement());


		Parameters resultParameters = (Parameters) mySubscriptionTriggeringSvc.triggerSubscription(resourceIdList, null, subscription.getIdElement(), mySrd);
		mySubscriptionTriggeringSvc.runDeliveryPass();

		waitForQueueToDrain();
		assertEquals(1, BaseSubscriptionsR4Test.ourObservationProvider.getCountUpdate());

		String responseValue = resultParameters.getParameter().get(0).getValue().primitiveValue();
		assertThat(responseValue).contains("Subscription triggering job submitted as JOB ID");
	}

	@Test
	public void testManualTriggeredSubscriptionByResourceIdDoesNotCrossPartitions() throws Exception {
		String payload = "application/fhir+json";
		String code = "1000000050";
		String criteria1 = "Observation?code=SNOMED-CT|" + code + "&_format=xml";

		// create resource in partition 1
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		IIdType observation1 = myDaoRegistry.getResourceDao("Observation")
			.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId().toUnqualifiedVersionless();

		// create resource in partition 2
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_2);
		IIdType observation2 = myDaoRegistry.getResourceDao("Observation")
			.create(buildBaseObservation(code, "SNOMED-CT"), mySrd).getId().toUnqualifiedVersionless();

		// create subscription in partition 1, no cross-partition
		myPartitionInterceptor.setRequestPartitionId(REQ_PART_1);
		IIdType subscriptionId = myDaoRegistry.getResourceDao("Subscription")
			.create(newSubscription(criteria1, payload), mySrd).getId();
		waitForActivatedSubscriptionCount(1);

		// trigger for both resources from the partition-1 job context
		ArrayList<IPrimitiveType<String>> resourceIdList = new ArrayList<>();
		resourceIdList.add(new StringDt(observation1.getValue()));
		resourceIdList.add(new StringDt(observation2.getValue()));
		Parameters resultParameters = (Parameters) mySubscriptionTriggeringSvc.triggerSubscription(resourceIdList, null, subscriptionId, mySrd);
		mySubscriptionTriggeringSvc.runDeliveryPass();
		waitForQueueToDrain();

		// only the partition-1 resource should be delivered
		assertEquals(1, BaseSubscriptionsR4Test.ourObservationProvider.getCountUpdate());
		String responseValue = resultParameters.getParameter().get(0).getValue().primitiveValue();
		assertThat(responseValue).contains("Subscription triggering job submitted as JOB ID");
	}

	@Test
	void testCreateWithMultiPartitionHeader_deliversOnlyToSubscriptionInStoragePartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient subscription
		useRequestHeaderPartitioning();
		createPatientSubscriptionInPartition(1, false);
		createPatientSubscriptionInPartition(2, false);
		waitForActivatedSubscriptionCount(2);

		// When: a Patient is created with X-Request-Partition-IDs "1,2", which stores it in partition 1 only
		myPatientDao.create(new Patient().setActive(true), createRequestDetailsWithPartitionHeader("1,2"));

		// Then: only the partition 1 subscription receives it
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("1");
	}

	@Test
	void testPatchWithMultiPartitionHeader_ofResourceInSecondPartition_deliversOnlyToSubscriptionInStoragePartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient subscription
		useRequestHeaderPartitioning();
		createPatientSubscriptionInPartition(1, false);
		createPatientSubscriptionInPartition(2, false);
		waitForActivatedSubscriptionCount(2);

		// Given: a Patient stored in partition 2
		IIdType patientId = createPatientInPartitionAndAwaitDelivery("2");

		// When: the Patient is patched with X-Request-Partition-IDs "1,2"
		String patchBody = "[{\"op\":\"replace\",\"path\":\"/active\",\"value\":false}]";
		myPatientDao.patch(patientId, null, PatchTypeEnum.JSON_PATCH, patchBody, null,
			createRequestDetailsWithPartitionHeader("1,2"));

		// Then: only the partition 2 subscription receives it
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("2");
	}

	@Test
	void testUpdateWithMultiPartitionHeader_deliversOnlyToSubscriptionInStoragePartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient subscription
		useRequestHeaderPartitioning();
		createPatientSubscriptionInPartition(1, false);
		createPatientSubscriptionInPartition(2, false);
		waitForActivatedSubscriptionCount(2);

		// Given: a Patient stored in partition 1. Update looks up the existing resource in the first partition of
		// the header only, so this is the only partition "1,2" can update.
		IIdType patientId = createPatientInPartitionAndAwaitDelivery("1");

		// When: the Patient is updated with X-Request-Partition-IDs "1,2"
		Patient updatedPatient = new Patient().setActive(false);
		updatedPatient.setId(patientId.toUnqualifiedVersionless());
		myPatientDao.update(updatedPatient, createRequestDetailsWithPartitionHeader("1,2"));

		// Then: only the partition 1 subscription receives it
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("1");
	}

	@Test
	void testDeleteWithMultiPartitionHeader_ofResourceInSecondPartition_deliversOnlyToSubscriptionInStoragePartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient
		// subscription that sends delete messages
		useRequestHeaderPartitioning();
		createPatientSubscriptionInPartition(1, true);
		createPatientSubscriptionInPartition(2, true);
		waitForActivatedSubscriptionCount(2);

		// Given: a Patient stored in partition 2
		IIdType patientId = createPatientInPartitionAndAwaitDelivery("2");

		// When: the Patient is deleted with X-Request-Partition-IDs "1,2"
		myPatientDao.delete(patientId, createRequestDetailsWithPartitionHeader("1,2"));

		// Then: only the partition 2 subscription receives the delete
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("2");
	}

	@Test
	void testTriggerAllSubscriptionsWithMultiPartitionHeader_deliversOnlyToSubscriptionInStoragePartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient subscription
		useRequestHeaderPartitioning();
		createPatientSubscriptionInPartition(1, false);
		createPatientSubscriptionInPartition(2, false);
		waitForActivatedSubscriptionCount(2);

		// Given: a Patient stored in partition 1
		IIdType patientId = createPatientInPartitionAndAwaitDelivery("1");

		// When: $trigger-subscription is called for the Patient without a subscription ID, with
		// X-Request-Partition-IDs "1,2"
		List<IPrimitiveType<String>> resourceIds = List.of(new StringDt(patientId.getValue()));
		mySubscriptionTriggeringSvc.triggerSubscription(
			resourceIds, null, null, createRequestDetailsWithPartitionHeader("1,2"));
		mySubscriptionTriggeringSvc.runDeliveryPass();

		// Then: only the partition 1 subscription receives it
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("1");
	}

	@Test
	void testTriggerSubscriptionWithMultiPartitionHeader_deliversOnlyResourcesInSubscriptionPartition() throws Exception {
		// Given: RequestHeaderPartitionInterceptor is registered, and partitions 1 and 2 each have a Patient subscription
		useRequestHeaderPartitioning();
		IIdType subscriptionId = createPatientSubscriptionInPartition(1, false);
		createPatientSubscriptionInPartition(2, false);
		waitForActivatedSubscriptionCount(2);

		// Given: a Patient stored in each partition
		IIdType patientInPartition1 = createPatientInPartitionAndAwaitDelivery("1");
		createPatientInPartitionAndAwaitDelivery("2");
		int updateCountBeforeTrigger = BaseSubscriptionsR4Test.ourPatientProvider.getResourceUpdates().size();

		// When: the partition 1 subscription is triggered for "Patient?" with X-Request-Partition-IDs "1,2", so the
		// triggering search finds the Patients in both partitions
		List<IPrimitiveType<String>> searchUrls = List.of(new StringDt("Patient?"));
		mySubscriptionTriggeringSvc.triggerSubscription(
			null, searchUrls, subscriptionId, createRequestDetailsWithPartitionHeader("1,2"));
		mySubscriptionTriggeringSvc.runDeliveryPass();

		// Then: the partition 1 subscription receives only the partition 1 Patient
		awaitDeliveriesAndDrain();
		assertThat(getDeliveringSubscriptionPartitions()).containsExactly("1");
		List<Patient> updates = BaseSubscriptionsR4Test.ourPatientProvider.getResourceUpdates();
		assertThat(updates.subList(updateCountBeforeTrigger, updates.size()))
			.extracting(patient -> patient.getIdElement().getIdPart())
			.containsExactly(patientInPartition1.getIdPart());
	}

	/**
	 * Replaces this class's fixed-partition interceptor with {@link RequestHeaderPartitionInterceptor}, which stores
	 * a resource in the first partition of the {@code X-Request-Partition-IDs} header but reads from all of them.
	 */
	private void useRequestHeaderPartitioning() {
		unregisterInterceptor(myPartitionInterceptor);
		myRequestHeaderPartitionInterceptor = new RequestHeaderPartitionInterceptor(myPartitionSettings);
		registerInterceptor(myRequestHeaderPartitionInterceptor);
	}

	private IIdType createPatientSubscriptionInPartition(int thePartitionId, boolean theSendDeleteMessages) {
		Subscription subscription = newSubscription("Patient?", "application/fhir+json");
		subscription.getChannel().addHeader(SUBSCRIPTION_PARTITION_HEADER + ": " + thePartitionId);
		if (theSendDeleteMessages) {
			subscription.getChannel().addExtension(HapiExtensions.EX_SEND_DELETE_MESSAGES, new BooleanType(true));
		}
		return mySubscriptionDao
			.create(subscription, createRequestDetailsWithPartitionHeader(Integer.toString(thePartitionId)))
			.getId();
	}

	private IIdType createPatientInPartitionAndAwaitDelivery(String thePartitionHeader) throws InterruptedException {
		IIdType patientId = myPatientDao
			.create(new Patient().setActive(true), createRequestDetailsWithPartitionHeader(thePartitionHeader))
			.getId()
			.toUnqualifiedVersionless();
		BaseSubscriptionsR4Test.ourPatientProvider.waitForUpdateCount(1);
		waitForQueueToDrain();
		BaseSubscriptionsR4Test.ourPatientProvider.clearCounts();
		BaseSubscriptionsR4Test.ourRestfulServer.getRequestHeaders().clear();
		return patientId;
	}

	/**
	 * Waits until at least one subscription has delivered, then lets the queues drain so that a delivery from a
	 * second subscription, if any, is also captured.
	 */
	private void awaitDeliveriesAndDrain() throws InterruptedException {
		await().until(() -> !getDeliveringSubscriptionPartitions().isEmpty());
		waitForQueueToDrain();
	}

	/**
	 * @return the partition of each subscription that delivered a request, read from the channel header that
	 * {@link #createPatientSubscriptionInPartition(int, boolean)} puts on each subscription
	 */
	private List<String> getDeliveringSubscriptionPartitions() {
		String prefix = SUBSCRIPTION_PARTITION_HEADER + ": ";
		return BaseSubscriptionsR4Test.ourRestfulServer.getRequestHeaders().stream()
			.flatMap(List::stream)
			.filter(header -> header.startsWith(prefix))
			.map(header -> header.substring(prefix.length()))
			.toList();
	}

	private RequestDetails createRequestDetailsWithPartitionHeader(String theCommaSeparatedPartitionIds) {
		ServletRequestDetails requestDetails = new ServletRequestDetails(mySrdInterceptorService);
		requestDetails.setServletRequest(new MockHttpServletRequest());
		requestDetails.setServer(new RestfulServer(myFhirContext));
		requestDetails.addHeader(Constants.HEADER_X_REQUEST_PARTITION_IDS, theCommaSeparatedPartitionIds);
		return requestDetails;
	}

	@Interceptor
	public static class MyReadWriteInterceptor {
		private RequestPartitionId myReadPartitionId;

		public void setRequestPartitionId(RequestPartitionId theRequestPartitionId) {
			myReadPartitionId = theRequestPartitionId;
		}

		@Hook(Pointcut.STORAGE_PARTITION_IDENTIFY_READ)
		public RequestPartitionId read(ServletRequestDetails theSrd) {
			RequestPartitionId retVal = myReadPartitionId;
			ourLog.info("Returning partition for read: {}", retVal);
			return retVal;
		}

		@Hook(Pointcut.STORAGE_PARTITION_IDENTIFY_CREATE)
		public RequestPartitionId create(ServletRequestDetails theSrd) {
			RequestPartitionId retVal = myReadPartitionId;
			ourLog.info("Returning partition for write: {}", retVal);
			return retVal;
		}

		@Hook(Pointcut.STORAGE_PARTITION_IDENTIFY_ANY)
		public RequestPartitionId any() {
			return myReadPartitionId;
		}
	}
}
