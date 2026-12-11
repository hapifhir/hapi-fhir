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
package ca.uhn.fhir.merge;

import ca.uhn.fhir.IHapiBootOrder;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import jakarta.annotation.Nonnull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

/**
 * Registers the {@link MergeProvenanceGroupWriteInterceptor} when the application context starts.
 */
// Created by Claude Opus 5.5
public class MergeProvenanceGroupWriteInterceptorLoader {

	private static final Logger ourLog = LoggerFactory.getLogger(MergeProvenanceGroupWriteInterceptorLoader.class);

	private final IInterceptorService myInterceptorService;
	private final MergeProvenanceGroupWriteInterceptor myMergeProvenanceGroupWriteInterceptor;

	/**
	 * @param theInterceptorService                 the interceptor registry to register the interceptor with
	 * @param theMergeProvenanceGroupWriteInterceptor the interceptor to register
	 */
	public MergeProvenanceGroupWriteInterceptorLoader(
			@Nonnull IInterceptorService theInterceptorService,
			@Nonnull MergeProvenanceGroupWriteInterceptor theMergeProvenanceGroupWriteInterceptor) {
		myInterceptorService = theInterceptorService;
		myMergeProvenanceGroupWriteInterceptor = theMergeProvenanceGroupWriteInterceptor;
	}

	/** Registers the interceptor. */
	@EventListener(classes = {ContextRefreshedEvent.class})
	@Order(IHapiBootOrder.REGISTER_INTERCEPTORS)
	public void start() {
		ourLog.info("Registering MergeProvenanceGroupWriteInterceptor interceptor");
		myInterceptorService.registerInterceptor(myMergeProvenanceGroupWriteInterceptor);
	}
}
