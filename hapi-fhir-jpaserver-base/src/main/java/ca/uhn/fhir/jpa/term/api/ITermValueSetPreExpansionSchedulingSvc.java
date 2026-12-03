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
 * Starts the pre-expansion jobs that nothing else starts. Storing a ValueSet starts its own job, but storing a
 * CodeSystem only resets the expansions of the ValueSets that use it to
 * {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED}. A clustered scheduled job calls this service every
 * {@link ca.uhn.fhir.jpa.api.config.JpaStorageSettings#getPreExpandValueSetsPassIntervalMillis()}.
 */
// Created by Claude Opus 5.5
public interface ITermValueSetPreExpansionSchedulingSvc {

	/**
	 * Starts a pre-expansion job for each ValueSet that is {@link TermValueSetPreExpansionStatusEnum#NOT_EXPANDED}
	 * and has no pre-expansion job that has not ended, oldest first, up to
	 * {@link ca.uhn.fhir.jpa.api.config.JpaStorageSettings#getPreExpandValueSetsMaxJobsStartedPerPass()}. Each job
	 * is started on the partition of its ValueSet. Staging versions, the copies a running job writes to, are never
	 * pre-expanded themselves. Does nothing unless
	 * {@link ca.uhn.fhir.jpa.api.config.JpaStorageSettings#isPreExpandValueSets()} and
	 * {@link ca.uhn.fhir.jpa.api.config.JpaStorageSettings#isEnableTaskPreExpandValueSets()} are enabled.
	 * <p>
	 * A ValueSet whose job cannot be started is logged and left for the next pass.
	 * </p>
	 *
	 * @return the number of jobs started
	 */
	int startPreExpansionJobsForNotExpandedValueSets();
}
