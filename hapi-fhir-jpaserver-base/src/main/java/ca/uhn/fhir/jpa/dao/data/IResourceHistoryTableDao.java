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
package ca.uhn.fhir.jpa.dao.data;

import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.dao.JpaPidFk;
import ca.uhn.fhir.jpa.model.entity.ResourceHistoryTable;
import ca.uhn.fhir.jpa.model.entity.ResourceHistoryTablePk;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.stream.Stream;

public interface IResourceHistoryTableDao
		extends JpaRepository<ResourceHistoryTable, ResourceHistoryTablePk>, IHapiFhirJpaRepository {

	/**
	 * This is really only intended for unit tests - There can be many versions of resources in
	 * the real world, use a pageable query for real uses.
	 */
	@Query("SELECT t FROM ResourceHistoryTable t WHERE t.myResourcePid = :resId ORDER BY t.myResourceVersion ASC")
	List<ResourceHistoryTable> findAllVersionsForResourceIdInOrder(@Param("resId") JpaPidFk theId);

	@Query("SELECT t FROM ResourceHistoryTable t WHERE t.myResourcePid = :id AND t.myResourceVersion = :version")
	ResourceHistoryTable findForIdAndVersion(@Param("id") JpaPidFk theId, @Param("version") long theVersion);

	@Query(
			"SELECT t.myId FROM ResourceHistoryTable t WHERE t.myResourcePid = :resId AND t.myResourceVersion <> :dontWantVersion")
	Slice<ResourceHistoryTablePk> findForResourceId(
			Pageable thePage, @Param("resId") JpaPidFk theId, @Param("dontWantVersion") Long theDontWantVersion);

	@Query(
			"SELECT t FROM ResourceHistoryTable t WHERE t.myResourcePid = :resId AND t.myResourceVersion <> :dontWantVersion")
	Slice<ResourceHistoryTable> findAllVersionsExceptSpecificForResourcePid(
			Pageable thePage, @Param("resId") JpaPidFk theId, @Param("dontWantVersion") Long theDontWantVersion);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "t.myPid = :resId")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResourceId(
			Pageable thePage, @Param("resId") JpaPid theResourceId);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "t.myResourceType = :restype")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResources(
			Pageable thePage, @Param("restype") String theResourceName);

	@Query("" + "SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResources(Pageable thePage);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "t.myResourceType = :restype AND "
			+ "t.myPartitionIdValue IN (:partition_id)")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResourcesInPartitionIds(
			Pageable thePage,
			@Param("restype") String theResourceName,
			@Param("partition_id") List<Integer> thePartitionIds);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "t.myResourceType = :restype AND "
			+ "(t.myPartitionIdValue IS NULL OR t.myPartitionIdValue IN (:partition_id))")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResourcesInPartitionIdsOrNullPartition(
			Pageable thePage,
			@Param("restype") String theResourceName,
			@Param("partition_id") List<Integer> thePartitionIds);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "t.myPartitionIdValue IN (:partition_id)")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResourcesInPartitionIds(
			Pageable thePage, @Param("partition_id") List<Integer> thePartitionIds);

	@Query("SELECT v.myId FROM ResourceHistoryTable v "
			+ "LEFT OUTER JOIN ResourceTable t ON (v.myResourceTable = t) "
			+ "WHERE v.myResourceVersion <> t.myVersion AND "
			+ "(t.myPartitionIdValue IS NULL OR t.myPartitionIdValue IN (:partition_id))")
	Slice<ResourceHistoryTablePk> findIdsOfPreviousVersionsOfResourcesInPartitionIdsOrNullPartition(
			Pageable thePage, @Param("partition_id") List<Integer> thePartitionIds);

	@Modifying
	@Query(
			"UPDATE ResourceHistoryTable r SET r.myResourceVersion = :newVersion WHERE r.myResourcePid = :id AND r.myResourceVersion = :oldVersion")
	void updateVersion(
			@Param("id") JpaPidFk theId,
			@Param("oldVersion") long theOldVersion,
			@Param("newVersion") long theNewVersion);

	@Modifying
	@Query("DELETE FROM ResourceHistoryTable t WHERE t.myId = :pid")
	void deleteByPid(@Param("pid") ResourceHistoryTablePk theId);

	/**
	 * This method is only for use in unit tests - It is used to move the stored resource body contents from the new
	 * <code>RES_TEXT_VC</code> column to the legacy <code>RES_TEXT</code> column, which is where data may have
	 * been stored by versions of HAPI FHIR prior to 7.0.0
	 *
	 * @since 7.0.0
	 */
	@Modifying
	@Query(
			"UPDATE ResourceHistoryTable r SET r.myResourceTextVc = null, r.myResource = :text, r.myEncoding = 'JSONC' WHERE r.myId = :pid")
	void updateNonInlinedContents(@Param("text") byte[] theText, @Param("pid") ResourceHistoryTablePk thePid);

	@Query("SELECT v FROM ResourceHistoryTable v " + "JOIN FETCH v.myResourceTable t "
			+ "WHERE t.myPid IN (:pids) "
			+ "AND t.myVersion = v.myResourceVersion")
	List<ResourceHistoryTable> findCurrentVersionsByResourcePidsAndFetchResourceTable(
			@Param("pids") List<JpaPid> theVersionlessPids);

	@Query("SELECT v FROM ResourceHistoryTable v " + "WHERE v.myResourcePid = :pid "
			+ "ORDER BY v.myResourceVersion DESC")
	Stream<ResourceHistoryTable> findVersionsForResource(Pageable thePage, @Param("pid") JpaPidFk theFk);

	@Query(
			"SELECT new ca.uhn.fhir.jpa.model.dao.JpaPid(v.myPartitionIdValue, v.myResourcePid.myId, v.myResourceVersion) FROM ResourceHistoryTable v WHERE v.myResourcePid IN :resIds")
	Stream<JpaPid> findVersionPidsForResources(Pageable thePage, @Param("resIds") List<JpaPidFk> theIds);
}
