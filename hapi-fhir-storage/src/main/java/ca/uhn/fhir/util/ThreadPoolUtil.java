/*-
 * #%L
 * HAPI FHIR Storage api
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
package ca.uhn.fhir.util;

import ca.uhn.fhir.jpa.search.reindex.BlockPolicy;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.Validate;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;

public final class ThreadPoolUtil {
	private ThreadPoolUtil() {}

	/**
	 * Creates a fixed-size thread pool with {@literal thePoolSize} threads
	 * and an unlimited-length work queue.
	 *
	 * @param thePoolSize         The number of threads in the pool
	 * @param theThreadNamePrefix Threads in the pool will be named with this prefix followed by a dash and a number
	 * @since 8.4.0
	 */
	@Nonnull
	public static ThreadPoolTaskExecutor newThreadPool(int thePoolSize, String theThreadNamePrefix) {
		return newThreadPool(thePoolSize, thePoolSize, theThreadNamePrefix, 0);
	}

	/**
	 * Creates a scalable thread pool with {@literal theCorePoolSize} threads
	 * always created, and up to {@literal theMaxPoolSize} threads when needed.
	 * No queue is present, so submitting jobs will block if all threads are
	 * currently busy.
	 *
	 * @param theCorePoolSize     The number of steady state threads in the pool
	 * @param theMaxPoolSize      The maximum number of threads in the pool
	 * @param theThreadNamePrefix Threads in the pool will be named with this prefix followed by a dash and a number
	 * @since 8.4.0
	 */
	@Nonnull
	public static ThreadPoolTaskExecutor newThreadPool(
			int theCorePoolSize, int theMaxPoolSize, String theThreadNamePrefix) {
		return newThreadPool(theCorePoolSize, theMaxPoolSize, theThreadNamePrefix, 0);
	}

	/**
	 * Creates a scalable thread pool with {@literal theCorePoolSize} threads
	 * always created, and up to {@literal theMaxPoolSize} threads when needed.
	 * If {@literal theQueueCapacity} is greater than zero, a queue of this size
	 * will be used to enqueue any submitted jobs if all threads are currently busy.
	 * <p>
	 * The executor will prefer to grow the pool however, so for example if
	 * {@literal theCorePoolSize} is set to 10 and {@literal theMaxPoolSize} is set
	 * to 20:
	 * <ul>
	 *     <li>When 10 threads are currently executing and a new task
	 *     is submitted, the pool will be expanded immediately.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are currently executing and a new task
	 *     is submitted, the task will be placed on the queue and executed
	 *     as soon as a thread becomes free.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are present but no more tasks remain, the
	 *     pool will be scaled back down to 10 threads.</li>
	 * </ul>
	 * </p>
	 *
	 * @param theCorePoolSize     The number of steady state threads in the pool
	 * @param theMaxPoolSize      The maximum number of threads in the pool
	 * @param theThreadNamePrefix Threads in the pool will be named with this prefix followed by a dash and a number
	 * @since 8.4.0
	 */
	@Nonnull
	public static ThreadPoolTaskExecutor newThreadPool(
			int theCorePoolSize, int theMaxPoolSize, String theThreadNamePrefix, int theQueueCapacity) {
		return newThreadPool(
				theCorePoolSize, theMaxPoolSize, theThreadNamePrefix, theQueueCapacity, null, new BlockPolicy());
	}

	/**
	 * Creates a scalable thread pool with {@literal theCorePoolSize} threads
	 * always created, and up to {@literal theMaxPoolSize} threads when needed.
	 * If {@literal theQueueCapacity} is greater than zero, a queue of this size
	 * will be used to enqueue any submitted jobs if all threads are currently busy.
	 * <p>
	 * The executor will prefer to grow the pool however, so for example if
	 * {@literal theCorePoolSize} is set to 10 and {@literal theMaxPoolSize} is set
	 * to 20:
	 * <ul>
	 *     <li>When 10 threads are currently executing and a new task
	 *     is submitted, the pool will be expanded immediately.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are currently executing and a new task
	 *     is submitted, the task will be placed on the queue and executed
	 *     as soon as a thread becomes free.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are present but no more tasks remain, the
	 *     pool will be scaled back down to 10 threads.</li>
	 * </ul>
	 * </p>
	 *
	 * @param theCorePoolSize             The number of steady state threads in the pool
	 * @param theMaxPoolSize              The maximum number of threads in the pool
	 * @param theThreadNamePrefix         Threads in the pool will be named with this prefix followed by a dash and a number
	 * @param theRejectedExecutionHandler Handles the situation where all threads as busy and the queue is full.
	 * @since 8.4.0
	 */
	@Nonnull
	public static ThreadPoolTaskExecutor newThreadPool(
			int theCorePoolSize,
			int theMaxPoolSize,
			String theThreadNamePrefix,
			int theQueueCapacity,
			RejectedExecutionHandler theRejectedExecutionHandler) {
		return newThreadPool(
				theCorePoolSize,
				theMaxPoolSize,
				theThreadNamePrefix,
				theQueueCapacity,
				null,
				theRejectedExecutionHandler);
	}

	/**
	 * Creates a scalable thread pool with {@literal theCorePoolSize} threads
	 * always created, and up to {@literal theMaxPoolSize} threads when needed.
	 * If {@literal theQueueCapacity} is greater than zero, a queue of this size
	 * will be used to enqueue any submitted jobs if all threads are currently busy.
	 * <p>
	 * The executor will prefer to grow the pool however, so for example if
	 * {@literal theCorePoolSize} is set to 10 and {@literal theMaxPoolSize} is set
	 * to 20:
	 * <ul>
	 *     <li>When 10 threads are currently executing and a new task
	 *     is submitted, the pool will be expanded immediately.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are currently executing and a new task
	 *     is submitted, the task will be placed on the queue and executed
	 *     as soon as a thread becomes free.</li>
	 * </ul>
	 * <ul>
	 *     <li>When 20 threads are present but no more tasks remain, the
	 *     pool will be scaled back down to 10 threads.</li>
	 * </ul>
	 * </p>
	 *
	 * @param theCorePoolSize             The number of steady state threads in the pool
	 * @param theMaxPoolSize              The maximum number of threads in the pool
	 * @param theThreadNamePrefix         Threads in the pool will be named with this prefix followed by a dash and a number
	 * @param theRejectedExecutionHandler Handles the situation where all threads as busy and the queue is full.
	 * @param theTaskDecorator            Can be used to decordate the {@link Runnable} executor for a tasl
	 * @since 8.4.0
	 */
	@Nonnull
	public static ThreadPoolTaskExecutor newThreadPool(
			int theCorePoolSize,
			int theMaxPoolSize,
			@Nonnull String theThreadNamePrefix,
			int theQueueCapacity,
			@Nullable TaskDecorator theTaskDecorator,
			@Nullable RejectedExecutionHandler theRejectedExecutionHandler) {
		Validate.isTrue(
				theCorePoolSize <= theMaxPoolSize,
				"The max pool size must be greater than or equal to the core pool size");
		Validate.isTrue(theCorePoolSize >= 0, "The core pool size must be >= 0");
		Validate.isTrue(theMaxPoolSize >= 1, "The max pool size must be >= 1");
		Validate.isTrue(theQueueCapacity >= 0, "The queue capacity must be >= 0");
		Validate.notBlank(theThreadNamePrefix, "Thread name prefix must not be blank");
		String threadNamePrefix = theThreadNamePrefix;
		if (!threadNamePrefix.endsWith("-")) {
			threadNamePrefix = threadNamePrefix + "-";
		}
		EagerThreadPoolTaskExecutor asyncTaskExecutor = new EagerThreadPoolTaskExecutor();
		asyncTaskExecutor.setCorePoolSize(theCorePoolSize);
		asyncTaskExecutor.setMaxPoolSize(theMaxPoolSize);
		asyncTaskExecutor.setQueueCapacity(theQueueCapacity);
		asyncTaskExecutor.setAllowCoreThreadTimeOut(true);
		asyncTaskExecutor.setKeepAliveSeconds(60); // This is already the default, but let's be explicit
		asyncTaskExecutor.setThreadNamePrefix(threadNamePrefix);
		asyncTaskExecutor.setRejectedExecutionHandler(theRejectedExecutionHandler);
		if (theTaskDecorator != null) {
			asyncTaskExecutor.setTaskDecorator(theTaskDecorator);
		}
		asyncTaskExecutor.initialize();
		return asyncTaskExecutor;
	}

	private static class EagerThreadPoolTaskExecutor extends ThreadPoolTaskExecutor {

		@Nonnull
		@Override
		protected BlockingQueue<Runnable> createQueue(int queueCapacity) {
			if (queueCapacity <= 0) {
				return new SynchronousQueue<>();
			}
			return new EagerQueue(queueCapacity);
		}

		@Nonnull
		@Override
		protected ExecutorService initializeExecutor(
				@Nonnull ThreadFactory threadFactory, @Nonnull RejectedExecutionHandler rejectedExecutionHandler) {

			ThreadPoolExecutor executor = (ThreadPoolExecutor)
					super.initializeExecutor(threadFactory, new EagerRejectionHandler(rejectedExecutionHandler));

			if (executor.getQueue() instanceof EagerQueue eagerQueue) {
				eagerQueue.setExecutor(executor);
			}
			return executor;
		}

		private static class EagerQueue extends LinkedBlockingQueue<Runnable> {
			private ThreadPoolExecutor executor;

			public EagerQueue(int capacity) {
				super(capacity);
			}

			public void setExecutor(ThreadPoolExecutor executor) {
				this.executor = executor;
			}

			@Override
			public synchronized boolean offer(@Nonnull Runnable runnable) {
				if (executor == null) {
					return super.offer(runnable);
				}
				// If we haven't hit maxPoolSize and there are no idle threads left over
				// for this task (idle threads minus tasks already waiting), refuse to
				// queue so ThreadPoolExecutor creates a new thread instead.
				int poolSize = executor.getPoolSize();
				if (poolSize < executor.getMaximumPoolSize() && size() >= poolSize - executor.getActiveCount()) {
					return false;
				}
				return super.offer(runnable);
			}

		}

		private static class EagerRejectionHandler implements RejectedExecutionHandler {
			private final RejectedExecutionHandler delegate;

			public EagerRejectionHandler(RejectedExecutionHandler delegate) {
				this.delegate = delegate;
			}

			@Override
			public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
				// Once maxPoolSize is reached, try putting the task into the actual queue
				if (!executor.isShutdown() && executor.getQueue().offer(r)) {
					return;
				}
				// If the queue is truly full, fall back to the configured rejection policy
				delegate.rejectedExecution(r, executor);
			}
		}
	}
}
