package ca.uhn.fhir.jpa.migrate;

import ca.uhn.fhir.interceptor.api.HookParams;
import ca.uhn.fhir.jpa.migrate.dao.HapiMigrationDao;
import ca.uhn.fhir.jpa.migrate.entity.HapiMigrationEntity;
import ca.uhn.fhir.jpa.migrate.taskdef.BaseTask;
import ca.uhn.fhir.jpa.migrate.taskdef.ColumnTypeEnum;
import ca.uhn.fhir.jpa.migrate.taskdef.NopTask;
import ca.uhn.fhir.jpa.migrate.tasks.SchemaInitializationProvider;
import ca.uhn.fhir.jpa.migrate.tasks.api.Builder;
import ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum;
import ca.uhn.fhir.jpa.migrate.util.SqlUtil;
import ca.uhn.fhir.util.ClasspathUtil;
import ca.uhn.test.concurrency.IPointcutLatch;
import ca.uhn.test.concurrency.PointcutLatch;
import ca.uhn.test.util.LogbackTestExtension;
import jakarta.annotation.Nonnull;
import org.apache.commons.dbcp2.BasicDataSource;
import org.apache.commons.lang3.builder.EqualsBuilder;
import org.apache.commons.lang3.builder.HashCodeBuilder;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import ca.uhn.fhir.jpa.migrate.taskdef.MigrationTaskExecutionResultEnum;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SuppressWarnings("SqlDialectInspection")
class HapiMigratorIT {
	private static final Logger ourLog = LoggerFactory.getLogger(HapiMigratorIT.class);

	@RegisterExtension
	private final LogbackTestExtension myLogbackTestExtension = new LogbackTestExtension(HapiMigrator.class);
	private static final String MIGRATION_TABLENAME = "TEST_MIGRATOR_TABLE";
	private static final String TABLE_NAME_NON_SCHEMA_INIT = "NON_SCHEMA_INIT";
	private static final String TABLE_NAME_SCHEMA_INIT = "SCHEMA_INIT";
	private static final String TABLE_NAME_HFJ_RES_REINDEX_JOB = "HFJ_RES_REINDEX_JOB";
	private static final String TABLE_NAME_NON_SCHEMA_INIT_2 = "NON_SCHEMA_INIT_2";
	private static final String TABLE_NAME_SCHEMA_INIT_2 = "SCHEMA_INIT_2";

	private final BasicDataSource myDataSource = BaseMigrationTest.getDataSource();
	private final JdbcTemplate myJdbcTemplate = new JdbcTemplate(myDataSource);
	private HapiMigrationStorageSvc myMigrationStorageSvc;

