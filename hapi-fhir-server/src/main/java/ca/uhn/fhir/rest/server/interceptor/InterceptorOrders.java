/*-
 * #%L
 * HAPI FHIR - Server Framework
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
package ca.uhn.fhir.rest.server.interceptor;

import ca.uhn.fhir.rest.server.interceptor.auth.AuthorizationConstants;

public class InterceptorOrders {

	public static final int SERVE_MEDIA_RESOURCE_RAW_INTERCEPTOR = 1000;
	public static final int RESPONSE_HIGHLIGHTER_INTERCEPTOR = 10000;
	public static final int RESPONSE_SIZE_CAPTURING_INTERCEPTOR_COMPLETED = -1;

	public static final int RESPONSE_TERMINOLOGY_TRANSLATION_INTERCEPTOR = 100;
	public static final int RESPONSE_TERMINOLOGY_DISPLAY_POPULATION_INTERCEPTOR = 110;

	/**
	 * FHIRPath expressions must only see a response that consent and authorization have already processed, and that
	 * has not yet been converted to another FHIR version.
	 */
	public static final int FHIRPATH_FILTER_INTERCEPTOR = AuthorizationConstants.ORDER_AUTH_INTERCEPTOR + 50;

	public static final int AUTO_CREATE_PLACEHOLDER_MODIFY = 100;
	public static final int AUTO_CREATE_PLACEHOLDER_DECIDE = 200;

	/**
	 * Non instantiable
	 */
	private InterceptorOrders() {
		// nothing
	}
}
