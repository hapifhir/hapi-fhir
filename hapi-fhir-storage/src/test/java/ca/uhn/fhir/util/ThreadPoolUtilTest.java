package ca.uhn.fhir.util;

import ca.uhn.fhir.jpa.search.reindex.BlockPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.*;

class ThreadPoolUtilTest {

	private final AtomicInteger myCounter = new AtomicInteger(0);
	private final AtomicInteger myActiveThreads = new AtomicInteger(0);
	private final AtomicInteger myMaxActiveThreads = new AtomicInteger(0);

	@Test
	void testExecute_ZeroCoreThreads_OneMaxThread_LongQueue_ShouldUseOneThread() {
		ThreadPoolTaskExecutor pool = ThreadPoolUtil.newThreadPool(0, 1, "test-", 1000, new BlockPolicy());
		try {
			for (int i = 0; i < 5; i++) {
				pool.submit(new MyTask());
			}

			await().atMost(Duration.ofSeconds(3)).until(myCounter::get, equalTo(5));
			assertEquals(1, myMaxActiveThreads.get());

		} finally {
			pool.shutdown();
		}
	}

	@Test
	void testExecute_ZeroCoreThreads_TenMaxThread_LongQueue_ShouldUseTenThreads() {
		ThreadPoolTaskExecutor pool = ThreadPoolUtil.newThreadPool(0, 10, "test-", 1000, new BlockPolicy());
		try {
			for (int i = 0; i < 20; i++) {
				pool.submit(new MyTask());
			}

			await().atMost(Duration.ofSeconds(10)).until(myCounter::get, equalTo(20));
			assertEquals(10, myMaxActiveThreads.get());

		} finally {
			pool.shutdown();
		}
	}

	@Test
	void testExecute_ZeroCoreThreads_UnlimitedMaxThread_NoQueue_ShouldUseTwentyThreads() {
		ThreadPoolTaskExecutor pool = ThreadPoolUtil.newThreadPool(0, 1000, "test-", 0, new BlockPolicy());
		try {
			for (int i = 0; i < 20; i++) {
				pool.submit(new MyTask());
			}

			await().atMost(Duration.ofSeconds(10)).until(myCounter::get, equalTo(20));
			assertEquals(20, myMaxActiveThreads.get());

		} finally {
			pool.shutdown();
		}
	}

	@Test
	void testRejectCoreThreadLargerThanMax() {
		assertThatThrownBy(()->ThreadPoolUtil.newThreadPool(10, 1, "test-", 0, new BlockPolicy()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("The max pool size must be greater than or equal to the core pool size");
	}

	@Test
	void testRejectCoreThreadBelowZero() {
		assertThatThrownBy(()->ThreadPoolUtil.newThreadPool(-1, 1, "test-", 0, new BlockPolicy()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("The core pool size must be >= 0");
	}

	@Test
	void testRejectMaxThreadSizeLessThanOne() {
		assertThatThrownBy(()->ThreadPoolUtil.newThreadPool(0, 0, "test-", 0, new BlockPolicy()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("The max pool size must be >= 1");
	}

	@Test
	void testRejectQueueCapacityLessThanZero() {
		assertThatThrownBy(()->ThreadPoolUtil.newThreadPool(1, 1, "test-", -1, new BlockPolicy()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("The queue capacity must be >= 0");
	}

	@Test
	void testExecute_ZeroCoreThreads_TenMaxThreads_LongQueue_BurstWithIdleWorker_ShouldGrowPool() {
		ThreadPoolTaskExecutor pool = ThreadPoolUtil.newThreadPool(0, 10, "test-", 1000, new BlockPolicy());
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger started = new AtomicInteger(0);
		try {
			// Warm the pool so exactly one idle worker is left behind
			pool.submit(() -> {});
			await().atMost(Duration.ofSeconds(3))
				.until(() -> pool.getPoolSize() == 1 && pool.getActiveCount() == 0);

			for (int i = 0; i < 10; i++) {
				pool.submit(() -> {
					started.incrementAndGet();
					release.await();
					return null;
				});
			}

			await().atMost(Duration.ofSeconds(5)).until(started::get, equalTo(10));
			assertThat(pool.getPoolSize()).isEqualTo(10);
			assertThat(pool.getQueueSize()).isZero();

		} finally {
			release.countDown();
			pool.shutdown();
		}
	}


	private class MyTask implements Runnable {

		@Override
		public void run() {
			myActiveThreads.incrementAndGet();
			TestUtil.sleepAtLeast(250, false);

			myCounter.incrementAndGet();
			myMaxActiveThreads.set(Math.max(myMaxActiveThreads.get(), myActiveThreads.get()));

			TestUtil.sleepAtLeast(250, false);
			myActiveThreads.decrementAndGet();
		}

	}

}
