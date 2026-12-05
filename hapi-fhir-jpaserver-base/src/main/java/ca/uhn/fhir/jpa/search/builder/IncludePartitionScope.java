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
import org.apache.commons.collections4.ListUtils;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The partitions that resources found by an <code>_include</code> or <code>_revinclude</code> may come from.
 * The default partition is stored as a <code>null</code> partition ID when no default partition ID is configured.
 */
final class IncludePartitionScope {
	/**
	 * Oracle rejects an <code>IN</code> list longer than 1000 items.
	 */
	private static final int MAX_IN_LIST_SIZE = 1000;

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

	/**
	 * Adds the partitions a search was already allowed to read, so its includes are never limited more narrowly than
	 * the search itself.
	 */
	IncludePartitionScope withSearchPartition(@Nullable RequestPartitionId theSearchPartition) {
		if (isUnrestricted() || theSearchPartition == null) {
			return this;
		}
		if (theSearchPartition.isUnboundedAllPartitions()) {
			return UNRESTRICTED;
		}
		if (!theSearchPartition.hasPartitionIds()) {
			return this;
		}
		Set<Integer> partitionIds = new HashSet<>(myPartitionIds);
		partitionIds.addAll(theSearchPartition.getPartitionIds());
		return new IncludePartitionScope(partitionIds, myDefaultPartitionId);
	}

	/**
	 * Renders this scope as a SQL or JPQL condition on <code>theColumn</code>. Partition IDs are integers and are
	 * written as literals, so a large scope adds no bind parameters. Must not be called on an unrestricted scope.
	 */
	String toCondition(String theColumn) {
		List<String> alternatives = new ArrayList<>();
		alternatives.addAll(inListConditions(theColumn));
		if (includesDefaultPartition()) {
			alternatives.add(theColumn + " IS NULL");
		}
		return joinAlternatives(alternatives);
	}

	/**
	 * Like {@link #toCondition(String)}, but never matches a <code>null</code> partition ID.
	 */
	String toNonNullCondition(String theColumn) {
		return joinAlternatives(inListConditions(theColumn));
	}

	/**
	 * Same as {@link #toCondition(String)}, for the criteria API. The criteria API binds every value it is given,
	 * so the partition IDs are embedded as a SQL fragment to keep a large scope within database bind limits.
	 */
	Predicate toPredicate(CriteriaBuilder theBuilder, Expression<Integer> thePartitionIdColumn) {
		List<Predicate> alternatives = new ArrayList<>(inListPredicates(theBuilder, thePartitionIdColumn));
		if (includesDefaultPartition()) {
			alternatives.add(theBuilder.isNull(thePartitionIdColumn));
		}
		return theBuilder.or(alternatives.toArray(new Predicate[0]));
	}

	/**
	 * Same as {@link #toNonNullCondition(String)}, for the criteria API.
	 */
	Predicate toNonNullPredicate(CriteriaBuilder theBuilder, Expression<Integer> thePartitionIdColumn) {
		return theBuilder.or(inListPredicates(theBuilder, thePartitionIdColumn).toArray(new Predicate[0]));
	}

	/**
	 * Rows of the default partition may hold a <code>null</code> partition ID even when a default
	 * partition ID is configured, so a scope holding the default partition also admits <code>null</code>.
	 */
	boolean includesDefaultPartition() {
		return myPartitionIds.contains(null)
				|| (myDefaultPartitionId != null && myPartitionIds.contains(myDefaultPartitionId));
	}

	private List<String> inListConditions(String theColumn) {
		return ListUtils.partition(nonNullPartitionIds(), MAX_IN_LIST_SIZE).stream()
				.map(chunk -> theColumn + " IN ("
						+ chunk.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")")
				.toList();
	}

	private List<Predicate> inListPredicates(CriteriaBuilder theBuilder, Expression<Integer> thePartitionIdColumn) {
		HibernateCriteriaBuilder builder = (HibernateCriteriaBuilder) theBuilder;
		return inListConditions("?").stream()
				.map(condition -> theBuilder.equal(
						builder.sql(
								"CASE WHEN " + condition + " THEN 1 ELSE 0 END", Integer.class, thePartitionIdColumn),
						1))
				.toList();
	}

	private static String joinAlternatives(List<String> theAlternatives) {
		if (theAlternatives.isEmpty()) {
			return "1 = 0";
		}
		return "(" + String.join(" OR ", theAlternatives) + ")";
	}

	private List<Integer> nonNullPartitionIds() {
		return myPartitionIds.stream().filter(Objects::nonNull).sorted().toList();
	}
}
