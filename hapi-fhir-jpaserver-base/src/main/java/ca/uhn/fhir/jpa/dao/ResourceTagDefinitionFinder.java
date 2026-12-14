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
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Finds the tags, security labels and profiles that resources use. This is the query behind the type-level and
 * server-level <code>$meta</code> operations.
 */
final class ResourceTagDefinitionFinder {

	private ResourceTagDefinitionFinder() {}

	/**
	 * @param theEntityManager the entity manager to query with. The caller owns the transaction.
	 * @param theResourceType limits the result to what resources of this type use, or <code>null</code> for every
	 *                        resource type
	 * @param theRequestPartitionId limits the result to what resources in these partitions use
	 * @return the tag definitions that at least one matching resource uses
	 */
	@Nonnull
	static List<TagDefinition> findTagDefinitionsInUse(
			@Nonnull EntityManager theEntityManager,
			@Nullable String theResourceType,
			@Nonnull RequestPartitionId theRequestPartitionId) {
		List<String> predicates = new ArrayList<>();

		if (theResourceType != null) {
			predicates.add("t.myResourceType = :res_type");
		}

		List<Integer> partitionIds = List.of();
		if (!theRequestPartitionId.isAllPartitions()) {
			// The default partition can have no id. Its rows then hold NULL in the partition column,
			// which an IN clause never matches.
			boolean includesPartitionWithNoId =
					theRequestPartitionId.getPartitionIds().contains(null);
			partitionIds = theRequestPartitionId.getPartitionIds().stream()
					.filter(Objects::nonNull)
					.toList();

			if (!includesPartitionWithNoId) {
				predicates.add("t.myPartitionIdValue IN (:partition_ids)");
			} else if (partitionIds.isEmpty()) {
				predicates.add("t.myPartitionIdValue IS NULL");
			} else {
				predicates.add("(t.myPartitionIdValue IS NULL OR t.myPartitionIdValue IN (:partition_ids))");
			}
		}

		StringBuilder sql = new StringBuilder(
				"SELECT d FROM TagDefinition d WHERE d.myId IN (SELECT DISTINCT t.myTagId FROM ResourceTag t");
		if (!predicates.isEmpty()) {
			sql.append(" WHERE ").append(String.join(" AND ", predicates));
		}
		sql.append(")");

		TypedQuery<TagDefinition> query = theEntityManager.createQuery(sql.toString(), TagDefinition.class);
		if (theResourceType != null) {
			query.setParameter("res_type", theResourceType);
		}
		if (sql.indexOf(":partition_ids") >= 0) {
			query.setParameter("partition_ids", partitionIds);
		}

		return query.getResultList();
	}
}
