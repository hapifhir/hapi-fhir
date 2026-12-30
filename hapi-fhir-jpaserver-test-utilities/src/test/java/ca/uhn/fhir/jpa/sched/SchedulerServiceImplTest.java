package ca.uhn.fhir.jpa.sched;

import ca.uhn.fhir.jpa.model.sched.HapiJob;
import ca.uhn.fhir.jpa.model.sched.ISchedulerService;
import ca.uhn.fhir.jpa.model.sched.ScheduledJobDefinition;
import ca.uhn.fhir.util.StopWatch;
import ca.uhn.test.concurrency.PointcutLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.util.AopTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static ca.uhn.fhir.util.TestUtil.sleepAtLeast;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.DURATION;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@ContextConfiguration(classes = SchedulerServiceImplTest.TestConfiguration.class)
@ExtendWith(SpringExtension.class)
@DirtiesContext
public class SchedulerServiceImplTest {

	private static final Logger ourLog = LoggerFactory.getLogger(SchedulerServiceImplTest.class);
	public static final String SCHEDULED_JOB_ID = CountingJob.class.getName();
	private static final AtomicInteger ourNameCounter = new AtomicInteger();
	private static long ourTaskDelay;
	@Autowired
	private ISchedulerService mySvc;

	static PointcutLatch ourLatch = new PointcutLatch("schedulersvcimpltest-latch");

	@BeforeEach
	public void before() {
		ourTaskDelay = 0;
	}

	@Test
	public void testScheduleTask() {

		ScheduledJobDefinition def = buildJobDefinition();

		StopWatch sw = new StopWatch();
		mySvc.scheduleLocalJob(100, def);
		await().until(CountingJob.ourCount::get, count -> count > 5);

		ourLog.info("Fired {} times in {}", CountingJob.ourCount, sw);
		assertThat(sw.getMillis()).isGreaterThan(500L);
		assertThat(sw.getMillis()).isLessThan(1600L);
	}

	@Test
	public void triggerImmediately_runsJob() {
		ScheduledJobDefinition def = buildJobDefinition();

		StopWatch sw = new StopWatch();
		mySvc.scheduleLocalJob(100, def);
		for (int i = 0; i < 20; ++i) {
			mySvc.triggerLocalJobImmediately(def);
		}
		await().until(CountingJob.ourCount::get, count -> count > 25);

		ourLog.info("Fired {} times in {}", CountingJob.ourCount, sw);
		assertThat(sw.getMillis()).isGreaterThan(500L);
		assertThat(sw.getMillis()).isLessThan(1200L);

	}

	private static ScheduledJobDefinition buildJobDefinition() {
		return new ScheduledJobDefinition()
			.setId(SCHEDULED_JOB_ID + ourNameCounter.incrementAndGet())
			.setJobClass(CountingJob.class);
	}

	@Test
	public void testStopAndStartService() throws SchedulerException {

		ScheduledJobDefinition def = buildJobDefinition();

		BaseSchedulerServiceImpl svc = AopTestUtils.getTargetObject(mySvc);

		svc.stop();
		svc.create();
		svc.start();

		StopWatch sw = new StopWatch();
		mySvc.scheduleLocalJob(100, def);

		await().until(CountingJob.ourCount::get, count -> count > 5);

		ourLog.info("Fired {} times in {}", CountingJob.ourCount, sw);
		assertThat(sw.getMillis()).isGreaterThan(0L);
		assertThat(sw.getMillis()).isLessThan(1200L);
	}

	@Test
	public void testScheduleTaskLongRunningDoesntRunConcurrently() {
		ScheduledJobDefinition def = buildJobDefinition();
		ourTaskDelay = 500;

		StopWatch sw = new StopWatch();
		mySvc.scheduleLocalJob(100, def);

		await().until(CountingJob.ourCount::get, count -> count > 5);

		ourLog.info("Fired {} times in {}", CountingJob.ourCount, sw);
		assertThat(sw.getMillis()).isGreaterThan(3000L);
		assertThat(sw.getMillis()).isLessThan(3500L);
	}

