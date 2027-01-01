package ca.uhn.fhir.jpa.migrate.tasks;

import ca.uhn.fhir.jpa.migrate.DriverTypeEnum;
import ca.uhn.fhir.jpa.migrate.HapiMigrator;
import ca.uhn.fhir.jpa.migrate.JdbcUtils;
import ca.uhn.fhir.jpa.migrate.MigrationResult;
import ca.uhn.fhir.jpa.migrate.MigrationTaskList;
import ca.uhn.fhir.jpa.migrate.taskdef.InitializeSchemaTask;
import ca.uhn.fhir.system.HapiSystemProperties;
import ca.uhn.fhir.test.utilities.LoggingExtension;
import ca.uhn.fhir.util.VersionEnum;
import jakarta.annotation.Nonnull;
import org.apache.commons.dbcp2.BasicDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.support.AbstractLobCreatingPreparedStatementCallback;
import org.springframework.jdbc.support.lob.DefaultLobHandler;
import org.springframework.jdbc.support.lob.LobCreator;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

public class HapiFhirJpaMigrationTasksTest {

	private static final Logger ourLog = LoggerFactory.getLogger(HapiFhirJpaMigrationTasksTest.class);
	private static final String MIGRATION_TABLE_NAME = "HFJ_FLY_MIGRATOR";
	private final BasicDataSource myDataSource = newDataSource();
	private final JdbcTemplate myJdbcTemplate = new JdbcTemplate(myDataSource);
	private final DriverTypeEnum.ConnectionProperties myConnection = DriverTypeEnum.H2_EMBEDDED.newConnectionProperties(myDataSource);

	@RegisterExtension
	private LoggingExtension myLoggingExtension = new LoggingExtension();

	@Test
	public void testCreate_NonPartitionedIds() throws SQLException {
		HapiFhirJpaMigrationTasks tasks = new HapiFhirJpaMigrationTasks(Collections.emptySet());

		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addTasks(tasks.getAllTasks(VersionEnum.values()));
		migrator.createMigrationTableIfRequired();

		MigrationResult outcome = migrator.migrate();
		assertEquals(0, outcome.changes);
		assertEquals(1, outcome.succeededTasks.size());
		assertEquals(0, outcome.failedTasks.size());

		Set<String> columns = JdbcUtils.getPrimaryKeyColumns(myConnection, "HFJ_RESOURCE");
		assertThat(new ArrayList<>(columns)).asList().containsExactlyInAnyOrder("RES_ID");
	}

	@Test
	public void testCreate_PartitionedIds() throws SQLException {
		HapiFhirJpaMigrationTasks tasks = new HapiFhirJpaMigrationTasks(Set.of(HapiFhirJpaMigrationTasks.FlagEnum.DB_PARTITION_MODE.getCommandLineValue()));

		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addTasks(tasks.getAllTasks(VersionEnum.values()));
		migrator.createMigrationTableIfRequired();

		MigrationResult outcome = migrator.migrate();
		assertEquals(0, outcome.changes);
		assertEquals(1, outcome.succeededTasks.size());
		assertEquals(0, outcome.failedTasks.size());

		Set<String> columns = JdbcUtils.getPrimaryKeyColumns(myConnection, "HFJ_RESOURCE");
		assertThat(new ArrayList<>(columns)).asList().containsExactlyInAnyOrder("RES_ID", "PARTITION_ID");
	}

