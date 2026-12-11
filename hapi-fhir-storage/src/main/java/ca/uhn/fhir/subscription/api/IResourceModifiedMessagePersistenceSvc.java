package ca.uhn.fhir.subscription.api;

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

import ca.uhn.fhir.jpa.model.entity.IPersistedResourceModifiedMessage;
import ca.uhn.fhir.jpa.model.entity.IPersistedResourceModifiedMessagePK;
import ca.uhn.fhir.jpa.subscription.model.ResourceModifiedMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;

import java.util.Collection;
import java.util.Optional;

/**
 * An implementer of this interface will provide {@link ResourceModifiedMessage} persistence services.
 *
 * Client of this interface should persist ResourceModifiedMessage as part of the processing of an operation on
 * a resource.  Upon a successful submission to the subscription pipeline, the persisted message should be deleted.
 * When submission fails, the message should be left un-altered for re-submission at a later time (see {@link IResourceModifiedConsumerWithRetries}).
 */
public interface IResourceModifiedMessagePersistenceSvc {

	/**
	 * Find all persistedResourceModifiedMessage sorted by ascending created dates (oldest to newest).
	 * @param thePageable Page request
	 * @return A sorted list of persistedResourceModifiedMessage needing submission.
	 */
	Page<IPersistedResourceModifiedMessage> findAllOrderedByCreatedTime(Pageable thePageable);

	/**
	 * Same as {@link #findAllOrderedByCreatedTime(Pageable)}, but returns a {@link Slice} so that implementations can
	 * skip counting the persisted messages, which on a large backlog can outlast the query timeout.  The default
	 * implementation delegates to {@link #findAllOrderedByCreatedTime(Pageable)}, so it still counts.
	 *
	 * @param thePageable Page request
	 * @return A sorted slice of persistedResourceModifiedMessage needing submission.
	 * @since 9.2.0
	 */
	default Slice<IPersistedResourceModifiedMessage> findSliceOrderedByCreatedTime(Pageable thePageable) {
		return findAllOrderedByCreatedTime(thePageable);
	}

	/**
	 * Delete a persistedResourceModifiedMessage by its primary key.
	 *
	 * @param thePersistedResourceModifiedMessagePK The primary key of the persistedResourceModifiedMessage to delete.
	 * @return Whether the persistedResourceModifiedMessage pointed to by <code>theResourceModifiedPK</code> was deleted.
	 */
	boolean deleteByPK(IPersistedResourceModifiedMessagePK thePersistedResourceModifiedMessagePK);

	/**
	 * Delete a batch of persistedResourceModifiedMessage by their primary keys.
	 * <p>
	 * The default implementation simply deletes each primary key in turn, which preserves the semantics of
	 * {@link #deleteByPK(IPersistedResourceModifiedMessagePK)} exactly.  Implementations backed by a store which can
	 * delete many rows in a single round trip are expected to override this method.
	 * </p>
	 *
	 * @param thePersistedResourceModifiedMessagePKs The primary keys of the persistedResourceModifiedMessage to delete.
	 * @return The number of persistedResourceModifiedMessage which were deleted.  This can be smaller than the number of
	 * primary keys provided when some of them had already been deleted.
	 * @since 8.12.0
	 */
	default int deleteByPKs(Collection<IPersistedResourceModifiedMessagePK> thePersistedResourceModifiedMessagePKs) {
		return (int) thePersistedResourceModifiedMessagePKs.stream()
				.filter(this::deleteByPK)
				.count();
	}

	/**
	 * Persist a resourceModifiedMessage and return its resulting persisted representation.
	 *
	 * @param theMsg The resourceModifiedMessage to persist.
	 * @return The persisted representation of <code>theMsg</code>.
	 */
	IPersistedResourceModifiedMessage persist(ResourceModifiedMessage theMsg);

	/**
	 * Restore a resourceModifiedMessage to its pre persistence representation.
	 *
	 * @param theResourceModifiedMessage The message needing restoration.
	 * @return The resourceModifiedMessage in its pre persistence form.
	 */
	ResourceModifiedMessage inflatePersistedResourceModifiedMessage(ResourceModifiedMessage theResourceModifiedMessage);

	/**
	 * Restore a resourceModifiedMessage to its pre persistence representation or null if the resource does not exist.
	 *
	 * @param theResourceModifiedMessage
	 * @return An Optional containing The resourceModifiedMessage in its pre persistence form or null when the resource
	 * does not exist
	 */
	Optional<ResourceModifiedMessage> inflatePersistedResourceModifiedMessageOrNull(
			ResourceModifiedMessage theResourceModifiedMessage);

	/**
	 * Create a ResourceModifiedMessage without its pre persistence representation, i.e. without the resource body in
	 * payload
	 *
	 * @param thePersistedResourceModifiedMessage The message needing creation
	 * @return The resourceModifiedMessage without its pre persistence form
	 */
	ResourceModifiedMessage createResourceModifiedMessageFromEntityWithoutInflation(
			IPersistedResourceModifiedMessage thePersistedResourceModifiedMessage);

	/**
	 *
	 * @return the number of persisted resourceModifiedMessage.
	 */
	long getMessagePersistedCount();
}