	@BeforeEach
	void before() {
		HapiMigrator migrator = buildMigrator();
		migrator.createMigrationTableIfRequired();
		Integer count = myJdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + MIGRATION_TABLENAME, Integer.class);
		assertNotNull(count);
		assertTrue(count > 0);
		HapiMigrationDao migrationDao = new HapiMigrationDao(myDataSource, DriverTypeEnum.H2_EMBEDDED, MIGRATION_TABLENAME);
		myMigrationStorageSvc = new HapiMigrationStorageSvc(migrationDao);

	}

	@AfterEach
	void after() {
		myJdbcTemplate.execute("DROP TABLE " + MIGRATION_TABLENAME);
		myJdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE_NAME_HFJ_RES_REINDEX_JOB);
		myJdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE_NAME_NON_SCHEMA_INIT);
		myJdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE_NAME_SCHEMA_INIT);
		myJdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE_NAME_NON_SCHEMA_INIT_2);
		myJdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE_NAME_SCHEMA_INIT_2);
		assertEquals(0, myDataSource.getNumActive());
		HapiMigrationLock.setMaxRetryAttempts(HapiMigrationLock.DEFAULT_MAX_RETRY_ATTEMPTS);
		System.clearProperty(HapiMigrationLock.CLEAR_LOCK_TABLE_WITH_DESCRIPTION);
	}

	/** We test initialization in two cases: an empty database, and one that has been manually filled by running the schema sql. */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testInitializeSchema_existingSchemaRequiresBaselineAndSkipsBaselinedMigrations(
			boolean thePreCreateSchema) {
		if (thePreCreateSchema) {
			String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
			List<String> statements = SqlUtil.splitSqlFileIntoStatements(sql);
			for (String statement : statements) {
				myJdbcTemplate.update(statement);
			}
		}

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);

		version.initializeSchema("20250101.1", schemaInitProvider);

		Builder.BuilderAddTableByColumns nonSchemaInit =
				version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID");
		nonSchemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);

		Builder.BuilderAddTableByColumns schemaInit =
				version.addTableByColumns("20250101.3", TABLE_NAME_SCHEMA_INIT, "PID");
		schemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		schemaInit.withFlags().runEvenDuringSchemaInitialization();

		HapiMigrator migrator;
		MigrationResult outcome;

		/*
		 * Run the migrator for the first time. On an empty database, it executes the schema
		 * initialization and the task set to run even during initialization, and skips task 2.
		 * A pre-created schema without migration history requires a baseline version, and then
		 * the tasks after the baseline run.
		 */
		migrator = buildMigrator(taskList.toTaskArray());
		if (thePreCreateSchema) {
			assertThatThrownBy(migrator::migrate)
					.isInstanceOf(HapiMigrationException.class)
					.hasMessageContaining("--baseline-version");

			// The failure above happens before any task runs, so the same migrator can be reused
			migrator.setBaselineVersion("5.5.0.20250101.1");
			outcome = migrator.migrate();
			// Migration 20250101.1 is included in the baseline, so only later migrations execute.
			assertThat(toTaskVersionList(outcome))
					.as(toTaskStatementDescriptions(outcome))
					.containsExactly("20250101.2", "20250101.3");
		} else {
			outcome = migrator.migrate();
			assertThat(toTaskVersionList(outcome))
					.as(toTaskStatementDescriptions(outcome))
					.containsExactly("20250101.1", "20250101.3");
		}

		/*
		 * Run again - Nothing should happen since we've already finished the migration
		 */
		migrator = buildMigrator(taskList.toTaskArray());
		outcome = migrator.migrate();
		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).isEmpty();

		/*
		 * Add another pair of tasks - Both should run
		 */
		Builder.BuilderAddTableByColumns nonSchemaInit2 =
				version.addTableByColumns("20250101.4", TABLE_NAME_NON_SCHEMA_INIT_2, "PID");
		nonSchemaInit2.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);

		Builder.BuilderAddTableByColumns schemaInit2 =
				version.addTableByColumns("20250101.5", TABLE_NAME_SCHEMA_INIT_2, "PID");
		schemaInit2.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		schemaInit2.withFlags().runEvenDuringSchemaInitialization();

		migrator = buildMigrator(taskList.toTaskArray());
		outcome = migrator.migrate();
		assertThat(toTaskVersionList(outcome))
				.as(toTaskStatementDescriptions(outcome))
				.containsExactly("20250101.4", "20250101.5");

	}

	@Test
	void test_onecall_noblock() throws InterruptedException, ExecutionException {

		ExecutorService executor = Executors.newSingleThreadExecutor();
		LatchMigrationTask latchMigrationTask = new LatchMigrationTask("only", "1");

		HapiMigrator migrator = buildMigrator(latchMigrationTask);

		latchMigrationTask.setExpectedCount(1);
		Future<MigrationResult> future = executor.submit(migrator::migrate);
		latchMigrationTask.awaitExpected();
		latchMigrationTask.release("1");

		MigrationResult result = future.get();
		assertThat(result.succeededTasks).hasSize(1);
	}

	/**
	 * The schema SQL was run before the migrator, and the migration table already contains a successful entry, but
	 * not for the schema initialization task. The history does not tell how the schema was created, so the migrator
	 * fails as for an empty migration table. With existingSchemaFromCurrentDdl, the existing schema counts as
	 * initialized as in earlier releases, and the remaining migrations are recorded without being executed.
	 */
	@Test
	void testInitializeSchema_preCreatedSchemaWithUnrelatedMigrationHistory() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}
		myMigrationStorageSvc.saveTask(new NopTask("5.5.0", "20240101.1"), 0, true);

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);

		Builder.BuilderAddTableByColumns nonSchemaInit =
				version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID");
		nonSchemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);

		Builder.BuilderAddTableByColumns schemaInit =
				version.addTableByColumns("20250101.3", TABLE_NAME_SCHEMA_INIT, "PID");
		schemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		schemaInit.withFlags().runEvenDuringSchemaInitialization();

		assertThatThrownBy(buildMigrator(taskList.toTaskArray())::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("does not record its initialization (migration 5.5.0.20250101.1)");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setExistingSchemaFromCurrentDdl(true);
		MigrationResult outcome = migrator.migrate();
		assertThat(toTaskVersionList(outcome))
				.as(toTaskStatementDescriptions(outcome))
				.containsExactly("20250101.3");
	}

	/**
	 * With an incomplete migration history, a baseline records the migrations that the table doesn't contain yet and
	 * leaves the existing entries of executed migrations as they are.
	 */
	@Test
	void testBaseline_preCreatedSchemaWithUnrelatedMigrationHistory() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}
		// Executed, unlike the entries that a dry run of HAPI FHIR 8.4.0 to 9.0.x recorded, which a baseline replaces
		myMigrationStorageSvc.saveTask(new NopTask("5.5.0", "20240101.1"), 5, true);
		Integer existingPid = myMigrationStorageSvc.fetchRecordedMigrations().stream()
				.filter(t -> "5.5.0.20240101.1".equals(t.getVersion()))
				.findFirst()
				.orElseThrow()
				.getPid();

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.addTask(new NopTask("5.5.0", "20240101.1"));
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).isEmpty();
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20240101.1", "5.5.0.20250101.1", "5.5.0.20250101.2");
		List<HapiMigrationEntity> existingEntries = myMigrationStorageSvc.fetchRecordedMigrations().stream()
				.filter(t -> "5.5.0.20240101.1".equals(t.getVersion()))
				.toList();
		assertThat(existingEntries).hasSize(1);
		assertThat(existingEntries.get(0).getPid()).isEqualTo(existingPid);
		assertThat(existingEntries.get(0).getResult()).isNull();
	}

	/**
	 * The schema indicator table is created by an earlier task in the same run, so the schema does not exist when
	 * the migration starts. The schema initialization must still be detected, and the remaining migrations must be
	 * recorded without being executed.
	 */
	@Test
	void testInitializeSchema_indicatorTableCreatedEarlierInSameRun() {
		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.executeRawSql("20250101.0", "create table HFJ_RES_REINDEX_JOB (PID bigint not null)");
		version.initializeSchema("20250101.1", schemaInitProvider);

		Builder.BuilderAddTableByColumns nonSchemaInit =
				version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID");
		nonSchemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);

		Builder.BuilderAddTableByColumns schemaInit =
				version.addTableByColumns("20250101.3", TABLE_NAME_SCHEMA_INIT, "PID");
		schemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		schemaInit.withFlags().runEvenDuringSchemaInitialization();

		MigrationResult outcome = buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(toTaskVersionList(outcome))
				.as(toTaskStatementDescriptions(outcome))
				.containsExactly("20250101.0", "20250101.3");
		Integer nonSchemaInitTables = myJdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?",
				Integer.class,
				TABLE_NAME_NON_SCHEMA_INIT);
		assertThat(nonSchemaInitTables).isZero();

		// Every task is recorded, so a second run has nothing to do
		outcome = buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).isEmpty();
	}

	@Test
	void test_existingMigrationHistory_rejectsExplicitBaseline() {
		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);
		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.migrate();

		migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("Remove the baseline version");
	}

	/**
	 * A migration that was added to its version after that version had been released may be missing from a schema of
	 * that version, so a baseline runs it.
	 */
	@Test
	void testBaseline_taskAddedAfterRelease_isExecuted() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		taskList.toTaskArray()[1].addFlag(TaskFlagEnum.RUN_DURING_BASELINE);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).containsExactly("20250101.2");
	}

	/**
	 * A dry run doesn't record anything, also not the migrations that it skips after initializing the schema.
	 */
	@Test
	void testDryRun_emptyDatabase_recordsNothing() {
		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);
		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setDryRun(true);
		migrator.migrate();

		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions()).isEmpty();
	}

	/**
	 * Without the schema initialization in the history, entries of migrations that were recorded without being
	 * executed come from a dry run of HAPI FHIR 8.4.0 to 9.0.x. A baseline replaces them, so the later ones run.
	 */
	@Test
	void testBaseline_entriesOfEarlierDryRun_areReplaced() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		NopTask laterTask = new NopTask("6.0.0", "20250201.1");
		taskList.add(laterTask);
		myMigrationStorageSvc.saveTask(taskList.toTaskArray()[1], 0, true);
		myMigrationStorageSvc.saveTask(laterTask, 0, true);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks).extracting(BaseTask::getMigrationVersion).containsExactly("6.0.0.20250201.1");
		assertThat(myMigrationStorageSvc.fetchRecordedMigrations())
				.filteredOn(t -> t.getVersion() != null)
				.extracting(HapiMigrationEntity::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20250101.1", "5.5.0.20250101.2", "6.0.0.20250201.1");
	}

	/**
	 * If the schema initialization failed in an earlier run, the schema may be incomplete, so the migrator asks to check
	 * it. The message doesn't suggest anything that loses data.
	 */
	@Test
	void testExistingSchema_failedSchemaInitialization_isReported() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		myMigrationStorageSvc.saveTask(taskList.toTaskArray()[0], 5, false);

		assertThatThrownBy(buildMigrator(taskList.toTaskArray())::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("HAPI-3089")
				.hasMessageContaining("Check the schema")
				.hasMessageNotContainingAny("Drop", "drop", "delete", "restore");
	}

	/**
	 * Once the schema has been checked, a baseline version migrates it, and the migrator logs a warning.
	 */
	@Test
	void testExistingSchema_failedSchemaInitialization_baseline_warnsAndMigrates() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		myMigrationStorageSvc.saveTask(taskList.toTaskArray()[0], 5, false);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		migrator.migrate();

		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage(
						"The baseline version assumes that the schema is complete"))
				.isPresent();
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.contains("5.5.0.20250101.1", "5.5.0.20250101.2");
	}

	/**
	 * With existingSchemaFromCurrentDdl, a failed schema initialization is handled as in earlier releases: it runs
	 * again, finds the schema and marks it as initialized.
	 */
	@Test
	void testExistingSchema_failedSchemaInitialization_existingSchemaFromCurrentDdl_migratesAsBefore() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		myMigrationStorageSvc.saveTask(taskList.toTaskArray()[0], 5, false);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setExistingSchemaFromCurrentDdl(true);
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.failedTasks).isEmpty();
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.contains("5.5.0.20250101.1", "5.5.0.20250101.2");
	}

	/**
	 * If the migration table records the schema initialization but the schema is gone, the message says so instead of
	 * suggesting to remove the baseline version, which wouldn't create a schema.
	 */
	@Test
	void testRecordedSchemaInitialization_schemaMissing_baseline_isReported() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		myMigrationStorageSvc.saveTask(taskList.toTaskArray()[0], 5, true);
		myJdbcTemplate.execute("DROP TABLE " + TABLE_NAME_HFJ_RES_REINDEX_JOB);

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("HAPI-3085")
				.hasMessageContaining("The migration table records its initialization")
				.hasMessageNotContaining("to create a new schema");
	}

	/**
	 * A schema initialization skipped with --skip-versions does nothing, so it can't skip the later migrations, and the
	 * existing schema is migrated as before.
	 */
	@Test
	void testExistingSchema_skippedSchemaInitialization_migratesAsBefore() {
		MigrationTaskList taskList = createExistingSchemaTasks();
		taskList.toTaskArray()[0].addFlag(TaskFlagEnum.DO_NOTHING);

		MigrationResult outcome = buildMigrator(taskList.toTaskArray()).migrate();

		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).containsExactly("20250101.2");
	}

	/**
	 * Creates the schema SQL and returns the tasks: the schema initialization 5.5.0.20250101.1 and a regular migration
	 * 5.5.0.20250101.2 that creates a table.
	 */
	private MigrationTaskList createExistingSchemaTasks() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}
		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);
		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);
		return taskList;
	}

	/**
	 * HAPI FHIR 8.4.0 up to 9.0.x recorded all migrations of an existing schema as applied
	 * without executing them. Such a history is kept, but the migrator warns about it.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_withoutBaseline_warns() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");

		MigrationResult outcome = buildMigrator(taskList.toTaskArray()).migrate();

		assertThat(outcome.succeededTasks).isEmpty();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage(
						"recorded all migrations as applied without executing them, because the schema already "
								+ "existed (installed_by V8_10_0)"))
				.isPresent();
	}

	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_existingSchemaFromCurrentDdl_doesNotWarn() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setExistingSchemaFromCurrentDdl(true);
		migrator.migrate();

		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isEmpty();
	}

	/**
	 * A baseline version repairs such a history: it is discarded and replaced as for a schema without history, so
	 * the migrations that were recorded without being executed run.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_baseline_replacesHistory() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.containsExactly("5.5.0.20250101.3", "6.0.0.20250201.1");
		List<HapiMigrationEntity> recorded = myMigrationStorageSvc.fetchRecordedMigrations();
		assertThat(recorded)
				.extracting(HapiMigrationEntity::getVersion)
				.containsExactlyInAnyOrder(
						"5.5.0.20250101.1", "5.5.0.20250101.2", "5.5.0.20250101.3", "6.0.0.20250201.1");
		assertThat(recorded)
				.filteredOn(t -> MigrationTaskExecutionResultEnum.BASELINED.name().equals(t.getResult()))
				.extracting(HapiMigrationEntity::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20250101.1", "5.5.0.20250101.2");
		// The entries without a version are kept
		Integer tableCreatedRecords = myJdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM " + MIGRATION_TABLENAME + " WHERE \"installed_rank\" = ?",
				Integer.class,
				HapiMigrationEntity.CREATE_TABLE_PID);
		assertThat(tableCreatedRecords).isEqualTo(1);
	}

	/**
	 * Before 8.4.0, the migrator executed the migrations of an existing schema, so the regular entries of such a run
	 * have a result or an execution time. That history is reliable, whichever version wrote it, so it is not
	 * reported, and a baseline version is rejected.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"\"result\" = 'APPLIED'", "\"execution_time\" = 5"})
	void testHistoryOfRunThatExecutedMigrations_isNotDetected(String theExecutedEntry) {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_6_0");
		assertRunThatSkippedAllMigrationsIsReported(taskList);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET " + theExecutedEntry
				+ " WHERE \"version\" = '5.5.0.20250101.2'");

		buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isEmpty();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("Remove the baseline version");
	}

	/**
	 * The whole run is replaced, also the entries of tasks that complement the DDL script, which such a run executed
	 * before the skipped migrations ran, so they run again in order. Entries of other migrators are kept.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_baseline_replacesRunOfThisMigratorOnly() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");
		NopTask ddlComplementingTask = new NopTask("6.0.0", "20250201.2");
		ddlComplementingTask.addFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION);
		taskList.add(ddlComplementingTask);
		myMigrationStorageSvc.saveTask(ddlComplementingTask, 3, true);
		myMigrationStorageSvc.saveTask(new NopTask("0.1.0", "1"), 0, true);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"installed_by\" = 'V8_10_0'");
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"result\" = 'NOT_APPLIED_PRECONDITION_NOT_MET' "
				+ "WHERE \"version\" = '6.0.0.20250201.2'");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.containsExactly("5.5.0.20250101.3", "6.0.0.20250201.1", "6.0.0.20250201.2");
		assertThat(myMigrationStorageSvc.fetchRecordedMigrations())
				.extracting(HapiMigrationEntity::getVersion)
				.contains("0.1.0.1");
	}

	/**
	 * This migrator's entries of later runs are replaced too, so that the migrations that were recorded without being
	 * executed don't run after newer ones: all migrations after the baseline version run in version order, also those
	 * that a later run had already executed.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_baseline_replacesEntriesOfLaterRuns() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_4_0");
		NopTask laterTask = new NopTask("6.0.0", "20250301.1");
		taskList.add(laterTask);
		myMigrationStorageSvc.saveTask(laterTask, 0, true);
		myJdbcTemplate.update(
				"UPDATE " + MIGRATION_TABLENAME + " SET \"installed_by\" = 'V8_10_0', \"result\" = 'APPLIED' "
						+ "WHERE \"version\" = '6.0.0.20250301.1'");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.containsExactly("5.5.0.20250101.3", "6.0.0.20250201.1", "6.0.0.20250301.1");
		assertThat(myMigrationStorageSvc.fetchRecordedMigrations())
				.filteredOn(t -> "6.0.0.20250301.1".equals(t.getVersion()))
				.extracting(HapiMigrationEntity::getInstalledBy)
				.doesNotContain("V8_10_0");
	}

	/**
	 * A later run whose version records the same installed_by, e.g. 8.12.0 after 8.10.1, which records V8_12_0 too,
	 * ends the run that skipped all migrations at its first executed or failed migration, so that run is still
	 * reported. A baseline replaces it together with the later entries.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"\"result\" = 'APPLIED', \"execution_time\" = 5", "\"success\" = false"})
	void testHistoryOfReleaseThatSkippedAllMigrations_laterRunWithSameInstalledBy_isDetected(String theLaterEntry) {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_12_0");
		NopTask laterTask = new NopTask("6.0.0", "20250301.1");
		taskList.add(laterTask);
		myMigrationStorageSvc.saveTask(laterTask, 0, true);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"installed_by\" = 'V8_12_0', " + theLaterEntry
				+ " WHERE \"version\" = '6.0.0.20250301.1'");

		buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage(
						"recorded all migrations as applied without executing them, because the schema already "
								+ "existed (installed_by V8_12_0)"))
				.isPresent();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.containsExactly("5.5.0.20250101.3", "6.0.0.20250201.1", "6.0.0.20250301.1");
		assertThat(myMigrationStorageSvc.fetchRecordedMigrations())
				.filteredOn(t -> "V8_12_0".equals(t.getInstalledBy()))
				.isEmpty();
	}

	/**
	 * A dry run of these versions right before the run recorded the regular migrations without executing them, but
	 * not the schema initialization. The run recorded the schema initialization after them, and executed the task that
	 * complements the DDL script. Both are reported and replaced together, also if the dry run used another version,
	 * e.g. 8.10.0 for the dry run and 8.10.1, which records V8_12_0, for the run.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"V8_10_0", "V8_12_0"})
	void testHistoryOfDryRunAndReleaseThatSkippedAllMigrations_isDetectedAndReplaced(String theInstalledByOfRun) {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"installed_rank\" = \"installed_rank\" + 100, "
				+ "\"installed_by\" = ? WHERE \"version\" IN ('5.5.0.20250101.1', '5.5.0.20250101.3')",
				theInstalledByOfRun);

		buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage(
						"recorded all migrations as applied without executing them"))
				.isPresent();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.containsExactly("5.5.0.20250101.3", "6.0.0.20250201.1");
		assertThat(myMigrationStorageSvc.fetchRecordedMigrations())
				.filteredOn(t -> MigrationTaskExecutionResultEnum.BASELINED.name().equals(t.getResult()))
				.extracting(HapiMigrationEntity::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20250101.1", "5.5.0.20250101.2");
	}

	/**
	 * If the schema initialization recorded a result, it created the schema, so the migrator recorded the later
	 * migrations correctly. Such a history is neither reported nor replaced.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_initializationWithResult_isNotDetected() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");
		assertRunThatSkippedAllMigrationsIsReported(taskList);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"result\" = 'APPLIED' "
				+ "WHERE \"version\" = '5.5.0.20250101.1'");

		buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isEmpty();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("Remove the baseline version");
	}

	/**
	 * Without an existing schema, the schema initialization can't have found one, so the history is not reported.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_schemaMissing_isNotDetected() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");
		assertRunThatSkippedAllMigrationsIsReported(taskList);
		myJdbcTemplate.execute("DROP TABLE " + TABLE_NAME_HFJ_RES_REINDEX_JOB);

		buildMigrator(taskList.toTaskArray()).migrate();

		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isEmpty();
	}

	/**
	 * Before 8.0.0, the migration table had no result column. From 7.4.0 on, a fresh installation recorded the
	 * migrations after creating the schema without executing them, which leads to the same entries, but without any
	 * result. Such a history is correct, so it is not reported.
	 */
	@Test
	void testHistoryOfFreshInstallationBefore800_isNotDetected() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V7_6_0");
		assertRunThatSkippedAllMigrationsIsReported(taskList);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"result\" = NULL");

		buildMigrator(taskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isEmpty();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate)
				.isInstanceOf(HapiMigrationException.class)
				.hasMessageContaining("Remove the baseline version");
	}

	/**
	 * With heavyweight migrations enabled, such a run also recorded those without executing them. The repair replaces
	 * these entries too, so the heavyweight migrations run when they are enabled.
	 */
	@Test
	void testHistoryOfReleaseThatSkippedAllMigrations_baseline_replacesSkippedHeavyweightEntries() {
		MigrationTaskList taskList = createSchemaAndHistoryOfReleaseThatSkippedAllMigrations("V8_10_0");
		NopTask heavyweightTask = new NopTask("6.0.0", "20250201.5");
		heavyweightTask.addFlag(TaskFlagEnum.HEAVYWEIGHT_SKIP_BY_DEFAULT);
		taskList.add(heavyweightTask);
		myMigrationStorageSvc.saveTask(heavyweightTask, 0, true);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"installed_by\" = 'V8_10_0'");

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		migrator.setRunHeavyweightSkippableTasks(true);
		MigrationResult outcome = migrator.migrate();

		assertThat(outcome.succeededTasks)
				.extracting(BaseTask::getMigrationVersion)
				.contains("6.0.0.20250201.5");
	}

	/**
	 * Control step for the tests of histories that are not reported: the unmodified history is reported
	 */
	private void assertRunThatSkippedAllMigrationsIsReported(MigrationTaskList theTaskList) {
		buildMigrator(theTaskList.toTaskArray()).migrate();
		assertThat(myLogbackTestExtension.findLogEventWithFormattedMessage("recorded all migrations as applied"))
				.isPresent();
		myLogbackTestExtension.clearEvents();
	}

	/**
	 * Creates the schema and the migration history that HAPI FHIR 8.4.0 to 9.0.x wrote for it: the schema
	 * initialization found the schema and did nothing (no result), the task that complements the DDL script was
	 * executed (result), and the other migrations were recorded without being executed.
	 */
	private MigrationTaskList createSchemaAndHistoryOfReleaseThatSkippedAllMigrations(String theInstalledBy) {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);
		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);
		NopTask ddlComplementingTask = new NopTask("5.5.0", "20250101.3");
		ddlComplementingTask.addFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION);
		taskList.add(ddlComplementingTask);
		taskList.add(new NopTask("6.0.0", "20250201.1"));

		for (BaseTask next : taskList) {
			myMigrationStorageSvc.saveTask(next, 0, true);
		}
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"installed_by\" = ?", theInstalledBy);
		myJdbcTemplate.update("UPDATE " + MIGRATION_TABLENAME + " SET \"result\" = 'NOT_APPLIED_NOT_FOR_THIS_DATABASE' "
				+ "WHERE \"version\" = '5.5.0.20250101.3'");
		return taskList;
	}

	/**
	 * Tasks that also run when the migrator creates a new schema complement the DDL script. A baseline does not cover
	 * them, so that a schema created by running the DDL script by hand ends up like one created by the migrator.
	 */
	@Test
	void testBaseline_tasksThatRunDuringSchemaInitialization_areExecuted() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);
		Builder.BuilderAddTableByColumns schemaInit =
				version.addTableByColumns("20250101.3", TABLE_NAME_SCHEMA_INIT, "PID");
		schemaInit.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		schemaInit.withFlags().runEvenDuringSchemaInitialization();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();

		assertThat(toTaskVersionList(outcome))
				.as(toTaskStatementDescriptions(outcome))
				.containsExactly("20250101.3");
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20250101.1", "5.5.0.20250101.2", "5.5.0.20250101.3");
	}

	/**
	 * Heavyweight tasks are only executed with --enable-heavyweight-migrations. A baseline does not record them as
	 * applied, so that a later run with that option still executes them, as after any other migration run.
	 */
	@Test
	void testBaseline_heavyweightTasks_stayPending() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		Builder.BuilderAddTableByColumns heavyweight =
				version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID");
		heavyweight.addColumn("PID").nonNullable().type(ColumnTypeEnum.LONG);
		heavyweight.withFlags().heavyweightSkipByDefault();

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();
		assertThat(toTaskVersionList(outcome)).as(toTaskStatementDescriptions(outcome)).isEmpty();
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.containsExactly("5.5.0.20250101.1");

		migrator = buildMigrator(taskList.toTaskArray());
		migrator.setRunHeavyweightSkippableTasks(true);
		outcome = migrator.migrate();
		assertThat(toTaskVersionList(outcome))
				.as(toTaskStatementDescriptions(outcome))
				.containsExactly("20250101.2");
	}

	/**
	 * The baseline entries are written in one transaction. If writing them fails, none are left behind, so that the
	 * migration can simply be rerun with the same baseline version.
	 */
	@Test
	void testBaseline_failureWhileRecording_leavesNoMigrationHistory() {
		String sql = ClasspathUtil.loadResource("/hapi-migrator-it-init-schema/h2.sql");
		for (String statement : SqlUtil.splitSqlFileIntoStatements(sql)) {
			myJdbcTemplate.update(statement);
		}

		SchemaInitializationProvider schemaInitProvider = new SchemaInitializationProvider(
			"A schema",
			"/hapi-migrator-it-init-schema",
			"HFJ_RES_REINDEX_JOB",
			true
		);

		MigrationTaskList taskList = new MigrationTaskList();
		Builder version = HapiMigrationStorageSvcTest.forVersion(taskList);
		version.initializeSchema("20250101.1", schemaInitProvider);
		version.addTableByColumns("20250101.2", TABLE_NAME_NON_SCHEMA_INIT, "PID")
				.addColumn("PID")
				.nonNullable()
				.type(ColumnTypeEnum.LONG);
		// The migration table does not accept an entry without a description
		NopTask unrecordableTask = new NopTask("5.5.0", "20250101.3") {
			@Override
			public String getDescription() {
				return null;
			}
		};

		HapiMigrator migrator = buildMigrator(taskList.toTaskArray());
		migrator.addTask(unrecordableTask);
		migrator.setBaselineVersion("5.5.0");
		assertThatThrownBy(migrator::migrate).hasMessageContaining("Description may not be null");
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions()).isEmpty();

		// Without the unrecordable task, the same baseline version works
		migrator = buildMigrator(taskList.toTaskArray());
		migrator.setBaselineVersion("5.5.0");
		MigrationResult outcome = migrator.migrate();
		assertThat(outcome.succeededTasks).isEmpty();
		assertThat(myMigrationStorageSvc.fetchAppliedMigrationVersions())
				.extracting(MigrationVersion::getVersion)
				.containsExactlyInAnyOrder("5.5.0.20250101.1", "5.5.0.20250101.2");
	}

	@Test
	void test_twocalls_block() throws InterruptedException, ExecutionException {

		ExecutorService executor = Executors.newFixedThreadPool(2);

		// Create two migrators to simulate two servers running at the same time

		LatchMigrationTask latchMigrationTask1 = new LatchMigrationTask("first", "1");
		HapiMigrator migrator1 = buildMigrator(latchMigrationTask1);

		LatchMigrationTask latchMigrationTask2 = new LatchMigrationTask("second new", "2");
		LatchMigrationTask latchMigrationTask3 = new LatchMigrationTask("third repeat", "1");
		HapiMigrator migrator2 = buildMigrator(latchMigrationTask2, latchMigrationTask3);

		// We only expect the first migration to run because the second one will block on the lock and by the time the lock
		// is released, the first one will have already run so there will be nothing to do

		latchMigrationTask1.setExpectedCount(1);
		Future<MigrationResult> future1 = executor.submit(migrator1::migrate);
		latchMigrationTask1.awaitExpected();

		// We wait until the first migration is in the middle of executing the migration task before we start the second one

		// Release the first migration task so it can complete and unblock to allow the second one to start

		latchMigrationTask1.release("1");

		latchMigrationTask2.setExpectedCount(1);
		Future<MigrationResult> future2 = executor.submit(migrator2::migrate);
		latchMigrationTask2.awaitExpected();

		// This second call shouldn't be necessary, but it will help the test fail faster with a clearer error
		latchMigrationTask2.release("2");
		latchMigrationTask3.release("3");

		MigrationResult result1 = future1.get();
		MigrationResult result2 = future2.get();

		// Tasks were only run on the first migration
		assertThat(result1.succeededTasks).hasSize(1);
		assertThat(result2.succeededTasks).hasSize(1);
	}

	@Test
	void test_twoSequentialCalls_noblock() throws InterruptedException, ExecutionException {

		ExecutorService executor = Executors.newSingleThreadExecutor();
		LatchMigrationTask latchMigrationTask = new LatchMigrationTask("first", "1");

		HapiMigrator migrator = buildMigrator(latchMigrationTask);
		assertEquals(0, countLockRecords());

		{
			latchMigrationTask.setExpectedCount(1);
			Future<MigrationResult> future = executor.submit(migrator::migrate);
			latchMigrationTask.awaitExpected();
			assertEquals(1, countLockRecords());
			latchMigrationTask.release("1");

			MigrationResult result = future.get();
			assertEquals(0, countLockRecords());
			assertThat(result.succeededTasks).hasSize(1);
		}

		{
			Future<MigrationResult> future = executor.submit(migrator::migrate);

			MigrationResult result = future.get();
			assertEquals(0, countLockRecords());
			assertThat(result.succeededTasks).hasSize(0);
		}

	}

	@Test
	void test_oldLockFails_block() {
		HapiMigrationLock.setMaxRetryAttempts(0);
		String description = UUID.randomUUID().toString();
		HapiMigrator migrator = buildMigrator();
		myMigrationStorageSvc.insertLockRecord(description);

		try {
			migrator.migrate();
			fail();
		} catch (HapiMigrationException e) {
			assertEquals("HAPI-2153: Unable to obtain table lock - another database migration may be running.  If no other database migration is running, then the previous migration did not shut down properly and the lock record needs to be deleted manually.  The lock record is located in the TEST_MIGRATOR_TABLE table with INSTALLED_RANK = -100 and DESCRIPTION = " + description, e.getMessage());
		}
	}

	@Test
	void test_oldLockWithSystemProperty_cleared() {
		HapiMigrationLock.setMaxRetryAttempts(0);
		String description = UUID.randomUUID().toString();
		HapiMigrator migrator = buildMigrator(new NopTask("1", "1"));
		myMigrationStorageSvc.insertLockRecord(description);

		System.setProperty(HapiMigrationLock.CLEAR_LOCK_TABLE_WITH_DESCRIPTION, description);

		MigrationResult result = migrator.migrate();
		assertThat(result.succeededTasks).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void test_HeavyweightSkippable(boolean theShouldRun) throws InterruptedException, ExecutionException {

		ExecutorService executor = Executors.newSingleThreadExecutor();
		LatchMigrationTask latchMigrationTask = new LatchMigrationTask("only", "1");
		latchMigrationTask.addFlag(TaskFlagEnum.HEAVYWEIGHT_SKIP_BY_DEFAULT);

		HapiMigrator migrator = buildMigrator(latchMigrationTask);
		int expectedInvocations = 0;
		if (theShouldRun) {
			migrator.setRunHeavyweightSkippableTasks(true);
			expectedInvocations = 1;
		}
		latchMigrationTask.setExpectedCount(expectedInvocations);

		Future<MigrationResult> future = executor.submit(migrator::migrate);
		latchMigrationTask.awaitExpected();
		latchMigrationTask.release("1");

		MigrationResult result = future.get();
		assertThat(result.succeededTasks).hasSize(expectedInvocations);
	}

	@SuppressWarnings("DataFlowIssue")
	private int countLockRecords() {
		return myJdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + MIGRATION_TABLENAME + " WHERE \"installed_rank\" = " + HapiMigrationLock.LOCK_PID, Integer.class);
	}

	@Nonnull
	private HapiMigrator buildMigrator(BaseTask... theTasks) {
		HapiMigrator retval = buildMigrator();
		for (BaseTask next : theTasks) {
			retval.addTask(next);
		}
		return retval;
	}

	@Nonnull
	private HapiMigrator buildMigrator() {
		return new HapiMigrator(MIGRATION_TABLENAME, myDataSource, DriverTypeEnum.H2_EMBEDDED);
	}

	private static @Nonnull String toTaskStatementDescriptions(MigrationResult outcome) {
		return "Statements:\n * " + outcome.executedStatements.stream().map(BaseTask.ExecutedStatement::toString).collect(Collectors.joining("\n * "));
	}

	private static @Nonnull List<String> toTaskVersionList(MigrationResult outcome) {
		return outcome.executedStatements.stream().map(BaseTask.ExecutedStatement::getSchemaVersion).toList();
	}

	private static class LatchMigrationTask extends BaseTask implements IPointcutLatch {
		private final PointcutLatch myLatch;
		private final PointcutLatch myWaitLatch;

		protected LatchMigrationTask(String name, String theSchemaVersion) {
			super(theSchemaVersion, theSchemaVersion);
			myLatch = new PointcutLatch("MigrationTask " + name + " called");
			myWaitLatch = new PointcutLatch("MigrationTask " + name + " wait");
			myWaitLatch.setExpectedCount(1);
		}

		@Override
		public void validate() {

		}

		@Override
		protected void doExecute() {
			try {
				myLatch.call(this);
				List<HookParams> hookParams = myWaitLatch.awaitExpected();
				ourLog.info("Latch released with parameter {}", PointcutLatch.getLatchInvocationParameter(hookParams));
				// We sleep a bit to ensure the other thread has a chance to try to get the lock.  We don't have a hook there, so sleep instead
				// Maybe we can await on a log message?
				Thread.sleep(200);
				ourLog.info("Completing execution of {}", PointcutLatch.getLatchInvocationParameter(hookParams));
			} catch (InterruptedException e) {
				throw new RuntimeException(e);
			}
		}

		@Override
		protected void generateHashCode(HashCodeBuilder theBuilder) {

		}

		@Override
		protected void generateEquals(EqualsBuilder theBuilder, BaseTask theOtherObject) {

		}

		@Override
		public void clear() {
			myLatch.clear();
		}

		@Override
		public void setExpectedCount(int theCount) {
			myLatch.setExpectedCount(theCount);
		}

		@Override
		public List<HookParams> awaitExpected() throws InterruptedException {
			return myLatch.awaitExpected();
		}

		public void release(String theLatchInvocationParameter) {
			myWaitLatch.call(theLatchInvocationParameter);
		}
	}
}
