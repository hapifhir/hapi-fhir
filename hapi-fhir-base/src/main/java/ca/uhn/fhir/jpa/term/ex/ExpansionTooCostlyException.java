/*-
 * #%L
 * HAPI FHIR - Core Library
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
package ca.uhn.fhir.jpa.term.ex;

import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;

/**
 * Thrown when a ValueSet expansion is aborted because it produces more codes than allowed, for example more than
 * {@link ca.uhn.fhir.context.support.ValueSetExpansionOptions#getCount()} when
 * {@link ca.uhn.fhir.context.support.ValueSetExpansionOptions#setFailIfMoreCodesThanCount(boolean)} is enabled.
 * Results in an <b>HTTP 500 Internal Server Error</b> response if it is not handled.
 */
public class ExpansionTooCostlyException extends InternalErrorException {

	public ExpansionTooCostlyException(String theMessage) {
		super(theMessage);
	}
}
