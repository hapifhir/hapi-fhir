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

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.IInterceptorService;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.replacereferences.ReplaceReferencesProvenanceSvc;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.util.ExtensionUtil;
import ca.uhn.fhir.util.HapiExtensions;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import org.hl7.fhir.instance.model.api.IBaseResource;

/**
 * Only lets the merge operation itself write a Provenance that has the
 * {@link HapiExtensions#EXT_PROVENANCE_GROUP} extension.
 *
 * <p>{@code $hapi.fhir.undo-merge} reads that extension to find out where the changes of a merge are restored, so
 * such a Provenance must record what a merge actually did. This interceptor refuses to create one, to update one,
 * or to add the extension to an existing Provenance, unless {@link ReplaceReferencesProvenanceSvc} marked the
 * request with {@link ReplaceReferencesProvenanceSvc#USER_DATA_KEY_WRITING_MERGE_PROVENANCE_GROUP}. This applies to
 * every request, system requests included.
 */
// Created by Claude Opus 5.5
@Interceptor
public class MergeProvenanceGroupWriteInterceptor {

	private static final String PROVENANCE_RESOURCE_TYPE = "Provenance";

	private final FhirContext myFhirContext;
	private final IInterceptorService myInterceptorService;

	/**
	 * @param theFhirContext       the FHIR context
	 * @param theInterceptorService the interceptor registry this interceptor registers itself with
	 */
	public MergeProvenanceGroupWriteInterceptor(
			@Nonnull FhirContext theFhirContext, @Nonnull IInterceptorService theInterceptorService) {
		myFhirContext = theFhirContext;
		myInterceptorService = theInterceptorService;
	}

	/** Registers this interceptor. */
	@PostConstruct
	public void start() {
		myInterceptorService.registerInterceptor(this);
	}

	/**
	 * Refuses to create a Provenance with the group extension unless the merge operation writes it.
	 *
	 * @param theResource       the resource about to be created
	 * @param theRequestDetails the request, if any
	 * @throws ForbiddenOperationException if the resource is such a Provenance and the merge doesn't write it
	 */
	@Hook(Pointcut.STORAGE_PRESTORAGE_RESOURCE_CREATED)
	public void resourcePreCreate(IBaseResource theResource, @Nullable RequestDetails theRequestDetails) {
		if (hasProvenanceGroupExtension(theResource)) {
			refuseUnlessWrittenByMerge(theRequestDetails);
		}
	}

	/**
	 * Refuses to update a Provenance that has the group extension before or after the update, unless the merge
	 * operation writes it.
	 *
	 * @param theOldResource    the current version of the resource
	 * @param theNewResource    the version about to be stored
	 * @param theRequestDetails the request, if any
	 * @throws ForbiddenOperationException if either version is such a Provenance and the merge doesn't write it
	 */
	@Hook(Pointcut.STORAGE_PRESTORAGE_RESOURCE_UPDATED)
	public void resourcePreUpdate(
			@Nullable IBaseResource theOldResource,
			IBaseResource theNewResource,
			@Nullable RequestDetails theRequestDetails) {
		if (hasProvenanceGroupExtension(theOldResource) || hasProvenanceGroupExtension(theNewResource)) {
			refuseUnlessWrittenByMerge(theRequestDetails);
		}
	}

	private boolean hasProvenanceGroupExtension(@Nullable IBaseResource theResource) {
		return theResource != null
				&& PROVENANCE_RESOURCE_TYPE.equals(myFhirContext.getResourceType(theResource))
				&& ExtensionUtil.hasExtension(theResource, HapiExtensions.EXT_PROVENANCE_GROUP);
	}

	private void refuseUnlessWrittenByMerge(@Nullable RequestDetails theRequestDetails) {
		if (theRequestDetails != null
				&& theRequestDetails
						.getUserData()
						.containsKey(ReplaceReferencesProvenanceSvc.USER_DATA_KEY_WRITING_MERGE_PROVENANCE_GROUP)) {
			return;
		}
		throw new ForbiddenOperationException(Msg.code(3105)
				+ "Only the merge operation may write a Provenance with the extension "
				+ HapiExtensions.EXT_PROVENANCE_GROUP);
	}
}