	@Test
	public void testScheduleTaskLongRunningDoesntRunConcurrentlyWithTrigger() {
		ScheduledJobDefinition def = buildJobDefinition();
		ourTaskDelay = 500;

		StopWatch sw = new StopWatch();
		mySvc.scheduleLocalJob(100, def);
		mySvc.triggerLocalJobImmediately(def);
		mySvc.triggerLocalJobImmediately(def);

		await().until(CountingJob.ourCount::get, count -> count > 5);

		ourLog.info("Fired {} times in {}", CountingJob.ourCount, sw);
		assertThat(sw.getMillis()).isGreaterThan(3000L);
		assertThat(sw.getMillis()).isLessThan(3500L);
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	public void scheduleJob_withInvalidCronExpression_throws(boolean theUseClustered) {
		String cronExpression = "1";
		String methodName = new Exception()
			.getStackTrace()[0]
			.getMethodName();

		ScheduledJobDefinition definition = new ScheduledJobDefinition();
		definition.setId(methodName);
		definition.setJobClass(CronJob.class);

		// test
		try {
			if (theUseClustered) {
				mySvc.scheduleClusteredJob(cronExpression, definition);
			} else {
				mySvc.scheduleLocalJob(cronExpression, definition);
			}
		} catch (Exception ex) {
			assertTrue(ex.getMessage().contains("Invalid cron expression"));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	public void scheduleJob_withCronExpression_works(boolean theUseClustered) throws InterruptedException, SchedulerException {
		// setup
		String cronExpression = "0/1 * * * * ?"; // every second interval
		String methodName = new Exception()
			.getStackTrace()[0]
			.getMethodName();

		ScheduledJobDefinition definition = new ScheduledJobDefinition();
		definition.setId(methodName);
		definition.setJobClass(CronJob.class);

		// test
		ourLatch.setExpectAtLeast(1);

		if (theUseClustered) {
			mySvc.scheduleClusteredJob(cronExpression, definition);
		} else {
			mySvc.scheduleLocalJob(cronExpression, definition);
		}

		// verify
		/*
		 * We're ignoring the first call because
		 * we set it to fire "now", and that might be < 1 second.
		 *
		 * We also have to be careful because scheduler will fire
		 * once immediately upon scheduling, and then on the exact second (.000ms) afterwards.
		 * This means that the first 'wait' is not enough.
		 *
		 * it also means that our gap should be tolerant of a little bit of time before or after.
		 * So we'll verify to within 1s around the expected next second.
		 */
		ourLatch.awaitExpected();

		ourLatch.setExpectAtLeast(1);
		ourLatch.awaitExpected();

		Instant now = Instant.now();

		ourLatch.setExpectAtLeast(1);
		ourLatch.awaitExpected();
		long elapsedTime = Duration.between(now, Instant.now()).toMillis();
		assertThat(elapsedTime).isBetween(500L, 1500L);

		// verify correct scheduler
		Set<JobKey> keys = theUseClustered ? mySvc.getClusteredJobKeysForUnitTest()
			: mySvc.getLocalJobKeysForUnitTest();
		assertFalse(keys.isEmpty());
		assertTrue(keys.stream()
			.anyMatch(key -> key.getName().equals(methodName)));
	}

	@Test
	public void unscheduleClusteredJobs_withReturnedKey_unschedulesOnlyThatJob() throws SchedulerException {
		// setup
		ScheduledJobDefinition keptDef = new ScheduledJobDefinition()
			.setId("kept-clustered-job")
			.setJobClass(CountingIntervalJob.class);
		ScheduledJobDefinition removedDef = new ScheduledJobDefinition()
			.setId("removed-clustered-job")
			.setJobClass(CountingIntervalJob.class);

		mySvc.scheduleClusteredJob(60000, keptDef);
		TriggerKey removedKey = mySvc.scheduleClusteredJob(60000, removedDef);

		assertThat(mySvc.getClusteredJobKeysForUnitTest())
			.extracting(JobKey::getName)
			.contains("kept-clustered-job", "removed-clustered-job");

		// execute
		mySvc.unscheduleClusteredJobs(removedKey);

		// validate
		assertThat(mySvc.getClusteredJobKeysForUnitTest())
			.extracting(JobKey::getName)
			.contains("kept-clustered-job")
			.doesNotContain("removed-clustered-job");
	}

	@Test
	public void scheduleJob_withSchedulingDisabled_returnsDefinitionKeyWithDefaultGroup() {
		// setup
		HapiSchedulerServiceImpl svc = new HapiSchedulerServiceImpl();
		svc.setLocalSchedulingEnabled(false);
		svc.setDefaultGroup("HAPI");

		// execute
		TriggerKey localIntervalKey = svc.scheduleLocalJob(100, new ScheduledJobDefinition().setId("local-interval").setJobClass(CountingJob.class));
		TriggerKey clusteredIntervalKey = svc.scheduleClusteredJob(100, new ScheduledJobDefinition().setId("clustered-interval").setJobClass(CountingJob.class));
		TriggerKey localCronKey = svc.scheduleLocalJob("0/1 * * * * ?", new ScheduledJobDefinition().setId("local-cron").setJobClass(CountingJob.class));
		TriggerKey clusteredCronKey = svc.scheduleClusteredJob("0/1 * * * * ?", new ScheduledJobDefinition().setId("clustered-cron").setJobClass(CountingJob.class));

		// validate
		assertEquals(new TriggerKey("local-interval", "HAPI"), localIntervalKey);
		assertEquals(new TriggerKey("clustered-interval", "HAPI"), clusteredIntervalKey);
		assertEquals(new TriggerKey("local-cron", "HAPI"), localCronKey);
		assertEquals(new TriggerKey("clustered-cron", "HAPI"), clusteredCronKey);
	}

	@Test
	public void testIntervalJob() {

		ScheduledJobDefinition def = new ScheduledJobDefinition()
			.setId(CountingIntervalJob.class.getName())
			.setJobClass(CountingIntervalJob.class);
		ourTaskDelay = 500;

		mySvc.scheduleLocalJob(100, def);

		sleepAtLeast(2000);

		ourLog.info("Fired {} times", CountingIntervalJob.ourCount);

		await().until(() -> CountingIntervalJob.ourCount, count -> count >= 2);
		assertThat(CountingIntervalJob.ourCount).isLessThan(6);
	}

	@AfterEach
	public void after() throws SchedulerException {
		CountingJob.resetCount();
		CountingIntervalJob.ourCount = 0;
		mySvc.purgeAllScheduledJobsForUnitTest();
		CronJob.ourCount.set(0);
		ourLatch.clear();
	}

	@DisallowConcurrentExecution
	public static class CountingJob implements Job, ApplicationContextAware {

		private static AtomicInteger ourCount = new AtomicInteger();
		private static boolean ourRunning = false;

		@Autowired
		@Qualifier("stringBean")
		private String myStringBean;
		private ApplicationContext myAppCtx;

		public static void resetCount() {
			ourCount = new AtomicInteger();
		}

		@Override
		public void execute(JobExecutionContext theContext) {
			if (ourRunning) {
				fail("");
			}
			ourRunning = true;
			if (!"String beans are good.".equals(myStringBean)) {
				fail("Did not autowire stringBean correctly, found: " + myStringBean);
			}
			if (myAppCtx == null) {
				fail("Did not populate appctx");
			}
			if (ourTaskDelay > 0) {
				ourLog.info("Job has fired, going to sleep for {}ms", ourTaskDelay);
				sleepAtLeast(ourTaskDelay);
				ourLog.info("Done sleeping");
			} else {
				ourLog.info("Job has fired...");
			}
			ourCount.incrementAndGet();
			ourRunning = false;
		}

		@Override
		public void setApplicationContext(ApplicationContext theAppCtx) throws BeansException {
			myAppCtx = theAppCtx;
		}
	}

	public static class CronJob implements HapiJob {

		static AtomicInteger ourCount = new AtomicInteger();

		@Override
		public void execute(JobExecutionContext context) throws JobExecutionException {
			ourLog.info("Cron job has fired");
			ourLatch.call(ourCount.incrementAndGet());
		}
	}

	public static class CountingIntervalJob implements HapiJob {

		private static int ourCount;

		@Autowired
		@Qualifier("stringBean")
		private String myStringBean;
		private ApplicationContext myAppCtx;

		@Override
		public void execute(JobExecutionContext theContext) {
			ourLog.info("Job has fired, going to sleep for {}ms", ourTaskDelay);
			sleepAtLeast(ourTaskDelay);
			ourCount++;
		}
	}

	@Configuration
	public static class TestConfiguration {

		@Bean
		public ISchedulerService schedulerService() {
			return new HapiSchedulerServiceImpl();
		}

		@Bean
		public String stringBean() {
			return "String beans are good.";
		}

		@Bean
		public AutowiringSpringBeanJobFactory springBeanJobFactory() {
			return new AutowiringSpringBeanJobFactory();
		}

	}
}
