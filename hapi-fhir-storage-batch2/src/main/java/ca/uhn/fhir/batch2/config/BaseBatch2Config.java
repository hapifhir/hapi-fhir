/*-
 * #%L
 * HAPI FHIR JPA Server - Batch2 Task Processor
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
package ca.uhn.fhir.batch2.config;

import ca.uhn.fhir.batch2.api.IJobCoordinator;
import ca.uhn.fhir.batch2.api.IJobMaintenanceService;
import ca.uhn.fhir.batch2.api.IJobPartitionProvider;
import ca.uhn.fhir.batch2.api.IJobPersistence;
import ca.uhn.fhir.batch2.api.IJobStepExecutionServices;
import ca.uhn.fhir.batch2.api.IReductionStepExecutorService;
import ca.uhn.fhir.batch2.channel.BatchJobSender;
import ca.uhn.fhir.batch2.coordinator.DefaultJobPartitionProvider;
import ca.uhn.fhir.batch2.coordinator.DefaultJobStepExecutionServices;
import ca.uhn.fhir.batch2.coordinator.JobCoordinatorImpl;
import ca.uhn.fhir.batch2.coordinator.JobDefinitionRegistry;
import ca.uhn.fhir.batch2.coordinator.ReductionStepExecutorServiceImpl;
import ca.uhn.fhir.batch2.coordinator.WorkChannelMessageListener;
import ca.uhn.fhir.batch2.coordinator.WorkChunkProcessor;
import ca.uhn.fhir.batch2.maintenance.JobMaintenanceServiceImpl;
import ca.uhn.fhir.batch2.maintenance.WorkChunkHeartbeatService;
import ca.uhn.fhir.batch2.model.JobWorkNotification;
import ca.uhn.fhir.batch2.model.JobWorkNotificationJsonMessage;
import ca.uhn.fhir.broker.api.ChannelConsumerSettings;
import ca.uhn.fhir.broker.api.ChannelProducerSettings;
import ca.uhn.fhir.broker.api.IBrokerClient;
import ca.uhn.fhir.broker.api.IChannelConsumer;
import ca.uhn.fhir.broker.api.IChannelProducer;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.api.IInterceptorBroadcaster;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.model.sched.ISchedulerService;
import ca.uhn.fhir.jpa.partition.IRequestPartitionHelperSvc;
import ca.uhn.fhir.jpa.searchparam.MatchUrlService;
import jakarta.annotation.Nonnull;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public abstract class BaseBatch2Config {

	public static final String CHANNEL_NAME = "batch2-work-notification";

	/**
	 * A provider because subclasses declare the {@link IJobPersistence} bean themselves: injecting that bean here would
	 * make the configuration depend on itself, and the application context would not start if the bean were requested
	 * before the configuration exists.
	 */
	@Autowired
	ObjectProvider<IJobPersistence> myJobPersistenceProvider;

	@Autowired
	IBrokerClient myBrokerClient;

	@Autowired
	IHapiTransactionService myHapiTransactionService;

	@Autowired
	private IInterceptorService myInterceptorService;

	@Bean
	public JobDefinitionRegistry batch2JobDefinitionRegistry() {
		return new JobDefinitionRegistry();
	}

	@Bean
	public WorkChunkProcessor jobStepExecutorService(
			BatchJobSender theBatchJobSender,
			IJobStepExecutionServices theJobStepExecutionServices,
			IReductionStepExecutorService theReductionStepExecutorService) {
		return new WorkChunkProcessor(
				myJobPersistenceProvider.getObject(),
				theBatchJobSender,
				myHapiTransactionService,
				theJobStepExecutionServices,
				theReductionStepExecutorService);
	}

	@Bean
	public BatchJobSender batchJobSender() {
		return new BatchJobSender(batch2ProcessingChannelProducer(myBrokerClient));
	}

	@Bean
	public IJobCoordinator batch2JobCoordinator(
			JobDefinitionRegistry theJobDefinitionRegistry, IHapiTransactionService theTransactionService) {
		return new JobCoordinatorImpl(
				myJobPersistenceProvider.getObject(),
				theJobDefinitionRegistry,
				theTransactionService,
				myInterceptorService);
	}

	@Bean
	public IReductionStepExecutorService reductionStepExecutorService(
			IJobPersistence theJobPersistence,
			IHapiTransactionService theTransactionService,
			JobDefinitionRegistry theJobDefinitionRegistry,
			IJobStepExecutionServices theJobStepExecutionServices,
			WorkChunkHeartbeatService theWorkChunkHeartbeatService) {
		return new ReductionStepExecutorServiceImpl(
				theJobPersistence,
				theTransactionService,
				theJobDefinitionRegistry,
				theJobStepExecutionServices,
				myInterceptorService,
				theWorkChunkHeartbeatService);
	}

	@Bean
	public IJobMaintenanceService batch2JobMaintenanceService(
			ISchedulerService theSchedulerService,
			JobDefinitionRegistry theJobDefinitionRegistry,
			JpaStorageSettings theStorageSettings,
			BatchJobSender theBatchJobSender,
			IReductionStepExecutorService theReductionStepExecutorService,
			IJobStepExecutionServices theJobStepExecutionServices) {
		return new JobMaintenanceServiceImpl(
				theSchedulerService,
				myJobPersistenceProvider.getObject(),
				theStorageSettings,
				theJobDefinitionRegistry,
				theBatchJobSender,
				theReductionStepExecutorService,
				myInterceptorService,
				theJobStepExecutionServices);
	}

	@Bean
	public IChannelProducer<JobWorkNotification> batch2ProcessingChannelProducer(IBrokerClient theBrokerClient) {
		ChannelProducerSettings settings =
				new ChannelProducerSettings().setConcurrentConsumers(getConcurrentConsumers());

		return theBrokerClient.getOrCreateProducer(CHANNEL_NAME, JobWorkNotificationJsonMessage.class, settings);
	}

	@Bean
	public WorkChannelMessageListener workChannelMessageListener(
			@Nonnull IJobPersistence theJobPersistence,
			@Nonnull JobDefinitionRegistry theJobDefinitionRegistry,
			@Nonnull BatchJobSender theBatchJobSender,
			@Nonnull WorkChunkProcessor theExecutorSvc,
			@Nonnull IJobMaintenanceService theJobMaintenanceService,
			IHapiTransactionService theHapiTransactionService,
			IInterceptorBroadcaster theInterceptorBroadcaster,
			WorkChunkHeartbeatService theWorkChunkHeartbeatService,
			IJobStepExecutionServices theJobStepExecutionServices) {
		return new WorkChannelMessageListener(
				theJobPersistence,
				theJobDefinitionRegistry,
				theBatchJobSender,
				theExecutorSvc,
				theJobMaintenanceService,
				theHapiTransactionService,
				theInterceptorBroadcaster,
				myInterceptorService,
				theWorkChunkHeartbeatService,
				theJobStepExecutionServices);
	}

	@Bean
	public WorkChunkHeartbeatService workchunkHeartbeatService(ISchedulerService theSchedulerSvc) {
		return new WorkChunkHeartbeatService(theSchedulerSvc);
	}

	/**
	 * Spring ensures SmartInitializingSingleton is created/run after
	 * all non-lazy beans in this class (and inheriters) are instantiated.
	 * This allows us to set the property, even if this class is overwritten.
	 *
	 * In this case, we're using the SmartInitializingSingleton because we need
	 * to pull the AckTimeout from the backing broker configs (kafka, pulsar, whatever).
	 *
	 * And that can't happen until we have constructed a broker to begin with.
	 */
	@Bean
	public SmartInitializingSingleton batch2AckTimeoutInitializer(
			WorkChannelMessageListener theWorkChannelMessageListener,
			IChannelConsumer<JobWorkNotification> theChannelConsumer,
			WorkChunkHeartbeatService theWorkChunkHeartbeatService) {
		return () -> {
			theWorkChannelMessageListener.setAckTimeout(theChannelConsumer.getAckTimeout());
			theWorkChunkHeartbeatService.setAckTimeout(theChannelConsumer.getAckTimeout());
		};
	}

	@Bean
	public IChannelConsumer<JobWorkNotification> batch2ProcessingChannelConsumer(
			IBrokerClient theBrokerClient, WorkChannelMessageListener theWorkChannelMessageListener) {
		ChannelConsumerSettings settings = new ChannelConsumerSettings();
		settings.setConcurrentConsumers(getConcurrentConsumers());
		return theBrokerClient.getOrCreateConsumer(
				CHANNEL_NAME, JobWorkNotificationJsonMessage.class, theWorkChannelMessageListener, settings);
	}

	@Bean
	public Batch2JobRegisterer batch2JobRegisterer() {
		return new Batch2JobRegisterer();
	}

	/**
	 * Can be overridden
	 */
	protected int getConcurrentConsumers() {
		return 4;
	}

	@Bean
	public IJobPartitionProvider jobPartitionProvider(
			FhirContext theFhirContext,
			IRequestPartitionHelperSvc theRequestPartitionHelperSvc,
			MatchUrlService theMatchUrlService) {
		return new DefaultJobPartitionProvider(theFhirContext, theRequestPartitionHelperSvc, theMatchUrlService);
	}

	@Bean
	public IJobStepExecutionServices jobStepExecutionServices(IInterceptorBroadcaster theInterceptorBroadcaster) {
		return new DefaultJobStepExecutionServices(theInterceptorBroadcaster);
	}
}
