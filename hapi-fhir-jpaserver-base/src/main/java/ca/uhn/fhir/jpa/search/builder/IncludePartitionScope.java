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
package ca.uhn.fhir.jpa.search.builder;

import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The partitions that resources found by an <code>_include</code> or <code>_revinclude</code> may come from.
 * The default partition is stored as a <code>null</code> partition ID when no default partition ID is configured.
 */
final class IncludePartitionScope {
	private static final IncludePartitionScope UNRESTRICTED = new IncludePartitionScope(null, null);

	@Nullable
	private final Set<Integer> myPartitionIds;

	@Nullable
	private final Integer myDefaultPartitionId;

	private IncludePartitionScope(@Nullable Set<Integer> thePartitionIds, @Nullable Integer theDefaultPartitionId) {
		myPartitionIds = thePartitionIds;
		myDefaultPartitionId = theDefaultPartitionId;
	}

	static IncludePartitionScope unrestricted() {
		return UNRESTRICTED;
	}

	static IncludePartitionScope of(
			@Nonnull Collection<Integer> thePartitionIds, @Nullable Integer theDefaultPartitionId) {
		return new IncludePartitionScope(new HashSet<>(thePartitionIds), theDefaultPartitionId);
	}

	static IncludePartitionScope fromPermitted(
			@Nonnull RequestPartitionId thePermitted, @Nullable Integer theDefaultPartitionId) {
		if (thePermitted.isUnboundedAllPartitions()) {
			return UNRESTRICTED;
		}
		List<Integer> partitionIds = thePermitted.hasPartitionIds() ? thePermitted.getPartitionIds() : List.of();
		return of(partitionIds, theDefaultPartitionId);
	}

	boolean isUnrestricted() {
		return myPartitionIds == null;
	}

	IncludePartitionScope intersect(@Nonnull IncludePartitionScope theOther) {
		if (theOther.isUnrestricted()) {
			return this;
		}
		if (isUnrestricted()) {
			return theOther;
		}
		Set<Integer> partitionIds = new HashSet<>(myPartitionIds);
		partitionIds.retainAll(theOther.myPartitionIds);
		return new IncludePartitionScope(partitionIds, myDefaultPartitionId);
	}

	/**
	 * Renders this scope as a SQL or JPQL condition on <code>theColumn</code>, adding its bind value to
	 * <code>theParams</code> under <code>theParamName</code>. Must not be called on an unrestricted scope.
	 */
	String toCondition(String theColumn, String theParamName, Map<String, Object> theParams) {
		List<String> alternatives = new ArrayList<>(2);
		List<Integer> nonNullIds = nonNullPartitionIds();
		if (!nonNullIds.isEmpty()) {
			alternatives.add(theColumn + " IN (:" + theParamName + ")");
			theParams.put(theParamName, nonNullIds);
		}
		if (includesDefaultPartition()) {
			alternatives.add(theColumn + " IS NULL");
		}
		if (alternatives.isEmpty()) {
			return "1 = 0";
		}
		return "(" + String.join(" OR ", alternatives) + ")";
	}

	/**
	 * Same as {@link #toCondition(String, String, Map)}, for the criteria API, binding the IDs as literals.
	 */
	Predicate toPredicate(CriteriaBuilder theBuilder, Expression<Integer> thePartitionIdColumn) {
		List<Predicate> alternatives = new ArrayList<>(2);
		List<Integer> nonNullIds = nonNullPartitionIds();
		if (!nonNullIds.isEmpty()) {
			alternatives.add(thePartitionIdColumn.in(nonNullIds));
		}
		if (includesDefaultPartition()) {
			alternatives.add(theBuilder.isNull(thePartitionIdColumn));
		}
		return theBuilder.or(alternatives.toArray(new Predicate[0]));
	}

	/**
	 * Rows of the default partition may hold a <code>null</code> partition ID even when a default
	 * partition ID is configured, so a scope holding the default partition also admits <code>null</code>.
	 */
	private boolean includesDefaultPartition() {
		return myPartitionIds.contains(null)
				|| (myDefaultPartitionId != null && myPartitionIds.contains(myDefaultPartitionId));
	}

	private List<Integer> nonNullPartitionIds() {
		return myPartitionIds.stream().filter(Objects::nonNull).sorted().toList();
	}
}
