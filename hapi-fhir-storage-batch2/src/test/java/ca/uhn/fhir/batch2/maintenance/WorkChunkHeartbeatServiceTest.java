package ca.uhn.fhir.batch2.maintenance;

import ca.uhn.fhir.batch2.api.IWorkChunkPersistence;
import ca.uhn.fhir.jpa.sched.AutowiringSpringBeanJobFactory;
import ca.uhn.fhir.jpa.sched.HapiSchedulerServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.quartz.JobKey;
import org.quartz.SchedulerException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// Created by Claude Opus 5.5
@ContextConfiguration(classes = WorkChunkHeartbeatServiceTest.TestConfiguration.class)
@ExtendWith(SpringExtension.class)
@DirtiesContext
public class WorkChunkHeartbeatServiceTest {

	private static final String INSTANCE_ID = "instance-id";
	private static final String CHUNK_ID = "chunk-id";

	@Autowired
	private HapiSchedulerServiceImpl mySchedulerSvc;

	@Autowired
	private WorkChunkHeartbeatService myHeartbeatSvc;

	@AfterEach
	public void after() throws SchedulerException {
		mySchedulerSvc.purgeAllScheduledJobsForUnitTest();
	}

	/**
	 * Covers no default group (Quartz's DEFAULT group), the HAPI JPA default group,
	 * and a group named after a module id, as CDR uses. The heartbeat uses its own
	 * group regardless of the scheduler's default.
	 */
	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"HAPI", "persistence"})
	public void closeHandle_withDefaultGroup_unschedulesHeartbeat(String theDefaultGroup) throws SchedulerException {
		// setup
		mySchedulerSvc.setDefaultGroup(theDefaultGroup);
		JobKey heartbeatJobKey =
				new JobKey(heartbeatJobName(INSTANCE_ID, CHUNK_ID), WorkChunkHeartbeatService.WORKCHUNK_HEARTBEAT_GROUP);

		WorkChunkHeartbeatService.HeartbeatHandle handle = myHeartbeatSvc.scheduleHeartbeatJob(INSTANCE_ID, CHUNK_ID);

		assertThat(mySchedulerSvc.getLocalJobKeysForUnitTest()).contains(heartbeatJobKey);

		// execute
		handle.close();

		// validate
		assertThat(mySchedulerSvc.getLocalJobKeysForUnitTest()).doesNotContain(heartbeatJobKey);
	}

	@Test
	public void closeHandle_withOtherHeartbeatsScheduled_keepsOtherHeartbeats() throws SchedulerException {
		// setup
		mySchedulerSvc.setDefaultGroup("HAPI");

		myHeartbeatSvc.scheduleHeartbeatJob(INSTANCE_ID, "other-chunk-id");
		myHeartbeatSvc.scheduleHeartbeatJob("other-instance-id", CHUNK_ID);
		WorkChunkHeartbeatService.HeartbeatHandle handle = myHeartbeatSvc.scheduleHeartbeatJob(INSTANCE_ID, CHUNK_ID);

		// execute
		handle.close();

		// validate
		assertThat(mySchedulerSvc.getLocalJobKeysForUnitTest())
				.extracting(JobKey::getName)
				.containsExactlyInAnyOrder(
						heartbeatJobName(INSTANCE_ID, "other-chunk-id"),
						heartbeatJobName("other-instance-id", CHUNK_ID));
	}

	private static String heartbeatJobName(String theInstanceId, String theChunkId) {
		return WorkChunkHeartbeatService.SCHEDULED_JOB_ID_PREFIX + "-" + theInstanceId + "-" + theChunkId;
	}

	@Configuration
	public static class TestConfiguration {

		@Bean
		public HapiSchedulerServiceImpl schedulerService() {
			return new HapiSchedulerServiceImpl();
		}

		@Bean
		public AutowiringSpringBeanJobFactory springBeanJobFactory() {
			return new AutowiringSpringBeanJobFactory();
		}

		@Bean
		public IWorkChunkPersistence workChunkPersistence() {
			return mock(IWorkChunkPersistence.class);
		}

		@Bean
		public WorkChunkHeartbeatService workChunkHeartbeatService(HapiSchedulerServiceImpl theSchedulerSvc) {
			return new WorkChunkHeartbeatService(theSchedulerSvc);
		}
	}
}