	/**
	 * Older migrations can run again on a schema that newer versions extended, e.g. when hibernate.hbm2ddl.auto
	 * extended the schema after an earlier migration. The migrations that drop and re-add REVTSTMP and WARNING_MSG then keep the
	 * columns, which already have the new type, and the backfill of HFJ_RES_SEARCH_URL.PARTITION_ID keeps the
	 * partitions of existing rows, so the data that newer versions wrote is kept.
	 */
	@Test
	void testReplayedMigrations_keepDataOfNewerVersions() {
		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addAllTasksForUnitTest(new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values()));
		migrator.createMigrationTableIfRequired();
		migrator.migrate();
		myJdbcTemplate.update("INSERT INTO HFJ_REVINFO (REV, REVTSTMP) VALUES (1, CURRENT_TIMESTAMP)");
		myJdbcTemplate.update("INSERT INTO BT2_JOB_INSTANCE (ID, CREATE_TIME, DEFINITION_ID, DEFINITION_VER, ERROR_COUNT, "
			+ "JOB_CANCELLED, PROGRESS_PCT, STAT, WORK_CHUNKS_PURGED, WARNING_MSG) "
			+ "VALUES ('job', CURRENT_TIMESTAMP, 'def', 1, 0, false, 0, 'COMPLETED', false, 'a warning')");
		myJdbcTemplate.update("INSERT INTO BT2_WORK_CHUNK (ID, CREATE_TIME, DEFINITION_ID, DEFINITION_VER, ERROR_COUNT, "
			+ "INSTANCE_ID, SEQ, STAT, TGT_STEP_ID, WARNING_MSG) "
			+ "VALUES ('chunk', CURRENT_TIMESTAMP, 'def', 1, 0, 'job', 0, 'COMPLETED', 'step', 'a chunk warning')");
		myJdbcTemplate.update("INSERT INTO HFJ_RES_SEARCH_URL (RES_SEARCH_URL, PARTITION_ID, RES_ID, CREATED_TIME) "
			+ "VALUES ('Patient?identifier=a', 1, 1, CURRENT_TIMESTAMP)");

		for (String version : List.of("6.6.0.20230316.1", "6.6.0.20230316.2", "6.8.0.20230622.1", "6.8.0.20230622.2",
			"6.8.0.20230622.3", "6.8.0.20230622.4", "7.4.0.20240618.4")) {
			assertEquals(1, myJdbcTemplate.update("DELETE FROM " + MIGRATION_TABLE_NAME + " WHERE version = ?", version));
		}
		MigrationResult result = migrator.migrate();

