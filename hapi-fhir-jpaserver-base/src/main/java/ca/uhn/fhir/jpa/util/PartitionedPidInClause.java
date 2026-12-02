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
package ca.uhn.fhir.jpa.util;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import jakarta.annotation.Nonnull;
import jakarta.persistence.Query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * A JPQL <code>WHERE</code> fragment that matches a list of composite (partition ID + ID) keys.
 * <p>
 * In Database Partition Mode an <code>IN</code> over a composite key is a row-value list, which
 * the Hibernate SQL Server dialect emulates as <code>(RES_ID=? AND PARTITION_ID=?) OR ...</code>.
 * SQL Server picks a scan for that shape once the list is long. When grouping is requested, this
 * class instead emits one <code>partition = ? AND id IN (...)</code> group per partition, joined by
 * <code>OR</code>, as {@link ca.uhn.fhir.jpa.search.builder.SearchBuilder#loadCurrentResourceVersionsForMsSqlDbpm(List)}
 * does. Callers request grouping when <code>PartitionSettings.isDatabasePartitionMode()</code> and
 * {@link DialectSvc#isMssql()} are both true; otherwise the fragment is the plain composite <code>IN</code>.
 * </p>
 */
public class PartitionedPidInClause {

	private static final String PIDS_PARAM = "pids";
	private static final String PARTITION_PARAM_PREFIX = "pidPartition";
	private static final String IDS_PARAM_PREFIX = "pidIds";

	private final String myWhereClause;
	private final Map<String, Object> myParameters;

	private PartitionedPidInClause(String theWhereClause, Map<String, Object> theParameters) {
		myWhereClause = theWhereClause;
		myParameters = Collections.unmodifiableMap(theParameters);
	}

	/**
	 * Builds the fragment for a collection of {@link JpaPid}.
	 *
	 * @param theGroupByPartition Group the IDs by partition (Database Partition Mode on SQL Server)
	 * @param theCompositePath    JPQL path of the composite key, e.g. <code>r.myPid</code>
	 * @param thePartitionIdPath  JPQL path of the partition ID column, e.g. <code>r.myPartitionIdValue</code>
	 * @param theIdPath           JPQL path of the ID column, e.g. <code>r.myResourceId</code>
	 * @param thePids             The PIDs to match. Must not be empty.
	 * @return the fragment and its parameters
	 * @throws IllegalArgumentException if grouping is requested and a PID has no partition ID
	 */
	@Nonnull
	public static PartitionedPidInClause forPids(
			boolean theGroupByPartition,
			String theCompositePath,
			String thePartitionIdPath,
			String theIdPath,
			Collection<JpaPid> thePids) {
		return forIds(
				theGroupByPartition,
				theCompositePath,
				thePartitionIdPath,
				theIdPath,
				thePids,
				JpaPid::getPartitionId,
				JpaPid::getId);
	}

	/**
	 * Builds the fragment for any composite key type.
	 *
	 * @param theGroupByPartition Group the IDs by partition (Database Partition Mode on SQL Server)
	 * @param theCompositePath    JPQL path of the composite key; bound to <code>theIds</code> when not grouping
	 * @param thePartitionIdPath  JPQL path of the partition ID column
	 * @param theIdPath           JPQL path of the ID column
	 * @param theIds              The keys to match. Must not be empty.
	 * @param thePartitionIdFn    Extracts the partition ID from a key
	 * @param theIdFn             Extracts the ID from a key
	 * @return the fragment and its parameters
	 * @throws IllegalArgumentException if grouping is requested and a key has no partition ID
	 */
	@Nonnull
	public static <T> PartitionedPidInClause forIds(
			boolean theGroupByPartition,
			String theCompositePath,
			String thePartitionIdPath,
			String theIdPath,
			Collection<T> theIds,
			Function<T, Integer> thePartitionIdFn,
			Function<T, Long> theIdFn) {
		Map<String, Object> parameters = new LinkedHashMap<>();
		if (!theGroupByPartition) {
			parameters.put(PIDS_PARAM, theIds);
			return new PartitionedPidInClause(theCompositePath + " IN (:" + PIDS_PARAM + ")", parameters);
		}

		// A tree keeps the SQL stable for a given set of partitions
		Map<Integer, List<Long>> partitionIdToIds = new TreeMap<>();
		for (T next : theIds) {
			Integer partitionId = thePartitionIdFn.apply(next);
			if (partitionId == null) {
				throw new IllegalArgumentException(Msg.code(3084) + "Cannot group ID " + theIdFn.apply(next)
						+ " by partition because it has no partition ID");
			}
			partitionIdToIds
					.computeIfAbsent(partitionId, t -> new ArrayList<>())
					.add(theIdFn.apply(next));
		}

		List<String> groups = new ArrayList<>(partitionIdToIds.size());
		int index = 0;
		for (Map.Entry<Integer, List<Long>> entry : partitionIdToIds.entrySet()) {
			String partitionParam = PARTITION_PARAM_PREFIX + index;
			String idsParam = IDS_PARAM_PREFIX + index;
			groups.add("(" + thePartitionIdPath + " = :" + partitionParam + " AND " + theIdPath + " IN (:" + idsParam
					+ "))");
			parameters.put(partitionParam, entry.getKey());
			parameters.put(idsParam, entry.getValue());
			index++;
		}
		return new PartitionedPidInClause("(" + String.join(" OR ", groups) + ")", parameters);
	}

	/**
	 * @return the JPQL fragment, to be placed after <code>WHERE</code> (or <code>AND</code>)
	 */
	public String getWhereClause() {
		return myWhereClause;
	}

	/**
	 * @return the named parameters used by {@link #getWhereClause()}
	 */
	public Map<String, Object> getParameters() {
		return myParameters;
	}

	/**
	 * Binds every parameter of {@link #getWhereClause()} on the query.
	 *
	 * @param theQuery A query whose JPQL contains this fragment
	 */
	public void bindTo(Query theQuery) {
		myParameters.forEach(theQuery::setParameter);
	}
}
