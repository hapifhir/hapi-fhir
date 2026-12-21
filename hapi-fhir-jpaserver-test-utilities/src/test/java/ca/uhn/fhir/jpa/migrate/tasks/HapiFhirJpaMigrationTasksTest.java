package ca.uhn.fhir.jpa.migrate.tasks;

import ca.uhn.fhir.jpa.migrate.DriverTypeEnum;
import ca.uhn.fhir.jpa.migrate.HapiMigrationException;
import ca.uhn.fhir.jpa.migrate.HapiMigrator;
import ca.uhn.fhir.jpa.migrate.JdbcUtils;
import ca.uhn.fhir.jpa.migrate.MigrationResult;
import ca.uhn.fhir.jpa.migrate.MigrationTaskList;
import ca.uhn.fhir.jpa.migrate.dao.HapiMigrationDao;
import ca.uhn.fhir.jpa.migrate.taskdef.BaseTask;
import ca.uhn.fhir.jpa.migrate.taskdef.InitializeSchemaTask;
import ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum;
import ca.uhn.fhir.system.HapiSystemProperties;
import ca.uhn.fhir.test.utilities.LoggingExtension;
import ca.uhn.fhir.util.VersionEnum;
import jakarta.annotation.Nonnull;
import org.apache.commons.dbcp2.BasicDataSource;
import org.flywaydb.core.api.MigrationVersion;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
	 * On an empty database, the schema is created from the current DDL script and all other migrations
	 * are recorded as applied without being executed.
	 */
	@Test
	void testMigrate_EmptyDatabase_AllTasks() throws SQLException {
		HapiFhirJpaMigrationTasks tasks = new HapiFhirJpaMigrationTasks(Collections.emptySet());
		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addAllTasksForUnitTest(tasks.getAllTasks(VersionEnum.values()));
		migrator.createMigrationTableIfRequired();

		MigrationResult outcome = migrator.migrate();
		assertThat(outcome.failedTasks).asList().isEmpty();
		List<String> executedRegularTasks = outcome.succeededTasks.stream()
			.filter(t -> !(t instanceof InitializeSchemaTask))
			.filter(t -> !t.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION))
			.map(BaseTask::getMigrationVersion)
			.toList();
		assertThat(executedRegularTasks).asList().isEmpty();
		assertThat(new ArrayList<>(JdbcUtils.getColumnNames(myConnection, "BT2_WORK_CHUNK"))).asList()
			.contains("LAST_HEARTBEAT");

		MigrationResult secondOutcome = migrator.migrate();
		assertThat(secondOutcome.succeededTasks).asList().isEmpty();
		assertThat(secondOutcome.failedTasks).asList().isEmpty();
	}

	/**
	 * A schema without migration history, here created by running the DDL script of the 7.2.0 release.
	 * Without a baseline version, the migrator refuses to run. With it, the migrations of all later
	 * releases are executed.
	 */
	@Test
	void testMigrate_ExistingSchemaWithoutMigrationHistory() throws SQLException {
		SchemaInitializationProvider schema720 =
			new SchemaInitializationProvider("HAPI FHIR", "/jpa_h2_schema_720", "HFJ_RESOURCE", true);
		for (String sql : schema720.getSqlStatements(DriverTypeEnum.H2_EMBEDDED)) {
			myJdbcTemplate.execute(sql);
		}

		HapiFhirJpaMigrationTasks tasks = new HapiFhirJpaMigrationTasks(Collections.emptySet());
		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addAllTasksForUnitTest(tasks.getAllTasks(VersionEnum.values()));
		migrator.createMigrationTableIfRequired();

		// Without a baseline version, nothing is executed or recorded
		assertThatThrownBy(migrator::migrate)
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("--baseline-version");
		// BT2_WORK_CHUNK.LAST_HEARTBEAT was added in 8.8.0
		assertThat(new ArrayList<>(JdbcUtils.getColumnNames(myConnection, "BT2_WORK_CHUNK"))).asList()
			.doesNotContain("LAST_HEARTBEAT");

		migrator.setBaselineVersion("7.2.0");
		MigrationResult outcome = migrator.migrate();
		assertThat(outcome.failedTasks).asList().isEmpty();
		assertThat(outcome.succeededTasks.size()).isGreaterThan(1);
		assertThat(new ArrayList<>(JdbcUtils.getColumnNames(myConnection, "BT2_WORK_CHUNK"))).asList()
			.contains("LAST_HEARTBEAT");
		// Filed under 7.0.0, but released only in 7.4.0, so a 7.2.0 schema lacks them
		assertThat(new ArrayList<>(JdbcUtils.getColumnNames(myConnection, "BT2_WORK_CHUNK"))).asList()
			.contains("NEXT_POLL_TIME", "POLL_ATTEMPTS");

		// The migration history now exists, so a second run (without a baseline version) has nothing to do
		migrator.setBaselineVersion(null);
		MigrationResult secondOutcome = migrator.migrate();
		assertThat(secondOutcome.succeededTasks).asList().isEmpty();
		assertThat(secondOutcome.failedTasks).asList().isEmpty();
	}

	/**
	 * A schema created by running the DDL script of this release by hand, then migrated once with this release as
	 * baseline version, gets the same migration history as an empty database: the heavyweight tasks stay pending in
	 * both cases. Executed are the tasks that complement the DDL script, as for an empty database, and the tasks that
	 * were added to their version after it was released, which detect that their change already exists.
	 */
	@Test
	void testMigrate_SchemaCreatedFromDdl_CurrentReleaseAsBaseline() throws SQLException {
		MigrationTaskList allTasks = new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values());
		List<BaseTask> taskList = Arrays.asList(allTasks.toTaskArray());
		InitializeSchemaTask initializeSchemaTask = taskList.stream()
			.filter(InitializeSchemaTask.class::isInstance)
			.map(InitializeSchemaTask.class::cast)
			.findFirst()
			.orElseThrow();
		for (String sql : initializeSchemaTask.getSchemaInitializationProvider().getSqlStatements(DriverTypeEnum.H2_EMBEDDED)) {
			myJdbcTemplate.execute(sql);
		}

		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addAllTasksForUnitTest(allTasks);
		migrator.createMigrationTableIfRequired();

		// Without a baseline version, the migrator refuses to run, and suggests this build's version for the DDL script
		assertThatThrownBy(migrator::migrate)
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("--baseline-version")
			.hasMessageContaining(VersionEnum.latestVersion().getVersionedDocsSlug() + " for the DDL script");

		migrator.setBaselineVersion(VersionEnum.latestVersion().getVersionedDocsSlug());
		MigrationResult outcome = migrator.migrate();

		List<String> executedTasks = taskList.stream()
			.filter(t -> !(t instanceof InitializeSchemaTask))
			.filter(t -> t.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)
				|| t.hasFlag(TaskFlagEnum.RUN_DURING_BASELINE))
			.filter(t -> !t.isHeavyweightSkippableTask())
			.map(BaseTask::getMigrationVersion)
			.toList();
		assertThat(executedTasks).asList().isNotEmpty();
		assertThat(outcome.failedTasks).asList().isEmpty();
		assertThat(outcome.succeededTasks.stream().map(BaseTask::getMigrationVersion).toList()).asList()
			.containsExactlyElementsOf(executedTasks);

		List<MigrationVersion> heavyweightTasks = taskList.stream()
			.filter(BaseTask::isHeavyweightSkippableTask)
			.map(t -> MigrationVersion.fromVersion(t.getMigrationVersion()))
			.toList();
		assertThat(heavyweightTasks).asList().isNotEmpty();
		assertThat(new ArrayList<>(fetchSuccessfulMigrationVersions(myDataSource))).asList()
			.doesNotContainAnyElementsOf(heavyweightTasks);

		BasicDataSource emptyDataSource = newDataSource();
		try {
			HapiMigrator emptyDatabaseMigrator =
				new HapiMigrator(MIGRATION_TABLE_NAME, emptyDataSource, DriverTypeEnum.H2_EMBEDDED);
			emptyDatabaseMigrator.addAllTasksForUnitTest(
				new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values()));
			emptyDatabaseMigrator.createMigrationTableIfRequired();
			emptyDatabaseMigrator.migrate();
			assertThat(fetchSuccessfulMigrationVersions(myDataSource))
				.isEqualTo(fetchSuccessfulMigrationVersions(emptyDataSource));
		} finally {
			emptyDataSource.close();
		}

		// The migration history now exists, so a second run (without a baseline version) has nothing to do
		migrator.setBaselineVersion(null);
		MigrationResult secondOutcome = migrator.migrate();
		assertThat(secondOutcome.succeededTasks).asList().isEmpty();
	}

	/**
	 * A server whose schema is always created from the DDL script of this release can set
	 * existingSchemaFromCurrentDdl instead of a baseline version, which then behaves as in earlier releases and gives
	 * the same migration history as an empty database.
	 */
	@Test
	void testMigrate_SchemaCreatedFromDdl_ExistingSchemaFromCurrentDdl() throws SQLException {
		MigrationTaskList allTasks = new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values());
		InitializeSchemaTask initializeSchemaTask = Arrays.stream(allTasks.toTaskArray())
			.filter(InitializeSchemaTask.class::isInstance)
			.map(InitializeSchemaTask.class::cast)
			.findFirst()
			.orElseThrow();
		for (String sql : initializeSchemaTask.getSchemaInitializationProvider().getSqlStatements(DriverTypeEnum.H2_EMBEDDED)) {
			myJdbcTemplate.execute(sql);
		}

		HapiMigrator migrator = new HapiMigrator(MIGRATION_TABLE_NAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
		migrator.addAllTasksForUnitTest(allTasks);
		migrator.createMigrationTableIfRequired();
		migrator.setExistingSchemaFromCurrentDdl(true);
		MigrationResult outcome = migrator.migrate();
		assertThat(outcome.failedTasks).asList().isEmpty();

		BasicDataSource emptyDataSource = newDataSource();
		try {
			HapiMigrator emptyDatabaseMigrator =
				new HapiMigrator(MIGRATION_TABLE_NAME, emptyDataSource, DriverTypeEnum.H2_EMBEDDED);
			emptyDatabaseMigrator.addAllTasksForUnitTest(
				new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values()));
			emptyDatabaseMigrator.createMigrationTableIfRequired();
			emptyDatabaseMigrator.migrate();
			assertThat(fetchSuccessfulMigrationVersions(myDataSource))
				.isEqualTo(fetchSuccessfulMigrationVersions(emptyDataSource));
		} finally {
			emptyDataSource.close();
		}

		// The setting can stay: with migration history, it has no effect
		MigrationResult secondOutcome = migrator.migrate();
		assertThat(secondOutcome.succeededTasks).asList().isEmpty();
	}

	/**
	 * Every migration that was added to its version after that version had been released exists and is flagged, so a
	 * baseline runs it.
	 */
	@Test
	void testMigrationsAddedAfterRelease_areFlagged() {
		List<BaseTask> tasks = Arrays.asList(
			new HapiFhirJpaMigrationTasks(Collections.emptySet()).getAllTasks(VersionEnum.values()).toTaskArray());

		assertThat(tasks.stream()
				.filter(t -> t.hasFlag(TaskFlagEnum.RUN_DURING_BASELINE))
				.map(t -> MigrationVersion.fromVersion(t.getMigrationVersion()))
				.collect(Collectors.toSet()))
			.isEqualTo(HapiFhirJpaMigrationTasks.MIGRATIONS_ADDED_AFTER_RELEASE.stream()
				.map(MigrationVersion::fromVersion)
				.collect(Collectors.toSet()));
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

	private static Set<MigrationVersion> fetchSuccessfulMigrationVersions(DataSource theDataSource) {
		return new HapiMigrationDao(theDataSource, DriverTypeEnum.H2_EMBEDDED, MIGRATION_TABLE_NAME)
			.fetchSuccessfulMigrationVersions();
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
