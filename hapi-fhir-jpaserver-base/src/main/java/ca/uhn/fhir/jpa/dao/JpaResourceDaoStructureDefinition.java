/*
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
package ca.uhn.fhir.jpa.dao;

import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDaoStructureDefinition;
import ca.uhn.fhir.jpa.dao.tx.HapiTransactionService;
import ca.uhn.fhir.jpa.model.cross.IBasePersistedResource;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.storage.TransactionDetails;
import org.apache.commons.lang3.Validate;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Date;

public class JpaResourceDaoStructureDefinition<T extends IBaseResource> extends BaseHapiFhirResourceDao<T>
		implements IFhirResourceDaoStructureDefinition<T> {

	@Autowired
	private IValidationSupport myValidationSupport;

	@Override
	public T generateSnapshot(T theInput, String theUrl, String theWebUrl, String theName) {
		T output = (T) myValidationSupport.generateSnapshot(
				new ValidationSupportContext(myValidationSupport), theInput, theUrl, theWebUrl, theName);
		Validate.notNull(output);
		return output;
	}

	@Override
	public ResourceTable updateEntity(
			RequestDetails theRequest,
			IBaseResource theResource,
			IBasePersistedResource theEntity,
			Date theDeletedTimestampOrNull,
			boolean thePerformIndexing,
			boolean theUpdateVersion,
			TransactionDetails theTransactionDetails,
			boolean theForceUpdate,
			boolean theCreateNewHistoryEntry) {
		ResourceTable retVal = super.updateEntity(
				theRequest,
				theResource,
				theEntity,
				theDeletedTimestampOrNull,
				thePerformIndexing,
				theUpdateVersion,
				theTransactionDetails,
				theForceUpdate,
				theCreateNewHistoryEntry);

		if (!retVal.isUnchangedInCurrentOperation()) {
			// We store StructureDefinitions in a non-expiring cache/map.
			// In the event that a StructureDefinition changes, we should evict the resource from the cache after
			// commit.
			// For multi-versioned StructureDefinitions, only the version of the changed resource and the unversioned
			// URI will be evicted.
			// We generally assume StructureDefinitions don't change over the IValidationSupport lifetime so this
			// really shouldn't be happening too often.
			HapiTransactionService.executeAfterCommitOrExecuteNowIfNoTransactionIsActive(() -> {
				if (theResource != null) {
					// targeted eviction if possible
					myValidationSupport.evictFromCache(theResource);
				} else {
					// if we don't know which resource was updated (probably in the case of a delete)
					// fall back to emptying the whole cache
					// it would be nice if we could selectively evict just the StructureDefinitions in
					// this case (deleting a StructureDefinition shouldn't affect CodeSystems, for example),
					// but the underlying cache doesn't provide an efficient way to do that
					myValidationSupport.invalidateCaches();
				}
			});
		}

		return retVal;
	}
}
