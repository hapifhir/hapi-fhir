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
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package ca.uhn.fhir.jpa.dao;

import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.model.entity.TagDefinition;
import jakarta.annotation.Nonnull;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Finds the tags, security labels and profiles that resources use. This is the query behind the type-level and
 * server-level <code>$meta</code> operations.
 * <p>
 * Usage:
 * </p>
 * <pre>{@code
 * List<TagDefinition> tagDefinitions = ResourceTagDefinitionFinder.with(entityManager, requestPartitionId)
 * 		.forResourceType("Patient")
 * 		.findTagDefinitionsInUse();
 * }</pre>
 */
final class ResourceTagDefinitionFinder {

	private final EntityManager myEntityManager;
	private final List<String> myPredicates = new ArrayList<>();
	private final Map<String, Object> myParameters = new HashMap<>();

	private ResourceTagDefinitionFinder(EntityManager theEntityManager) {
		myEntityManager = theEntityManager;
	}

	/**
	 * @param theEntityManager the entity manager to query with. The caller owns the transaction.
	 * @param theRequestPartitionId limits the result to what resources in these partitions use
	 * @return a finder that covers every resource type, unless {@link #forResourceType(String)} narrows it
	 */
	@Nonnull
	static ResourceTagDefinitionFinder with(
			@Nonnull EntityManager theEntityManager, @Nonnull RequestPartitionId theRequestPartitionId) {
		ResourceTagDefinitionFinder finder = new ResourceTagDefinitionFinder(theEntityManager);
		finder.limitToPartitions(theRequestPartitionId);
		return finder;
	}

	/**
	 * Limits the result to what resources of one type use. Without this call, the result covers every resource type.
	 *
	 * @param theResourceType the resource type, for example <code>Patient</code>
	 * @return this finder
	 */
	@Nonnull
	ResourceTagDefinitionFinder forResourceType(@Nonnull String theResourceType) {
		myPredicates.add("t.myResourceType = :res_type");
		myParameters.put("res_type", theResourceType);
		return this;
	}

	/**
	 * @return the tag definitions that at least one matching resource uses
	 */
	@Nonnull
	List<TagDefinition> findTagDefinitionsInUse() {
		StringBuilder sql = new StringBuilder(
				"SELECT d FROM TagDefinition d WHERE d.myId IN (SELECT DISTINCT t.myTagId FROM ResourceTag t");
		if (!myPredicates.isEmpty()) {
			sql.append(" WHERE ").append(String.join(" AND ", myPredicates));
		}
		sql.append(")");

		TypedQuery<TagDefinition> query = myEntityManager.createQuery(sql.toString(), TagDefinition.class);
		myParameters.forEach((name, value) -> query.setParameter(name, value));

		return query.getResultList();
	}

	private void limitToPartitions(RequestPartitionId theRequestPartitionId) {
		if (theRequestPartitionId.isAllPartitions()) {
			return;
		}

		// The default partition can have no id. Its rows then hold NULL in the partition column,
		// which an IN clause never matches.
		boolean includesPartitionWithNoId =
				theRequestPartitionId.getPartitionIds().contains(null);
		List<Integer> partitionIds = theRequestPartitionId.getPartitionIds().stream()
				.filter(Objects::nonNull)
				.toList();

		if (includesPartitionWithNoId && partitionIds.isEmpty()) {
			myPredicates.add("t.myPartitionIdValue IS NULL");
			return;
		}

		if (includesPartitionWithNoId) {
			myPredicates.add("(t.myPartitionIdValue IS NULL OR t.myPartitionIdValue IN (:partition_ids))");
		} else {
			myPredicates.add("t.myPartitionIdValue IN (:partition_ids)");
		}
		myParameters.put("partition_ids", partitionIds);
	}
}