		assertThat(result.failedTasks).asList().isEmpty();
		assertThat(result.succeededTasks).asList().hasSize(7);
		assertThat(myJdbcTemplate.queryForObject("SELECT COUNT(REVTSTMP) FROM HFJ_REVINFO", Integer.class)).isEqualTo(1);
		assertThat(myJdbcTemplate.queryForObject("SELECT WARNING_MSG FROM BT2_JOB_INSTANCE", String.class))
			.isEqualTo("a warning");
		assertThat(myJdbcTemplate.queryForObject("SELECT WARNING_MSG FROM BT2_WORK_CHUNK", String.class))
			.isEqualTo("a chunk warning");
		assertThat(myJdbcTemplate.queryForObject("SELECT PARTITION_ID FROM HFJ_RES_SEARCH_URL", Integer.class))
			.isEqualTo(1);
	}

	/**
	 * Verify migration task 20240617.4 which creates hashes on the unique combo
	 * search param table if they aren't already present. Hash columns were only
	 * added in 7.4.0 so this backfills them.
	 */
	@Test
	public void testCreateUniqueComboParamHashes() {
		/*
		 * Setup
		 */

		// Create migrator and initialize schema using a static version
		// of the schema from the 7.2.0 release
		HapiFhirJpaMigrationTasks tasks = new HapiFhirJpaMigrationTasks(Set.of());
		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addTask(new InitializeSchemaTask("7.2.0", "20180115.0",
			new SchemaInitializationProvider(
				"HAPI FHIR", "/jpa_h2_schema_720", "HFJ_RESOURCE", true)));

		migrator.createMigrationTableIfRequired();
		migrator.migrate();

		// Run a second time to run the 7.4.0 migrations
		MigrationTaskList allTasks = tasks.getAllTasks(VersionEnum.V7_3_0, VersionEnum.V7_4_0);
		migrator.addAllTasksForUnitTest(allTasks);
		migrator.migrate();

		// Create a unique index row with no hashes populated
		insertRow_ResourceTable();
		insertRow_ResourceIndexedComboStringUnique();

		/*
		 * Execute
		 */

		// Remove the task we're testing from the migrator history, so it runs again
		assertEquals(1, myJdbcTemplate.update("DELETE FROM " + MIGRATION_TABLE_NAME + " WHERE version = ?", "7.4.0.20240625.40"));

		// Run the migrator
		ourLog.info("About to run the migrator a second time");
		MigrationResult migrationResult = migrator.migrate();
		assertEquals(1, migrationResult.succeededTasks.size());
		assertEquals(0, migrationResult.failedTasks.size());

		/*
		 * Verify
		 */

		List<Map<String, Object>> rows = myJdbcTemplate.query("SELECT * FROM HFJ_IDX_CMP_STRING_UNIQ", new ColumnMapRowMapper());
		assertEquals(1, rows.size());
		Map<String, Object> row = rows.get(0);
		assertThat(row.get("HASH_COMPLETE")).as(row::toString).isEqualTo(-5443017569618195896L);
		assertThat(row.get("HASH_COMPLETE_2")).as(row::toString).isEqualTo(-1513800680307323438L);
	}

	@Test
	@Disabled("This will be enabled in a subsequent PR")
	public void testVerifyDbpm_ExistingNonPartitionedSchema_PartitionedMode() {
		HapiFhirJpaMigrationTasks tasks;
		HapiMigrator migrator;

		// Setup: Initialize the database in legacy mode
		tasks = new HapiFhirJpaMigrationTasks(Set.of());
		migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.createMigrationTableIfRequired();
		migrator.addAllTasksForUnitTest(tasks.getAllTasks(VersionEnum.values()));
		migrator.migrate();

		// Test: Run a second time but with DB partitioned mode enabled
		tasks = new HapiFhirJpaMigrationTasks(Set.of(HapiFhirJpaMigrationTasks.FlagEnum.DB_PARTITION_MODE.getCommandLineValue()));
		migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.createMigrationTableIfRequired();
		migrator.addAllTasksForUnitTest(tasks.getAllTasks(VersionEnum.values()));
		try {
			migrator.migrate();
			fail();
		} catch (Exception e) {
			// Verify: We should fail
			assertEquals("AA", e.toString());
		}

	}

	private void insertRow_ResourceIndexedComboStringUnique() {
		myJdbcTemplate.execute(
			"""
				insert into
				HFJ_IDX_CMP_STRING_UNIQ (
				  PID,
				  RES_ID,
				  IDX_STRING)
				values (1, 1, 'Patient?foo=bar')
				""");
	}

	private void insertRow_ResourceTable() {
		myJdbcTemplate.execute(
			"""
					insert into
					HFJ_RESOURCE (
							RES_DELETED_AT,
							RES_VERSION,
							FHIR_ID,
							HAS_TAGS,
							RES_PUBLISHED,
							RES_UPDATED,
							SP_HAS_LINKS,
							HASH_SHA256,
							SP_INDEX_STATUS,
							RES_LANGUAGE,
							SP_CMPSTR_UNIQ_PRESENT,
							SP_COORDS_PRESENT,
							SP_DATE_PRESENT,
							SP_NUMBER_PRESENT,
							SP_QUANTITY_PRESENT,
							SP_STRING_PRESENT,
							SP_TOKEN_PRESENT,
							SP_URI_PRESENT,
							SP_QUANTITY_NRML_PRESENT,
							RES_TYPE,
							RES_VER,
							RES_ID)
							values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""",
			new AbstractLobCreatingPreparedStatementCallback(new DefaultLobHandler()) {
				@Override
				protected void setValues(@Nonnull PreparedStatement thePs, @Nonnull LobCreator theLobCreator) throws SQLException {
					int i = 1;
					thePs.setNull(i++, Types.TIMESTAMP);
					thePs.setString(i++, "R4");
					thePs.setString(i++, "ABC"); // FHIR_ID
					thePs.setBoolean(i++, false);
					thePs.setTimestamp(i++, new Timestamp(System.currentTimeMillis()));
					thePs.setTimestamp(i++, new Timestamp(System.currentTimeMillis()));
					thePs.setBoolean(i++, false);
					thePs.setNull(i++, Types.VARCHAR);
					thePs.setLong(i++, 1L);
					thePs.setNull(i++, Types.VARCHAR);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false);
					thePs.setBoolean(i++, false); // SP_QUANTITY_NRML_PRESENT
					thePs.setString(i++, "Patient");
					thePs.setLong(i++, 1L);
					thePs.setLong(i, 1L); // RES_ID
				}
			});
	}

	@BeforeAll
	public static void beforeEach() {
		HapiSystemProperties.enableUnitTestMode();
	}

	static BasicDataSource newDataSource() {
		BasicDataSource retVal = new BasicDataSource();
		retVal.setDriver(new org.h2.Driver());
		retVal.setUrl("jdbc:h2:mem:test_migration-" + UUID.randomUUID() + ";CASE_INSENSITIVE_IDENTIFIERS=TRUE;");
		retVal.setMaxWait(Duration.ofMillis(30000));
		retVal.setUsername("");
		retVal.setPassword("");
		retVal.setMaxTotal(5);

		return retVal;
	}

}
