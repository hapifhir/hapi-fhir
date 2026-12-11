package ca.uhn.fhir.jpa.util;

import ca.uhn.fhir.jpa.model.dao.JpaPid;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PartitionedPidInClauseTest {

	private static final String COMPOSITE = "r.myPid";
	private static final String PARTITION = "r.myPartitionIdValue";
	private static final String ID = "r.myResourceId";

	@Test
	void testNotGrouped_usesCompositeInClause() {
		List<JpaPid> pids = List.of(JpaPid.fromId(1L, 1), JpaPid.fromId(2L, 2));

		PartitionedPidInClause clause = PartitionedPidInClause.forPids(false, COMPOSITE, PARTITION, ID, pids);

		assertThat(clause.getWhereClause()).isEqualTo("r.myPid IN (:pids)");
		assertThat(clause.getParameters()).containsExactly(Map.entry("pids", pids));
	}

	@Test
	void testGrouped_onePartition() {
		List<JpaPid> pids = List.of(JpaPid.fromId(1L, 1), JpaPid.fromId(2L, 1));

		PartitionedPidInClause clause = PartitionedPidInClause.forPids(true, COMPOSITE, PARTITION, ID, pids);

		assertThat(clause.getWhereClause())
				.isEqualTo("((r.myPartitionIdValue = :pidPartition0 AND r.myResourceId IN (:pidIds0)))");
		assertThat(clause.getParameters())
				.containsOnly(Map.entry("pidPartition0", 1), Map.entry("pidIds0", List.of(1L, 2L)));
	}

	@Test
	void testGrouped_twoPartitions_orderedByPartitionIdAndId() {
		List<JpaPid> pids = List.of(JpaPid.fromId(6L, 2), JpaPid.fromId(1L, 1), JpaPid.fromId(5L, 2));

		PartitionedPidInClause clause = PartitionedPidInClause.forPids(true, COMPOSITE, PARTITION, ID, pids);

		assertThat(clause.getWhereClause())
				.isEqualTo("((r.myPartitionIdValue = :pidPartition0 AND r.myResourceId IN (:pidIds0))"
						+ " OR (r.myPartitionIdValue = :pidPartition1 AND r.myResourceId IN (:pidIds1)))");
		assertThat(clause.getParameters())
				.containsOnly(
						Map.entry("pidPartition0", 1),
						Map.entry("pidIds0", List.of(1L)),
						Map.entry("pidPartition1", 2),
						Map.entry("pidIds1", List.of(5L, 6L)));
	}

	@Test
	void testGrouped_nullPartitionId_isRejected() {
		List<JpaPid> pids = List.of(JpaPid.fromId(1L, 1), JpaPid.fromId(2L));

		assertThatThrownBy(() -> PartitionedPidInClause.forPids(true, COMPOSITE, PARTITION, ID, pids))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageStartingWith("HAPI-3084: ")
				.hasMessageContaining("2");
	}

	@Test
	void testNotGrouped_nullPartitionId_isAccepted() {
		List<JpaPid> pids = List.of(JpaPid.fromId(2L));

		PartitionedPidInClause clause = PartitionedPidInClause.forPids(false, COMPOSITE, PARTITION, ID, pids);

		assertThat(clause.getWhereClause()).isEqualTo("r.myPid IN (:pids)");
	}

	@Test
	void testForIds_usesTheExtractors() {
		record Key(Integer partition, Long id) {}
		List<Key> keys = List.of(new Key(3, 30L), new Key(3, 31L));

		PartitionedPidInClause clause = PartitionedPidInClause.forIds(
				true, "t.myResourceHistory.myId", "t.myPartitionIdValue", "t.myResourceHistoryPid", keys, Key::partition, Key::id);

		assertThat(clause.getWhereClause())
				.isEqualTo("((t.myPartitionIdValue = :pidPartition0 AND t.myResourceHistoryPid IN (:pidIds0)))");
		assertThat(clause.getParameters())
				.containsOnly(Map.entry("pidPartition0", 3), Map.entry("pidIds0", List.of(30L, 31L)));
	}

	@Test
	void testBindTo_setsEveryParameter() {
		List<JpaPid> pids = List.of(JpaPid.fromId(1L, 1), JpaPid.fromId(5L, 2));
		PartitionedPidInClause clause = PartitionedPidInClause.forPids(true, COMPOSITE, PARTITION, ID, pids);
		Query query = mock(Query.class);

		clause.bindTo(query);

		verify(query).setParameter("pidPartition0", 1);
		verify(query).setParameter("pidIds0", List.of(1L));
		verify(query).setParameter("pidPartition1", 2);
		verify(query).setParameter("pidIds1", List.of(5L));
	}
}
