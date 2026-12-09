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
import ca.uhn.fhir.jpa.migrate.entity.HapiMigrationEntity;
import ca.uhn.fhir.jpa.migrate.taskdef.BaseTask;
import ca.uhn.fhir.jpa.migrate.taskdef.InitializeSchemaTask;
import ca.uhn.fhir.jpa.migrate.tasks.api.TaskFlagEnum;
import ca.uhn.fhir.system.HapiSystemProperties;
import ca.uhn.fhir.util.StopWatch;
import ca.uhn.fhir.util.VersionEnum;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.Validate;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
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
	private boolean myExistingSchemaFromCurrentDdl;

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
	 * Sets the version of an existing schema whose creation the migration table does not record, because the table is
	 * empty or only contains other entries: the HAPI FHIR version (e.g. {@literal 8.4.0})
	 * or full migration version (e.g. {@literal 8.4.0.20250515.2}) whose DDL script or whose server created the schema,
	 * or up to which the migrator had migrated it. For a schema created by {@literal hibernate.hbm2ddl.auto}, this is
	 * the version of the first server that ran against the database, also if later servers extended it.
	 * <p>
	 * The schema is then migrated like a fresh installation of that version: migrations up to and including that
	 * version are recorded as applied, except those flagged with {@link TaskFlagEnum#RUN_DURING_SCHEMA_INITIALIZATION},
	 * which complement the DDL script and run, those flagged with {@link TaskFlagEnum#RUN_DURING_BASELINE}, which were
	 * added to their version after its release and run, and heavyweight migrations, which stay pending as after any
	 * other migration run. Then the later migrations run.
	 * <p>
	 * Migrations that the migration table already records are left as they are, with two exceptions. Entries of this
	 * migrator's migrations that were recorded without being executed, as a dry run of HAPI FHIR 8.4.0 to 9.0.x did,
	 * are replaced. If a migration run of HAPI FHIR 8.4.0 to 9.0.x recorded the migrations of the existing schema as
	 * applied without executing them, this migrator's entries from that run on are replaced, including those of later
	 * runs, so that all migrations after the baseline version run in order, as for a schema without migration history.
	 * <p>
	 * This is only needed once. Apart from the second exception, the migration fails if the migration table already
	 * records the creation of the schema. It also fails if no existing schema is found, or if the migration tasks
	 * don't have exactly one schema initialization task that creates a schema.
	 *
	 * @param theBaselineVersion the baseline version, or {@literal null} for none
	 */
	public void setBaselineVersion(@Nullable String theBaselineVersion) {
		myBaselineVersion = theBaselineVersion;
	}

	/**
	 * If set to {@literal true}, an existing schema whose creation the migration table does not record is assumed to
	 * have been created from the DDL script of this release, as in earlier releases: all migrations are recorded as applied without being
	 * executed, except those flagged with {@link TaskFlagEnum#RUN_DURING_SCHEMA_INITIALIZATION}, which complement the
	 * DDL script and run. Without this setting, such a schema requires a baseline version.
	 * <p>
	 * This also applies if the migration table records that the schema initialization failed in an earlier run, and it
	 * hides the warning about a migration run in which HAPI FHIR 8.4.0 to 9.0.x recorded all migrations as applied
	 * without executing them, which is correct for a schema created from the DDL script of that version. Apart from
	 * that, this has no effect if the migration table records the creation of the schema, if no schema exists, or if
	 * a baseline version is set. Unlike a baseline version, it can therefore stay set, e.g. for a server that migrates at startup
	 * and whose schema is always created from the DDL script.
	 *
	 * @param theExistingSchemaFromCurrentDdl whether an existing schema whose creation the migration table does not
	 * 	record was created from the DDL script of this release
	 */
	public void setExistingSchemaFromCurrentDdl(boolean theExistingSchemaFromCurrentDdl) {
		myExistingSchemaFromCurrentDdl = theExistingSchemaFromCurrentDdl;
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
				Set<MigrationVersion> effectiveAppliedMigrationVersions =
						applyBaselineIfRequired(connectionProperties, appliedMigrationVersions);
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

	/**
	 * Checks whether the migration history tells which migrations the existing schema contains, and applies the
	 * baseline version if one is set.
	 *
	 * @return the migrations to treat as applied: the recorded ones, plus those recorded as baselined in this run
	 */
	private Set<MigrationVersion> applyBaselineIfRequired(
			DriverTypeEnum.ConnectionProperties theConnectionProperties,
			Set<MigrationVersion> theAppliedMigrationVersions)
			throws SQLException {
		boolean baselineRequested = !isBlank(myBaselineVersion);
		// Check the baseline version first, so that a typo is reported before any problem with the database
		Predicate<BaseTask> upToBaseline = baselineRequested ? newUpToBaselinePredicate(myBaselineVersion) : t -> false;

		// Only these tasks can mark the schema as initialized, which makes the migrator record all later migrations as
		// applied without executing them. A task skipped with --skip-versions does nothing, so it can't.
		List<InitializeSchemaTask> rootTasks = new ArrayList<>();
		for (BaseTask next : myTaskList) {
			if (next instanceof InitializeSchemaTask initializeSchemaTask
					&& canInitializeSchema(initializeSchemaTask)
					&& !initializeSchemaTask.isDoNothing()) {
				rootTasks.add(initializeSchemaTask);
			}
		}
		// A baseline is only supported for a single schema initialization task that creates a schema, as in HAPI FHIR's
		// own migration tasks. With several, a missing schema would be created and marked as initialized, and the later
		// migrations of the existing ones would be recorded without being executed. Without a baseline, such task
		// lists are migrated as before.
		if (rootTasks.size() != 1) {
			if (baselineRequested) {
				throw new HapiMigrationException(Msg.code(3087) + "Baseline version '" + myBaselineVersion
						+ "' was specified, but a baseline version is only supported for migration tasks with exactly "
						+ "one schema initialization task that creates a schema, and these have " + rootTasks.size()
						+ ".");
			}
			return theAppliedMigrationVersions;
		}
		InitializeSchemaTask rootTask = rootTasks.get(0);
		MigrationVersion rootVersion = MigrationVersion.fromVersion(rootTask.getMigrationVersion());
		// The migration history only tells which migrations the schema contains if it records how the schema was
		// created. This is missing if the migration table is empty, or if it only contains other entries.
		boolean schemaInitializationRecorded = theAppliedMigrationVersions.contains(rootVersion);
		List<HapiMigrationEntity> runThatSkipped = List.of();
		if (schemaInitializationRecorded) {
			if (!baselineRequested && myExistingSchemaFromCurrentDdl) {
				// Such a server expects the history that a run which skipped all migrations writes
				return theAppliedMigrationVersions;
			}
			runThatSkipped = findRunThatSkippedAllMigrations(rootTask);
			if (!baselineRequested) {
				// Listing the tables can be slow, so it is only done for such a run
				if (!runThatSkipped.isEmpty()
						&& hasIndicatorTable(rootTask, JdbcUtils.getTableNames(theConnectionProperties))) {
					ourLog.warn(
							"The migration history shows that a migration run recorded all migrations as applied "
									+ "without executing them, because the schema already existed (installed_by {}). "
									+ "HAPI FHIR 8.4.0 to 9.0.x did this for every existing schema, later versions only "
									+ "with SchemaMigrator#setExistingSchemaFromCurrentDdl. It is only correct if the "
									+ "schema was created from the DDL script of the version that ran the migration; then "
									+ "this warning can be ignored, and a server can hide it with that setting. "
									+ "Otherwise, e.g. if "
									+ "hibernate.hbm2ddl.auto created the schema, migrations are missing: run the "
									+ "migration once with --baseline-version set to the HAPI FHIR version that created "
									+ "the schema (see the upgrade guide).",
							runThatSkipped.get(0).getInstalledBy());
				}
				return theAppliedMigrationVersions;
			}
		}

		boolean schemaExists = hasIndicatorTable(rootTask, JdbcUtils.getTableNames(theConnectionProperties));
		if (baselineRequested && !schemaExists) {
			throw new HapiMigrationException(Msg.code(3085) + "Baseline version '" + myBaselineVersion
					+ "' was specified, but no existing HAPI FHIR schema was found. "
					+ (schemaInitializationRecorded
							? "The migration table records its initialization (migration "
									+ rootTask.getMigrationVersion() + ") though. Check the database URL and schema."
							: "Check the database URL and schema, or remove the baseline version "
									+ "(--baseline-version) to create a new schema."));
		}
		if (!schemaExists || (schemaInitializationRecorded && runThatSkipped.isEmpty())) {
			if (baselineRequested) {
				throw new HapiMigrationException(Msg.code(2958)
						+ "The migration table already records the migrations of this schema, so a baseline version "
						+ "is not needed. Remove the baseline version (--baseline-version) and rerun the migration.");
			}
			return theAppliedMigrationVersions;
		}

		// The schema exists, but the migration history doesn't record its creation, or a run that skipped all
		// migrations recorded it. Only a baseline gets past the checks below in the second case.
		if (!baselineRequested && myExistingSchemaFromCurrentDdl) {
			// As in earlier releases, also if the migration table records that the schema initialization failed
			return theAppliedMigrationVersions;
		}
		List<HapiMigrationEntity> recordedMigrations = myHapiMigrationStorageSvc.fetchRecordedMigrations();
		boolean schemaInitializationFailed = !schemaInitializationRecorded
				&& recordedMigrations.stream()
						.anyMatch(t -> t.getVersion() != null
								&& rootVersion.equals(MigrationVersion.fromVersion(t.getVersion()))
								&& !Boolean.TRUE.equals(t.getSuccess()));
		if (!baselineRequested) {
			if (schemaInitializationFailed) {
				throw new HapiMigrationException(Msg.code(3089)
						+ "The migration table records that the initialization of the HAPI FHIR schema (migration "
						+ rootTask.getMigrationVersion() + ") failed in an earlier migration run, so the schema may be "
						+ "incomplete. Check the schema, e.g. against the DDL script of the HAPI FHIR version that ran "
						+ "that migration. Once it is complete, e.g. because the DDL script or hibernate.hbm2ddl.auto "
						+ "completed it, run the migration once with --baseline-version set to the HAPI FHIR version "
						+ "that created the schema (see the upgrade guide).");
			}
			throw new HapiMigrationException(Msg.code(2957)
					+ "Existing HAPI FHIR schema detected, but the migration table does not record its "
					+ "initialization (migration " + rootTask.getMigrationVersion() + "), so the migrator cannot tell "
					+ "which migrations the schema contains. Specify the HAPI FHIR version that created this schema as "
					+ "baseline version: for a schema created by hibernate.hbm2ddl.auto, the version of the first server "
					+ "that ran against the database, or " + getNewestRelease().getVersion() + " for the DDL script of "
					+ "this version. With the CLI, run migrate-database once with --baseline-version; in code, use "
					+ "SchemaMigrator#setBaselineVersion, or SchemaMigrator#setExistingSchemaFromCurrentDdl for a "
					+ "schema that is always created from the DDL script of this version.");
		}
		if (schemaInitializationFailed) {
			ourLog.warn(
					"The migration table records that the initialization of the HAPI FHIR schema (migration {}) failed "
							+ "in an earlier migration run. The baseline version assumes that the schema is complete.",
					rootTask.getMigrationVersion());
		}

		List<HapiMigrationEntity> entriesToReplace;
		if (schemaInitializationRecorded) {
			// The run that recorded the migrations without executing them is replaced, together with this migrator's
			// entries of later runs. Otherwise the skipped migrations would execute after the newer migrations that
			// those runs executed, and could undo their changes, e.g. shrink a column again. As for a schema without
			// migration history, all migrations after the baseline version then run in order.
			entriesToReplace = getEntriesFromRunOn(runThatSkipped, recordedMigrations);
		} else {
			// Without the schema initialization in the history, entries of this migrator's regular migrations that
			// were recorded without being executed come from a dry run of HAPI FHIR 8.4.0 to 9.0.x, which recorded
			// the migrations it skipped. They are replaced like the missing history.
			Map<MigrationVersion, BaseTask> tasksByVersion = getTasksByVersion();
			entriesToReplace = new ArrayList<>();
			for (HapiMigrationEntity next : recordedMigrations) {
				BaseTask task = next.getVersion() != null
						? tasksByVersion.get(MigrationVersion.fromVersion(next.getVersion()))
						: null;
				if (task != null
						&& Boolean.TRUE.equals(next.getSuccess())
						&& !task.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)
						&& isRecordedWithoutExecution(next)) {
					entriesToReplace.add(next);
				}
			}
		}
		Set<MigrationVersion> recordedVersions = getSuccessfulVersions(recordedMigrations, entriesToReplace);

		List<BaseTask> baselinedTasks = new ArrayList<>();
		int ddlComplementingTasks = 0;
		int heavyweightTasks = 0;
		int tasksAddedAfterRelease = 0;
		MigrationVersion lastBaselinedVersion = null;
		for (BaseTask next : myTaskList) {
			MigrationVersion version = MigrationVersion.fromVersion(next.getMigrationVersion());
			if (recordedVersions.contains(version)) {
				// Already recorded, e.g. an unrelated entry in an otherwise incomplete migration history
				continue;
			} else if (next == rootTask) {
				// Its schema exists (checked above). If this task ran, it would mark the schema as initialized, and all
				// later migrations would be recorded as applied without being executed.
				baselinedTasks.add(next);
			} else if (!upToBaseline.test(next)) {
				continue;
			} else if (next.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)) {
				// These tasks complement the DDL script, so a fresh installation runs them after creating the schema.
				// A baselined schema is migrated like a fresh installation of the baseline version, so they run here
				// as well, e.g. to drop FK_RESLINK_TARGET from a schema that Hibernate created. If the migrator had
				// migrated the schema before and only the migration history was lost, they run a second time and
				// bring the schema to the state of a fresh installation.
				if (next.isHeavyweightSkippableTask() && !isRunHeavyweightSkippableTasks()) {
					heavyweightTasks++;
				} else {
					ddlComplementingTasks++;
				}
			} else if (next.isHeavyweightSkippableTask()) {
				// These tasks only run with --enable-heavyweight-migrations. As after any other migration run, they
				// stay pending, so a later run with that option can still apply them.
				heavyweightTasks++;
			} else if (next.hasFlag(TaskFlagEnum.RUN_DURING_BASELINE)) {
				// This task was added to its version after that version had been released, so the schema may lack its
				// change. It checks whether the change already exists, so it runs.
				tasksAddedAfterRelease++;
			} else {
				baselinedTasks.add(next);
				if (lastBaselinedVersion == null || version.compareTo(lastBaselinedVersion) > 0) {
					lastBaselinedVersion = version;
				}
			}
		}

		if (!isDryRun()) {
			// All or nothing, so that an interrupted run leaves the migration history as it was
			theConnectionProperties.getTxTemplate().executeWithoutResult(t -> {
				if (!entriesToReplace.isEmpty()) {
					myHapiMigrationStorageSvc.deleteRecordedMigrations(entriesToReplace);
				}
				baselinedTasks.forEach(myHapiMigrationStorageSvc::saveTaskAsBaselined);
			});
		}
		if (schemaInitializationRecorded) {
			ourLog.info(
					"{} {} entries of the migration run that recorded the migrations without executing them "
							+ "(installed_by {}) and of later migration runs",
					isDryRun() ? "Dry run: would replace" : "Replaced",
					entriesToReplace.size(),
					// The schema initialization of that run, as the other entries aren't sorted
					runThatSkipped.get(0).getInstalledBy());
		} else if (!entriesToReplace.isEmpty()) {
			ourLog.info(
					"{} {} entries of migrations that were recorded without being executed, e.g. by a dry run",
					isDryRun() ? "Dry run: would replace" : "Replaced",
					entriesToReplace.size());
		}
		ourLog.info(
				"{} {} migration tasks as baselined (baseline version {}, last migration up to that version {}). Not "
						+ "baselined, as after a fresh installation of that version: {} tasks that complement the DDL "
						+ "script, which are executed (those for other databases are recorded as not applicable), {} "
						+ "tasks that were added to their version after it was released, which are executed and detect "
						+ "whether their change already exists, and {} heavyweight tasks, which stay pending unless "
						+ "heavyweight migrations are enabled.",
				isDryRun() ? "Dry run: would record" : "Recorded",
				baselinedTasks.size(),
				myBaselineVersion,
				lastBaselinedVersion != null ? lastBaselinedVersion.getVersion() : "-",
				ddlComplementingTasks,
				tasksAddedAfterRelease,
				heavyweightTasks);

		Set<MigrationVersion> retVal = new HashSet<>(recordedVersions);
		for (BaseTask next : baselinedTasks) {
			retVal.add(MigrationVersion.fromVersion(next.getMigrationVersion()));
		}
		return retVal;
	}

	/**
	 * HAPI FHIR 8.4.0 up to 9.0.x marked an existing schema as initialized when it first migrated it, and recorded all
	 * other migrations as applied without executing them. Such a migration run shows in the history: the entry of the
	 * schema initialization has no result, because the task found the schema and did nothing, and the regular
	 * migrations recorded after it have no result and took no time. The tasks that complement the DDL script were
	 * executed and have a result. A dry run of these versions right before that run recorded the regular migrations
	 * the same way, but before the schema initialization, which it didn't record.
	 * <p>
	 * The run ends where the entries of another version of the migrator start (installed_by), or at the first regular
	 * migration that was executed or failed, which a later run executed whose version records the same installed_by
	 * (a patch release can record a later version, e.g. 8.10.1 records V8_12_0 like 8.12.0). A run that executed the
	 * migrations, as earlier versions did, therefore ends at its first regular migration, which accessed the database
	 * and so normally has a result or took at least a millisecond, and is not reported. A schema created from the DDL
	 * script of the
	 * version that ran the migration leads to the same history as a run that skipped all migrations, which is correct
	 * then; later versions only write it with existingSchemaFromCurrentDdl.
	 *
	 * @return the entries of such a run that belong to this migrator's tasks, including the schema initialization, or
	 * 	an empty list
	 */
	private List<HapiMigrationEntity> findRunThatSkippedAllMigrations(InitializeSchemaTask theRootTask) {
		Map<MigrationVersion, BaseTask> tasksByVersion = getTasksByVersion();
		MigrationVersion rootVersion = MigrationVersion.fromVersion(theRootTask.getMigrationVersion());
		List<HapiMigrationEntity> entries = new ArrayList<>(myHapiMigrationStorageSvc.fetchRecordedMigrations());
		// e.g. the record of the table creation
		entries.removeIf(t -> t.getVersion() == null);
		entries.sort(Comparator.comparing(HapiMigrationEntity::getPid));

		int rootIndex = -1;
		for (int i = 0; i < entries.size() && rootIndex < 0; i++) {
			HapiMigrationEntity next = entries.get(i);
			if (rootVersion.equals(MigrationVersion.fromVersion(next.getVersion()))
					&& Boolean.TRUE.equals(next.getSuccess())
					&& next.getResult() == null) {
				rootIndex = i;
			}
		}
		if (rootIndex < 0) {
			return List.of();
		}
		String installedBy = entries.get(rootIndex).getInstalledBy();
		List<HapiMigrationEntity> retVal = new ArrayList<>();
		retVal.add(entries.get(rootIndex));
		int regularMigrations = 0;

		// The entries of a dry run right before the run, also of another version: every run records the schema
		// initialization first, so this migrator's entries before it were recorded by a dry run
		for (int i = rootIndex - 1; i >= 0; i--) {
			HapiMigrationEntity next = entries.get(i);
			BaseTask task = tasksByVersion.get(MigrationVersion.fromVersion(next.getVersion()));
			if (task == null) {
				// Another migrator's entry
				continue;
			}
			// A dry run executed the tasks that complement the DDL script, so it didn't record them
			if (task.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)
					|| !Boolean.TRUE.equals(next.getSuccess())
					|| !isRecordedWithoutExecution(next)) {
				break;
			}
			retVal.add(next);
			if (!task.isHeavyweightSkippableTask()) {
				regularMigrations++;
			}
		}

		boolean anyResult = false;
		for (int i = rootIndex + 1; i < entries.size(); i++) {
			HapiMigrationEntity next = entries.get(i);
			if (!Objects.equals(next.getInstalledBy(), installedBy)) {
				break;
			}
			BaseTask task = tasksByVersion.get(MigrationVersion.fromVersion(next.getVersion()));
			if (task == null) {
				// Another migrator's entry
				continue;
			}
			boolean recordedWithoutExecution = isRecordedWithoutExecution(next);
			if (task.hasFlag(TaskFlagEnum.RUN_DURING_SCHEMA_INITIALIZATION)) {
				// Such a run executed these, and recorded their result
				retVal.add(next);
				anyResult |= next.getResult() != null;
				continue;
			}
			if (task.isHeavyweightSkippableTask()) {
				// With heavyweight migrations enabled, such a run recorded these without executing them too.
				// Otherwise they are pending, and an entry comes from a later run that executed them.
				if (recordedWithoutExecution) {
					retVal.add(next);
				}
				continue;
			}
			if (!Boolean.TRUE.equals(next.getSuccess()) || !recordedWithoutExecution) {
				break;
			}
			retVal.add(next);
			regularMigrations++;
		}
		// The migration table has a result column since 8.0.0. Without any result, the run is older: from 7.4.0 on, a
		// fresh installation recorded the migrations after creating the schema like this too, which is correct.
		return regularMigrations > 0 && anyResult ? retVal : List.of();
	}

	/**
	 * @return this migrator's entries from the first entry of the run on, by installed_rank
	 */
	private List<HapiMigrationEntity> getEntriesFromRunOn(
			List<HapiMigrationEntity> theRun, List<HapiMigrationEntity> theRecordedMigrations) {
		int firstPid =
				theRun.stream().mapToInt(HapiMigrationEntity::getPid).min().orElseThrow();
		Map<MigrationVersion, BaseTask> tasksByVersion = getTasksByVersion();
		List<HapiMigrationEntity> retVal = new ArrayList<>();
		for (HapiMigrationEntity next : theRecordedMigrations) {
			if (next.getVersion() != null
					&& next.getPid() >= firstPid
					&& tasksByVersion.containsKey(MigrationVersion.fromVersion(next.getVersion()))) {
				retVal.add(next);
			}
		}
		return retVal;
	}

	/**
	 * @return whether the migration was recorded without being executed, as the migrator does for the migrations it
	 * 	skips after initializing a schema
	 */
	private static boolean isRecordedWithoutExecution(HapiMigrationEntity theEntry) {
		return theEntry.getResult() == null && Integer.valueOf(0).equals(theEntry.getExecutionTime());
	}

	/**
	 * @return the versions of the successful entries, except those of the excluded entries
	 */
	private static Set<MigrationVersion> getSuccessfulVersions(
			List<HapiMigrationEntity> theEntries, List<HapiMigrationEntity> theExcludedEntries) {
		Set<Integer> excludedPids = new HashSet<>();
		for (HapiMigrationEntity next : theExcludedEntries) {
			excludedPids.add(next.getPid());
		}
		Set<MigrationVersion> retVal = new HashSet<>();
		for (HapiMigrationEntity next : theEntries) {
			if (next.getVersion() != null
					&& Boolean.TRUE.equals(next.getSuccess())
					&& !excludedPids.contains(next.getPid())) {
				retVal.add(MigrationVersion.fromVersion(next.getVersion()));
			}
		}
		return retVal;
	}

	private Map<MigrationVersion, BaseTask> getTasksByVersion() {
		Map<MigrationVersion, BaseTask> retVal = new HashMap<>();
		for (BaseTask next : myTaskList) {
			retVal.put(MigrationVersion.fromVersion(next.getMigrationVersion()), next);
		}
		return retVal;
	}

	private static boolean canInitializeSchema(InitializeSchemaTask theTask) {
		return theTask.getSchemaInitializationProvider().canInitializeSchema();
	}

	private static boolean hasIndicatorTable(InitializeSchemaTask theTask, Set<String> theTableNames) {
		String indicatorTable = theTask.getSchemaInitializationProvider().getSchemaExistsIndicatorTable();
		return theTableNames.stream().anyMatch(t -> t.equalsIgnoreCase(indicatorTable));
	}

	/**
	 * @return a predicate that is true for the tasks whose version is at or below the baseline version
	 */
	private Predicate<BaseTask> newUpToBaselinePredicate(String theBaselineVersion) {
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
					Msg.code(3088) + "Invalid baseline version '" + theBaselineVersion
							+ "'. Expected a product version (e.g. 8.4.0) or a full migration version (e.g. 8.4.0.20250515.2).");
		}

		MigrationVersion newestRelease = getNewestRelease();
		if (MigrationVersion.fromVersion(baselineRelease).compareTo(newestRelease) > 0) {
			throw new HapiMigrationException(Msg.code(3086) + "Baseline version '" + theBaselineVersion
					+ "' is newer than the newest release known to this migrator (" + newestRelease.getVersion()
					+ "). Specify the HAPI FHIR version that created or last migrated the existing schema.");
		}

		MigrationVersion baseline = MigrationVersion.fromVersion(baselineVersion);
		return t -> MigrationVersion.fromVersion(taskVersionToCompare.apply(t)).compareTo(baseline) <= 0;
	}

	/**
	 * @return the newest release of the migration tasks. For HAPI FHIR's tasks, whose releases are {@link VersionEnum}
	 * 	names, this is at least the newest version that this build knows ({@link VersionEnum#latestVersion()}), e.g.
	 * 	{@literal 9.2.0}, which can be later than the release of the newest migration. The DDL script of this build
	 * 	contains all of its migrations. Pre-release and patch builds can name a later version than their own. Task
	 * 	lists of other products have their own numbering, so only their releases count.
	 */
	private MigrationVersion getNewestRelease() {
		MigrationVersion retVal = null;
		boolean hapiFhirReleases = false;
		for (BaseTask next : myTaskList) {
			MigrationVersion release = MigrationVersion.fromVersion(getReleaseVersion(next));
			if (retVal == null || release.compareTo(retVal) > 0) {
				retVal = release;
			}
			hapiFhirReleases |= EnumUtils.isValidEnum(VersionEnum.class, next.getProductVersion());
		}
		if (retVal == null || hapiFhirReleases) {
			MigrationVersion latestVersion =
					MigrationVersion.fromVersion(VersionEnum.latestVersion().getVersionedDocsSlug());
			if (retVal == null || latestVersion.compareTo(retVal) > 0) {
				retVal = latestVersion;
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
		// The migrator's setting, since a task that is skipped after initializing the schema never gets it
		if (!isDryRun()) {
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
