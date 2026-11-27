/*-
 * #%L
 * HAPI FHIR Server - SQL Migration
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
package ca.uhn.fhir.jpa.migrate;

import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.migrate.dao.HapiMigrationDao;
import ca.uhn.fhir.jpa.migrate.taskdef.BaseTask;
import ca.uhn.fhir.jpa.migrate.taskdef.InitializeSchemaTask;
import ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum;
import ca.uhn.fhir.system.HapiSystemProperties;
import ca.uhn.fhir.util.StopWatch;
import ca.uhn.fhir.util.VersionEnum;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.Validate;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import javax.sql.DataSource;

import static org.apache.commons.lang3.StringUtils.isBlank;

public class HapiMigrator {

	private static final Logger ourLog = LoggerFactory.getLogger(HapiMigrator.class);
	private final MigrationTaskList myTaskList = new MigrationTaskList();
	private boolean myDryRun;
	private boolean myRunHeavyweightSkippableTasks;
	private boolean myNoColumnShrink;
	private final DriverTypeEnum myDriverType;
	private final DataSource myDataSource;
	private final HapiMigrationStorageSvc myHapiMigrationStorageSvc;
	private List<IHapiMigrationCallback> myCallbacks = Collections.emptyList();
	private String myBaselineVersion;

	public HapiMigrator(String theMigrationTableName, DataSource theDataSource, DriverTypeEnum theDriverType) {
		myDriverType = theDriverType;
		myDataSource = theDataSource;
		myHapiMigrationStorageSvc =
				new HapiMigrationStorageSvc(new HapiMigrationDao(theDataSource, theDriverType, theMigrationTableName));
	}

	public DataSource getDataSource() {
		return myDataSource;
	}

	/**
	 * If set to true, instead of executing migrations, will instead simply print the SQL that would be executed against the connection.
	 * @return A boolean indicating whether or not the migration should be a dry run
	 */
	public boolean isDryRun() {
		return myDryRun;
	}

	/**
	 * If set to true, instead of executing migrations, will instead simply print the SQL that would be executed against the connection.
	 */
	public void setDryRun(boolean theDryRun) {
		myDryRun = theDryRun;
	}

	/**
	 * Should we run the tasks marked with {@link ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum#HEAVYWEIGHT_SKIP_BY_DEFAULT}
	 *
	 * @since 7.4.0
	 */
	public boolean isRunHeavyweightSkippableTasks() {
		return myRunHeavyweightSkippableTasks;
	}

	/**
	 * Should we run the tasks marked with {@link ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum#HEAVYWEIGHT_SKIP_BY_DEFAULT}
	 *
	 * @since 7.4.0
	 */
	public void setRunHeavyweightSkippableTasks(boolean theRunHeavyweightSkippableTasks) {
		myRunHeavyweightSkippableTasks = theRunHeavyweightSkippableTasks;
	}

	public boolean isNoColumnShrink() {
		return myNoColumnShrink;
	}

	public void setNoColumnShrink(boolean theNoColumnShrink) {
		myNoColumnShrink = theNoColumnShrink;
	}

	/**
	 * Sets the HAPI FHIR version (e.g. {@literal 8.4.0}) or the full migration version (e.g.
	 * {@literal 8.4.0.20250515.2}) up to which an existing schema without migration history has already been migrated.
	 * Before running migrations, all migrations up to and including this version are recorded as applied, except those
	 * flagged with {@link TaskFlagEnum#RUN_DURING_SCHEMA_INITIALIZATION}, which always run, and those flagged with
	 * {@link TaskFlagEnum#HEAVYWEIGHT_SKIP_BY_DEFAULT}, which are handled as in any other migration run. For a schema
	 * created from the DDL script of this release, use this release. This is only needed once: if the migration table already
	 * contains successful migrations, or if no existing schema is found, the migration fails.
	 *
	 * @param theBaselineVersion the baseline version, or {@literal null} for none
	 */
	public void setBaselineVersion(@Nullable String theBaselineVersion) {
		myBaselineVersion = theBaselineVersion;
	}

	public DriverTypeEnum getDriverType() {
		return myDriverType;
	}

	protected StringBuilder buildExecutedStatementsString(MigrationResult theMigrationResult) {
		StringBuilder statementBuilder = new StringBuilder();
		String lastTable = null;
		for (BaseTask.ExecutedStatement next : theMigrationResult.executedStatements) {
			if (!Objects.equals(lastTable, next.getTableName())) {
				statementBuilder
						.append("\n\n-- Table: ")
						.append(next.getTableName())
						.append("\n");
				lastTable = next.getTableName();
			}

			statementBuilder.append(next.getSql()).append(";\n");

			for (Object nextArg : next.getArguments()) {
				statementBuilder.append("  -- Arg: ").append(nextArg).append("\n");
			}
		}
		return statementBuilder;
	}

	/**
	 * Helper method to clear a lock with a given UUID.
	 * @param theUUID the
	 */
	public void clearMigrationLockWithUUID(String theUUID) {
		ourLog.info("Attempting to remove lock entry. [uuid={}]", theUUID);
		boolean success = myHapiMigrationStorageSvc.deleteLockRecord(theUUID);
		if (success) {
			ourLog.info("Successfully removed lock entry. [uuid={}]", theUUID);
		} else {
			ourLog.error("Did not successfully remove lock entry. [uuid={}]", theUUID);
		}
	}

	public MigrationResult migrate() {
		ourLog.info("Loaded {} migration tasks", myTaskList.size());
		MigrationResult retval = new MigrationResult();

		// Lock the migration table so only one server migrates the database at once
		try (HapiMigrationLock ignored = new HapiMigrationLock(myHapiMigrationStorageSvc)) {
			try (DriverTypeEnum.ConnectionProperties connectionProperties =
					getDriverType().newConnectionProperties(getDataSource())) {
				Set<MigrationVersion> appliedMigrationVersions =
						myHapiMigrationStorageSvc.fetchAppliedMigrationVersions();
				Set<MigrationVersion> baselineMigrationVersions = applyBaselineIfRequired(connectionProperties);
				Set<MigrationVersion> effectiveAppliedMigrationVersions = new HashSet<>(appliedMigrationVersions);
				effectiveAppliedMigrationVersions.addAll(baselineMigrationVersions);
				MigrationTaskList newTaskList = myTaskList.diff(effectiveAppliedMigrationVersions);
				ourLog.info(
						"{} of these {} migration tasks are new.  Executing them now.",
						newTaskList.size(),
						myTaskList.size());

				if (!isRunHeavyweightSkippableTasks()) {
					newTaskList.removeIf(BaseTask::isHeavyweightSkippableTask);
				}

				boolean initializedSchema = false;
				int skippedTasksDueToSchemaMigration = 0;
				for (BaseTask next : newTaskList) {
					if (initializedSchema && !next.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)) {
						ourLog.debug(
								"Skipping task {} because schema is being initialized", next.getMigrationVersion());
						recordTaskAsCompletedIfNotDryRun(next, 0L, true);
						skippedTasksDueToSchemaMigration++;
						continue;
					}

					next.setDriverType(getDriverType());
					next.setDryRun(isDryRun());
					next.setNoColumnShrink(isNoColumnShrink());
					next.setConnectionProperties(connectionProperties);

					executeTask(next, retval);

					initializedSchema |= next.initializedSchema();
				}

				if (skippedTasksDueToSchemaMigration > 0) {
					ourLog.info(
							"Skipped {} migration tasks because schema is being initialized",
							skippedTasksDueToSchemaMigration);
				}
			}
		} catch (Exception e) {
			ourLog.error("Migration failed", e);
			if (e instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			throw new HapiMigrationException(Msg.code(2961) + "Migration failed", e);
		}

		ourLog.info(retval.summary());

		if (isDryRun()) {
			StringBuilder statementBuilder = buildExecutedStatementsString(retval);
			ourLog.info(
					"SQL that would be executed:\n\n***********************************\n{}***********************************",
					statementBuilder);
		}

		return retval;
	}

	private Set<MigrationVersion> applyBaselineIfRequired(DriverTypeEnum.ConnectionProperties theConnectionProperties)
			throws SQLException {
		boolean baselineRequested = !isBlank(myBaselineVersion);
		if (myHapiMigrationStorageSvc.hasSuccessfulMigrationVersions()) {
			if (baselineRequested) {
				throw new HapiMigrationException(Msg.code(2958)
						+ "Successful migration history was found in the migration table, so a baseline version "
						+ "is not needed. Remove the baseline version (--baseline-version) and rerun the migration.");
			}
			return Collections.emptySet();
		}

		List<InitializeSchemaTask> existingSchemaTasks =
				findSchemaInitializationTasksWithExistingSchema(JdbcUtils.getTableNames(theConnectionProperties));
		if (existingSchemaTasks.isEmpty()) {
			if (baselineRequested) {
				throw new HapiMigrationException(Msg.code(9901) + "Baseline version '" + myBaselineVersion
						+ "' was specified, but no existing HAPI FHIR schema was found. Check the database URL and "
						+ "schema, or remove the baseline version (--baseline-version) to create a new schema.");
			}
			return Collections.emptySet();
		}

		if (!baselineRequested) {
			throw new HapiMigrationException(Msg.code(2957)
					+ "Existing HAPI FHIR schema detected, but no successful migration history was found in the "
					+ "migration table. Specify the HAPI FHIR version that created or last migrated this schema "
					+ "as baseline version (for a schema created from the DDL script of this release, this release): "
					+ "with the CLI, run migrate-database once with --baseline-version (e.g. --baseline-version 8.4.0); "
					+ "in code, use SchemaMigrator#setBaselineVersion.");
		}

		Set<MigrationVersion> baselinedVersions = getTaskVersionsUpToBaseline(myBaselineVersion);
		// The schema of these tasks already exists. If they ran, they would mark the schema as initialized, and all
		// later migrations would be recorded as applied without being executed.
		for (InitializeSchemaTask next : existingSchemaTasks) {
			baselinedVersions.add(MigrationVersion.fromVersion(next.getMigrationVersion()));
		}

		List<BaseTask> baselinedTasks = new ArrayList<>();
		for (BaseTask next : myTaskList) {
			if (baselinedVersions.contains(MigrationVersion.fromVersion(next.getMigrationVersion()))) {
				baselinedTasks.add(next);
			}
		}
		String lastBaselinedVersion = baselinedTasks.stream()
				.map(t -> MigrationVersion.fromVersion(t.getMigrationVersion()))
				.max(Comparator.naturalOrder())
				.map(MigrationVersion::getVersion)
				.orElse("-");

		if (isDryRun()) {
			ourLog.info(
					"Dry run: would record {} migration tasks up to and including {} as baselined (baseline version {})",
					baselinedTasks.size(),
					lastBaselinedVersion,
					myBaselineVersion);
		} else {
			// All or nothing, so that an interrupted run does not leave a partial migration history behind
			theConnectionProperties
					.getTxTemplate()
					.executeWithoutResult(t -> baselinedTasks.forEach(myHapiMigrationStorageSvc::saveTaskAsBaselined));
			ourLog.info(
					"Recorded {} migration tasks up to and including {} as baselined (baseline version {})",
					baselinedTasks.size(),
					lastBaselinedVersion,
					myBaselineVersion);
		}
		return baselinedVersions;
	}

	/**
	 * @return the schema initialization tasks whose schema already exists, i.e. whose indicator table is present.
	 * 	Only tasks whose provider can initialize the schema are returned, because only those cause the later migrations
	 * 	to be skipped.
	 */
	private List<InitializeSchemaTask> findSchemaInitializationTasksWithExistingSchema(Set<String> theTableNames) {
		List<InitializeSchemaTask> retVal = new ArrayList<>();
		for (BaseTask next : myTaskList) {
			if (next instanceof InitializeSchemaTask initializeSchemaTask
					&& initializeSchemaTask.getSchemaInitializationProvider().canInitializeSchema()) {
				String indicatorTable =
						initializeSchemaTask.getSchemaInitializationProvider().getSchemaExistsIndicatorTable();
				if (theTableNames.stream().anyMatch(t -> t.equalsIgnoreCase(indicatorTable))) {
					retVal.add(initializeSchemaTask);
				}
			}
		}
		return retVal;
	}

	private Set<MigrationVersion> getTaskVersionsUpToBaseline(String theBaselineVersion) {
		String baselineVersion = theBaselineVersion.trim().replace('_', '.');
		Function<BaseTask, String> taskVersionToCompare;
		String baselineRelease;
		if (baselineVersion.matches("\\d+\\.\\d+\\.\\d+")) {
			// A product version like 8.4.0 was supplied, so every migration belonging to that release or an
			// earlier one is part of the baseline.
			taskVersionToCompare = HapiMigrator::getReleaseVersion;
			baselineRelease = baselineVersion;
		} else if (baselineVersion.matches("\\d+\\.\\d+\\.\\d+\\." + BaseTask.MIGRATION_VERSION_PATTERN)) {
			taskVersionToCompare = BaseTask::getMigrationVersion;
			baselineRelease = baselineVersion.replaceFirst("^(\\d+\\.\\d+\\.\\d+)\\..*$", "$1");
		} else {
			throw new HapiMigrationException(
					Msg.code(2962) + "Invalid baseline version '" + theBaselineVersion
							+ "'. Expected a product version (e.g. 8.4.0) or a full migration version (e.g. 8.4.0.20250515.2).");
		}

		String latestRelease = VersionEnum.latestVersion().getVersionedDocsSlug();
		if (MigrationVersion.fromVersion(baselineRelease).compareTo(MigrationVersion.fromVersion(latestRelease)) > 0) {
			throw new HapiMigrationException(Msg.code(9902) + "Baseline version '" + theBaselineVersion
					+ "' is newer than this HAPI FHIR version (" + latestRelease
					+ "). Specify the HAPI FHIR version that created or last migrated the existing schema.");
		}

		MigrationVersion baseline = MigrationVersion.fromVersion(baselineVersion);
		Set<MigrationVersion> retVal = new HashSet<>();
		for (BaseTask next : myTaskList) {
			// These tasks complement the DDL script: they also run when the migrator creates a new schema, and they
			// are written to run against a schema that already contains their changes. They are never baselined, so
			// that a baselined schema gets them as well, e.g. a schema created by running the DDL script by hand.
			if (next.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)
					&& !(next instanceof InitializeSchemaTask)) {
				continue;
			}
			// These tasks are optional and are only executed with --enable-heavyweight-migrations. Until then, they
			// stay pending, as after any other migration run, so a later run with that option can still apply them.
			if (next.isHeavyweightSkippableTask()) {
				continue;
			}
			if (MigrationVersion.fromVersion(taskVersionToCompare.apply(next)).compareTo(baseline) <= 0) {
				retVal.add(MigrationVersion.fromVersion(next.getMigrationVersion()));
			}
		}
		return retVal;
	}

	/**
	 * @return the release part of the task's migration version, normalized as in {@link BaseTask#getMigrationVersion()}
	 */
	private static String getReleaseVersion(BaseTask theTask) {
		String productVersion = theTask.getProductVersion();
		return productVersion.startsWith("V") ? productVersion.substring(1) : productVersion;
	}

	private void executeTask(BaseTask theTask, MigrationResult theMigrationResult) {
		StopWatch sw = new StopWatch();
		try {
			if (isDryRun()) {
				ourLog.info("Dry run {} {}", theTask.getMigrationVersion(), theTask.getDescription());
			} else {
				ourLog.info("Executing {} {}", theTask.getMigrationVersion(), theTask.getDescription());
			}
			preExecute(theTask);
			theTask.execute();
			recordTaskAsCompletedIfNotDryRun(theTask, sw.getMillis(), true);
			theMigrationResult.changes += theTask.getChangesCount();
			theMigrationResult.executionResult = theTask.getExecutionResult();
			theMigrationResult.executedStatements.addAll(theTask.getExecutedStatements());
			theMigrationResult.succeededTasks.add(theTask);
		} catch (SQLException | HapiMigrationException e) {
			theMigrationResult.failedTasks.add(theTask);
			recordTaskAsCompletedIfNotDryRun(theTask, sw.getMillis(), false);
			String description = theTask.getDescription();
			if (isBlank(description)) {
				description = theTask.getClass().getSimpleName();
			}
			String prefix = String.format(
					"Failure executing task '%s', for driver: %s, aborting! Cause: ", description, getDriverType());
			throw new HapiMigrationException(Msg.code(47) + prefix + e, theMigrationResult, e);
		}
	}

	private void preExecute(BaseTask theTask) {
		myCallbacks.forEach(action -> action.preExecution(theTask));
	}

	private void recordTaskAsCompletedIfNotDryRun(BaseTask theNext, long theExecutionMillis, boolean theSuccess) {
		if (!theNext.isDryRun()) {
			myHapiMigrationStorageSvc.saveTask(theNext, Math.toIntExact(theExecutionMillis), theSuccess);
		}
	}

	public void addTasks(Iterable<BaseTask> theMigrationTasks) {
		if (HapiSystemProperties.isUnitTestModeEnabled()) {
			ourLog.info("Skipping tasks because unit test mode is enabled");
			// Tests only need to initialize the schemas. No need to run all the migrations for every test.
			for (BaseTask task : theMigrationTasks) {
				if (task instanceof InitializeSchemaTask) {
					addTask(task);
				}
			}
		} else {
			myTaskList.append(theMigrationTasks);
		}
	}

	/**
	 * Unlike {@link #addTasks(Iterable)}, this method always adds all tasks
	 */
	public void addAllTasksForUnitTest(Iterable<BaseTask> theMigrationTasks) {
		myTaskList.append(theMigrationTasks);
	}

	public void addTask(BaseTask theTask) {
		// Don't add a check for unit test mode here - We call this from
		// tests which expect tasks to always be added
		myTaskList.add(theTask);
	}

	public void setCallbacks(@Nonnull List<IHapiMigrationCallback> theCallbacks) {
		Validate.notNull(theCallbacks, "theCallbacks must not be null");
		myCallbacks = theCallbacks;
	}

	@VisibleForTesting
	public void removeAllTasksForUnitTest() {
		myTaskList.clear();
	}

	public void createMigrationTableIfRequired() {
		if (!myDryRun) {
			myHapiMigrationStorageSvc.createMigrationTableIfRequired();
		}
	}
}
