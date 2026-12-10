package ca.uhn.fhir.jpa.migrate.taskdef;

import ca.uhn.fhir.jpa.migrate.DriverTypeEnum;
import ca.uhn.fhir.jpa.migrate.HapiMigrationException;
import ca.uhn.fhir.jpa.migrate.JdbcUtils;
import ca.uhn.fhir.jpa.migrate.MigrationResult;
import ca.uhn.fhir.jpa.migrate.tasks.api.ISchemaInitializationProvider;
import ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum;
import org.apache.commons.lang3.builder.HashCodeBuilder;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class InitializeSchemaTaskTest extends BaseTest {

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	public void testInitializeTwice(Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);

		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("DONT_MATCH_ME", false));
		getMigrator().addTask(task);
		getMigrator().migrate();
		assertThat(JdbcUtils.getTableNames(getConnectionProperties())).containsExactlyInAnyOrder("SOMETABLE");

		// Second migrate runs without issue
		getMigrator().removeAllTasksForUnitTest();
		InitializeSchemaTask identicalTask = new InitializeSchemaTask("1", "1", new TestProvider("DONT_MATCH_ME", false));
		getMigrator().addTask(identicalTask);
		getMigrator().migrate();
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingIndicatorTableMarksSchemaInitialized(Supplier<TestDatabaseDetails> theTestDatabaseDetails)
			throws SQLException {
		DriverTypeEnum driverType = before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		// If the schema exists before the migration starts and the migration table has no successful entries, the
		// migrator does not run this task: without a baseline version it fails, with one it records the task as
		// applied. The task therefore finds an existing indicator table when the table was created earlier in the
		// same run, or when the migration table already has other successful entries. As before, the task then
		// marks the schema as initialized.
		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true));
		task.setDriverType(driverType);
		task.setConnectionProperties(getConnectionProperties());
		task.execute();

		assertThat(task.initializedSchema()).isTrue();
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchemaWithoutHistory_dryRun_stillRequiresBaseline(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true));
		getMigrator().addTask(task);
		getMigrator().setDryRun(true);

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("--baseline-version")
			.hasMessageContaining("or 1 for the DDL script of this version");
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_invalidBaselineVersion_isRejected(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true));
		getMigrator().addTask(task);
		getMigrator().setBaselineVersion("not-a-version");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("Invalid baseline version");
	}

	/**
	 * A baseline version older than the schema initialization task must not let that task run against the existing
	 * schema: it would mark the schema as initialized, and every later migration would be recorded without being
	 * executed.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_baselineOlderThanSchemaInitialization_executesLaterMigrations(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true));
		NopTask laterTask = new NopTask("1", "2");
		getMigrator().addTask(task);
		getMigrator().addTask(laterTask);
		getMigrator().setBaselineVersion("0.0.0");

		MigrationResult result = getMigrator().migrate();

		assertThat(task.initializedSchema()).isFalse();
		assertThat(result.succeededTasks).containsExactly(laterTask);
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions())
			.extracting(MigrationVersion::getVersion)
			.containsExactlyInAnyOrder("1.1", "1.2");
	}

	/**
	 * A provider that cannot initialize the schema never causes later migrations to be skipped, so its existing
	 * indicator table does not require a baseline version.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingIndicatorTable_providerCannotInitializeSchema_doesNotRequireBaseline(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask task = new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", false));
		NopTask laterTask = new NopTask("1", "2");
		getMigrator().addTask(task);
		getMigrator().addTask(laterTask);

		MigrationResult result = getMigrator().migrate();

		assertThat(result.succeededTasks).containsExactly(task, laterTask);
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testNoExistingSchema_baselineVersion_isRejected(Supplier<TestDatabaseDetails> theTestDatabaseDetails)
			throws SQLException {
		before(theTestDatabaseDetails);

		getMigrator().addTask(new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().setBaselineVersion("1.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("no existing HAPI FHIR schema was found");
		assertThat(JdbcUtils.getTableNames(getConnectionProperties())).doesNotContain("SOMETABLE");
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_baselineVersionNewerThanHapiFhir_isRejected(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("1", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().setBaselineVersion("84.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("is newer than the newest release known to this migrator");
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions()).isEmpty();
	}

	/**
	 * HAPI FHIR's latest version only counts for HAPI FHIR's own tasks: for a task list with its own release numbering,
	 * a baseline version above its newest release is rejected, also if it is below HAPI FHIR's latest version.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_baselineVersionNewerThanOtherProduct_isRejected(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().setBaselineVersion("2.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("is newer than the newest release known to this migrator (1.0.0)");
	}

	/**
	 * Without a baseline version, the message suggests the newest release of the task list for its DDL script, not
	 * HAPI FHIR's latest version.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchemaOfOtherProduct_withoutBaseline_suggestsItsNewestRelease(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("HAPI-2957")
			.hasMessageContaining("or 1.0.0 for the DDL script");
	}

	/**
	 * A task list with its own release numbering, above the HAPI FHIR versions, can still be baselined.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_baselineVersionOfOtherProduct_isAccepted(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("2025.8.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().addTask(new NopTask("2025.8.0", "2"));
		getMigrator().setBaselineVersion("2025.8.0");

		MigrationResult result = getMigrator().migrate();

		assertThat(result.succeededTasks).isEmpty();
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions())
			.extracting(MigrationVersion::getVersion)
			.containsExactlyInAnyOrder("2025.8.0.1", "2025.8.0.2");
	}

	/**
	 * An init task whose provider can't initialize the schema is flagged to run during schema initialization, so a
	 * baseline doesn't cover it. If it belongs to a later release than the baseline version, it runs as in any upgrade
	 * and creates its missing table.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_baseline_runsLaterInitTaskThatCannotInitializeSchema(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask secondary =
			new InitializeSchemaTask("1.1.0", "1", new TestProvider("OTHERTABLE", false, "OTHERTABLE"));
		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().addTask(new NopTask("1.0.0", "2"));
		getMigrator().addTask(secondary);
		getMigrator().setBaselineVersion("1.0.0");

		MigrationResult result = getMigrator().migrate();

		assertThat(result.succeededTasks).containsExactly(secondary);
		assertThat(JdbcUtils.getTableNames(getConnectionProperties())).contains("OTHERTABLE");
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions())
			.extracting(MigrationVersion::getVersion)
			.containsExactlyInAnyOrder("1.0.0.1", "1.0.0.2", "1.1.0.1");
	}

	/**
	 * The baseline version is checked first, so a typo is reported before any problem with the database.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testNoExistingSchema_invalidBaselineVersion_reportsInvalidVersion(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) {
		before(theTestDatabaseDetails);

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().setBaselineVersion("8.4");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("Invalid baseline version '8.4'");
	}

	/**
	 * With several schemas, a missing one would be created and marked as initialized, and the later migrations of the
	 * existing ones would be skipped. A baseline is only supported for a single schema initialization task.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testSeveralSchemaInitializationTasks_baselineVersion_isRejected(Supplier<TestDatabaseDetails> theTestDatabaseDetails)
			throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "2", new TestProvider("OTHERTABLE", true, "OTHERTABLE")));
		getMigrator().setBaselineVersion("1.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("only supported for migration tasks with exactly one schema initialization task that creates a schema, and these have 2");
		assertThat(JdbcUtils.getTableNames(getConnectionProperties())).doesNotContain("OTHERTABLE");
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions()).isEmpty();
	}

	/**
	 * Without a schema initialization task that creates a schema, the migrator can't check that the schema exists, so
	 * a baseline is rejected. Without a baseline, such task lists are migrated as before.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testNoSchemaInitializationTaskThatCreatesSchema_baselineVersion_isRejected(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", false)));
		getMigrator().addTask(new NopTask("1.0.0", "2"));
		getMigrator().setBaselineVersion("1.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("exactly one schema initialization task that creates a schema, and these have 0");
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions()).isEmpty();
	}

	/**
	 * With several schema initialization tasks, an existing schema without migration history is migrated as before.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testSeveralSchemaInitializationTasks_withoutBaseline_migrateAsBefore(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask existingSchema = new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true));
		InitializeSchemaTask newSchema =
			new InitializeSchemaTask("1.0.0", "2", new TestProvider("OTHERTABLE", true, "OTHERTABLE"));
		getMigrator().addTask(existingSchema);
		getMigrator().addTask(newSchema);

		MigrationResult result = getMigrator().migrate();

		assertThat(result.succeededTasks).containsExactly(existingSchema, newSchema);
		assertThat(existingSchema.initializedSchema()).isTrue();
	}

	/**
	 * If the HAPI FHIR schema is missing, a baseline is rejected as such, also if the migration table contains
	 * other entries.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testNoExistingSchema_otherHistory_baselineVersion_reportsMissingSchema(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) {
		before(theTestDatabaseDetails);
		myHapiMigrationStorageSvc.saveTask(new NopTask("0.1.0", "1"), 0, true);

		getMigrator().addTask(new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true)));
		getMigrator().setBaselineVersion("1.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("no existing HAPI FHIR schema was found");
	}

	/**
	 * Without init tasks, the migrator can't detect a schema, so a baseline is rejected.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testNoInitTasks_baselineVersion_isRejected(Supplier<TestDatabaseDetails> theTestDatabaseDetails) {
		before(theTestDatabaseDetails);

		getMigrator().addTask(new NopTask("1.0.0", "1"));
		getMigrator().setBaselineVersion("1.0.0");

		assertThatThrownBy(() -> getMigrator().migrate())
			.isInstanceOf(HapiMigrationException.class)
			.hasMessageContaining("and these have 0");
	}

	/**
	 * With this setting, an existing schema without migration history counts as created from the current DDL script,
	 * as in earlier releases: the remaining migrations are recorded without being executed, except those that
	 * complement the DDL script.
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	void testExistingSchema_existingSchemaFromCurrentDdl_skipsMigrationsAsInEarlierReleases(
		Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		InitializeSchemaTask task = new InitializeSchemaTask("1.0.0", "1", new TestProvider("SOMETABLE", true));
		NopTask regularTask = new NopTask("1.0.0", "2");
		NopTask ddlComplementingTask = new NopTask("1.0.0", "3");
		ddlComplementingTask.addFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION);
		getMigrator().addTask(task);
		getMigrator().addTask(regularTask);
		getMigrator().addTask(ddlComplementingTask);
		getMigrator().setExistingSchemaFromCurrentDdl(true);

		MigrationResult result = getMigrator().migrate();

		assertThat(task.initializedSchema()).isTrue();
		assertThat(result.succeededTasks).containsExactly(task, ddlComplementingTask);
		assertThat(myHapiMigrationStorageSvc.fetchAppliedMigrationVersions())
			.extracting(MigrationVersion::getVersion)
			.containsExactlyInAnyOrder("1.0.0.1", "1.0.0.2", "1.0.0.3");
	}

	private class TestProvider implements ISchemaInitializationProvider {
		private final String mySchemaExistsIndicatorTable;
		private final boolean myCanInitializeSchema;
		private final String myCreatedTable;

		private TestProvider(String theSchemaExistsIndicatorTable, boolean theCanInitializeSchema) {
			this(theSchemaExistsIndicatorTable, theCanInitializeSchema, "SOMETABLE");
		}

		private TestProvider(String theSchemaExistsIndicatorTable, boolean theCanInitializeSchema, String theCreatedTable) {
			mySchemaExistsIndicatorTable = theSchemaExistsIndicatorTable;
			myCanInitializeSchema = theCanInitializeSchema;
			myCreatedTable = theCreatedTable;
		}

		@Override
		public List<String> getSqlStatements(DriverTypeEnum theDriverType) {
			return Collections.singletonList("create table " + myCreatedTable + " (PID bigint not null, TEXTCOL varchar(255))");
		}

		@Override
		public String getSchemaExistsIndicatorTable() {
			return mySchemaExistsIndicatorTable;
		}

		@Override
		public String getSchemaDescription() {
			return "TEST";
		}

		@Override
		public ISchemaInitializationProvider setSchemaDescription(String theSchemaDescription) {
			return this;
		}

		@Override
		public boolean canInitializeSchema() {
			return myCanInitializeSchema;
		}

		@Override
		public boolean equals(Object theO) {
			if (this == theO) return true;

			if (theO == null || getClass() != theO.getClass()) return false;

			TestProvider that = (TestProvider) theO;

			return size() == that.size();
		}

		private int size() {
			return getSqlStatements(getDriverType()).size();
		}

		// This could be stricter, but we don't want this to be brittle.
		@Override
		public int hashCode() {
			return new HashCodeBuilder(17, 37)
				.append(size())
				.toHashCode();
		}
	}
}
