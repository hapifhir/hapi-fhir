/*-
 * #%L
 * HAPI FHIR JPA Server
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
package ca.uhn.fhir.jpa.term.api;

import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;

/**
 * Starts pre-expansion jobs for the ValueSets a CodeSystem store has reset to
 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED}, since that store does not start them. A clustered
 * scheduled job calls it every minute.
 */
// Created by Claude Opus 5.5
public interface ITermValueSetPreExpansionSchedulingSvc {

	/**
	 * Starts a pre-expansion job, on the ValueSet's partition, for each
	 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED NOT_EXPANDED} ValueSet that has no job that has not
	 * ended, oldest first and at most 50. Starts none unless pre-expansion and its task are enabled, nor while a
	 * CodeSystem was stored within the last two minutes or a terminology upload job is running. A job that cannot be
	 * started is logged and left for the next call.
	 *
	 * @return the number of jobs started
	 */
	int startPreExpansionJobsForNotExpandedValueSets();
}
