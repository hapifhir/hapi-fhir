/*-
 * #%L
 * HAPI FHIR - Master Data Management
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
package ca.uhn.fhir.mdm.model;

import jakarta.annotation.Nullable;

/**
 * The result of a synchronous {@code $mdm-clear}.
 *
 * @param status           whether the clear finished within the time the client was prepared to wait
 * @param resourcesCleared the number of golden resources deleted, or <code>null</code> while the clear is in progress
 */
// Created by claude-opus-5-5
public record MdmClearOutcome(Status status, @Nullable Integer resourcesCleared) {

	public enum Status {
		COMPLETED,
		IN_PROGRESS
	}

	public static MdmClearOutcome completed(int theResourcesCleared) {
		return new MdmClearOutcome(Status.COMPLETED, theResourcesCleared);
	}

	public static MdmClearOutcome inProgress() {
		return new MdmClearOutcome(Status.IN_PROGRESS, null);
	}
}
