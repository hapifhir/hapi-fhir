# HAPI FHIR JPA Upgrade Guide

HAPI FHIR JPA is a constantly evolving product, with new features being added to each new version of the library. As a result, it is generally necessary to execute a database migration as a part of an upgrade to HAPI FHIR.

When upgrading the JPA server from one version of HAPI FHIR to a newer version, often there will be changes to the database schema. The **Migrate Database** command can be used to perform a migration from one version to the next.

Note that this feature was added in HAPI FHIR 3.5.0. It is not able to migrate from versions prior to HAPI FHIR 3.4.0. **Please make a backup of your database before running this command!**

The following example shows how to use the migrator utility to migrate to the latest version.

```bash
./hapi-fhir-cli migrate-database -d H2_EMBEDDED -u "jdbc:h2:directory:target/jpaserver_h2_files;create=true" -n "" -p ""
```

You may use the following command to get detailed help on the options:

```bash
./hapi-fhir-cli help migrate-database
```

Note the arguments:

* `-d [dialect]` &ndash; This indicates the database dialect to use. See the detailed help for a list of options.
* `--enable-heavyweight-migrations` &ndash; If this flag is set, additional migration tasks will be executed that are considered unnecessary to execute on a database with a significant amount of data loaded. This option is not generally necessary.

## Migrating an Existing Schema Without Migration History

The migrator records every migration it applies in the migration table (`FLY_HFJ_MIGRATION`). If a HAPI FHIR schema already exists but this table does not record how the schema was created, because it is empty or only contains other entries, the migrator cannot tell which migrations the schema already contains, so it fails with error HAPI-2957 before running any migration. This is the case, for example, when a HAPI FHIR server created the schema with `hibernate.hbm2ddl.auto` (as the JPA server starter does by default), or when the DDL script was run by hand.

To migrate such a schema, run the migration once with `--baseline-version`, set to the HAPI FHIR release that created the schema. For example, for a schema that a HAPI FHIR 8.4.0 server created:

```bash
./hapi-fhir-cli migrate-database --baseline-version 8.4.0 -d POSTGRES_9_4 -u "jdbc:postgresql://localhost:5432/hapi" -n "hapi" -p "..."
```

The schema is then migrated like a fresh installation of that release: the migrations up to and including that release are recorded as applied, and the later ones run. Entries that the migration table already contains are left as they are, except entries that a dry run of HAPI FHIR 8.4.0 to 9.0.x recorded without executing the migrations, which are replaced, and when repairing a database (see below).

Which release to specify:

* For a schema created with `hibernate.hbm2ddl.auto`, the version of the first HAPI FHIR server that ran against the database, also if later servers extended the schema with `hibernate.hbm2ddl.auto=update`. Hibernate adds new tables and columns, but does not apply the other changes of the migrations, such as dropped constraints or changed column types; with the first version as baseline, these migrations run.
* For a schema created from a DDL script, the release of that script.
* If the migrator had migrated the schema before and only the migration table was lost, specify the release up to which it was migrated. The migrations that complement the DDL script run again and bring the schema to the state of a fresh installation. On MS SQL Server, for example, this rebuilds the index `IDX_FORCEDID_TYPE_FID` on the legacy table `HFJ_FORCED_ID`.
* If you don't know the release, both directions have a risk. With a release that is too new, changes are left out. With a release that is too old, migrations run whose changes the schema already contains; most of them detect this, but a few rewrite data (see below).

Some migrations are not recorded as applied up front:

* Migrations that complement the DDL script, i.e. those that also run when the migrator creates a new schema, run and are then recorded, as after a fresh installation.
* Heavyweight migrations stay pending, as after any other migration. They only run with `--enable-heavyweight-migrations`.
* Migrations that were added to a release after it had been released run, as a schema of that release may lack them. They check whether the schema already contains their change. A heavyweight one stays pending, as above.

All migrations after the baseline version run, also on data that newer servers wrote. The migrations of three releases change such data, which a regular upgrade across these releases doesn't: 6.6.0 drops and re-adds the column `HFJ_REVINFO.REVTSTMP`, so the timestamps of the revisions recorded in `HFJ_REVINFO` are lost, 6.8.0 does the same with `WARNING_MSG` of the batch job tables, and 7.4.0 sets `HFJ_RES_SEARCH_URL.PARTITION_ID` to -1 for all rows, which is wrong for rows written with `PartitionSettings#setConditionalCreateDuplicateIdentifiersEnabled(true)`. Back up the database before migrating with `--baseline-version`, and check the migration log.

The baseline is only needed once. As soon as a migration run has recorded it, also if a later migration of that run failed, a migration with `--baseline-version` fails, so remove the option. Do not use `--baseline-version` for an empty database: if no existing schema is found, the migration fails.

If the migration table records that the schema initialization failed in an earlier migration run, the schema may be incomplete, so the migration fails with error HAPI-3089. Check the schema, e.g. against the DDL script of the HAPI FHIR version that ran that migration. Once it is complete, run the migration once with `--baseline-version` as described above.

A server that migrates its schema at startup through `SchemaMigrator` can set the baseline version with `SchemaMigrator#setBaselineVersion`, and has to remove it as soon as a start has recorded the baseline. In a cluster, set it for one node only, and start that node alone first, or run the CLI once before starting the servers: a node without the baseline version that migrates first fails with HAPI-2957. If the schema is always created from the DDL script of the current release before the server starts, `SchemaMigrator#setExistingSchemaFromCurrentDdl(true)` keeps the behaviour of earlier releases instead: all migrations are recorded as applied without being executed, except those that complement the DDL script, which run, and heavyweight migrations, which stay pending. This setting can stay in place.

### Repairing a Database Migrated by HAPI FHIR 8.4.0 to 9.0.x

HAPI FHIR 8.4.0 up to 9.0.x recorded all migrations as applied without executing them if the schema already existed when the migrator first ran against the database. That is only correct if the schema was created from the DDL script of the version that ran this migration. If it was created otherwise, e.g. by `hibernate.hbm2ddl.auto`, migrations are missing, which can cause SQL errors at runtime (e.g. a missing column `BT2_WORK_CHUNK.LAST_HEARTBEAT`).

The migrator detects such a migration run in the history: the schema initialization did nothing, the regular migrations of that run took no time and have no result, and the migrations that complement the DDL script, which such a run executed, have a result. Entries that a dry run recorded the same way right before that run belong to it. The migrator then logs a warning. To repair the database, run the migration once with `--baseline-version`, set to the release that created the schema, as described above. In one transaction, the migrator replaces the entries of that run, and of all later runs, with the baseline. Then all migrations after the baseline version run in version order, as for a schema without migration history, so the missing ones are executed. Migrations that later runs had already executed run again, so they can't be undone by older ones that run now; most of them detect that their change already exists.

If the schema was created from the DDL script of the version that ran the migration, the migration history is correct and the warning can be ignored. A server that migrates at startup can hide it with `SchemaMigrator#setExistingSchemaFromCurrentDdl(true)`.

<a id="database-partition-mode"></a>

# Database Partition Mode

If you are using [Database Partition Mode](../server_jpa_partitioning/db_partition_mode.md), add the flag `--flags database-partition-mode` to your command.

With this flag added to the command line, the migrator will initialize an empty database with a schema suitable for Database Partition Mode, and will appropriately migrate an existing schema that was initialized with Database Partition Mode. This flag should not be used when migrating an existing schema that was not initially created in Database Partition Mode. It can not be used to convert an existing schema into one that is suitable for this new mode.    

For example:

```bash
./hapi-fhir-cli migrate-database --flags database-partition-mode -d POSTGRES_9_4 -u "[url]" -n "[username]" -p "[password]"
```

# Oracle Support

Note that the Oracle JDBC drivers are not distributed in the Maven Central repository, so they are not included in HAPI FHIR. In order to use this command with an Oracle database, you will need to invoke the CLI as follows:

```bash
./hapi-fhir-cli migrate-database -d ORACLE_12C -u "[url]" -n "[username]" -p "[password]"
```

# Oracle and Sql Server Locking Note

Some versions of Oracle and Sql Server (e.g. Oracle Standard or Sql Server Standard) do NOT support adding or removing an index without locking the underlying table.
If you run migrations while these systems are running,
they will have unavoidable long pauses in activity during these changes.

## Migrating 3.4.0 to 3.5.0+

As of HAPI FHIR 3.5.0 a new mechanism for creating the JPA index tables (HFJ_SPIDX_xxx) has been implemented. This new mechanism uses hashes in place of large multi-column indexes. This improves both lookup times as well as required storage space. This change also paves the way for future ability to provide efficient multi-tenant searches (which is not yet implemented but is planned as an incremental improvement).

This change is not a lightweight change however, as it requires a rebuild of the index tables in order to generate the hashes. This can take a long time on databases that already have a large amount of data.

As a result, in HAPI FHIR JPA 3.6.0, an efficient way of upgrading existing databases was added. Under this new scheme, columns for the hashes are added but values are not calculated initially, database indexes are not modified on the HFJ_SPIDX_xxx tables, and the previous columns are still used for searching as was the case in HAPI FHIR JPA 3.4.0.

In order to perform a migration using this functionality, the following steps should be followed:

* Stop your running HAPI FHIR JPA instance (and remember to make a backup of your database before proceeding with any changes!)
* Modify your `JpaStorageSettings` to specify that hash-based searches should not be used, using the following setting: `myStorageSettings.setDisableHashBasedSearches(true);`
* Make sure that you have your JPA settings configured to not automatically create database indexes and columns using the following setting in your JPA Properties: `extraProperties.put("hibernate.hbm2ddl.auto", "none");`
* Run the database migrator command, including the entry `-x no-migrate-350-hashes` on the command line. For example:

```
./hapi-fhir-cli migrate-database -d H2_EMBEDDED -u "jdbc:h2:directory:target/jpaserver_h2_files;create=true" -n "" -p "" -x no-migrate-350-hashes
```

* Rebuild and start your HAPI FHIR JPA server. At this point you should have a working HAPI FHIR JPA 3.6.0 server that is is still using HAPI FHIR 3.4.0 search indexes. Search hashes will be generated for any newly created or updated data but existing data will have null hashes.
* With the system running, request a complete reindex of the data in the database using
an HTTP request such as the following: `POST /$mark-all-resources-for-reindexing`. Note that this is a custom operation built into the HAPI FHIR JPA server. It should be secured in a real deployment, so Authentication is likely required for this call.
* You can track the reindexing process by watching your server logs, but also by using the following SQL executed directly against your database:

```sql
SELECT * FROM HFJ_RES_REINDEX_JOB
```

* When this query no longer returns any rows, the reindexing process is complete.
* At this time, HAPI FHIR should be stopped once again in order to convert it to using the hash based indexes.
* Modify your `JpaStorageSettings` to specify that hash-based searches are used, using the following setting (this is the default setting, so it could also simply be omitted): `myStorageSettings.setDisableHashBasedSearches(false);`
* Execute the migrator tool again, this time omitting the flag option, e.g.

```bash
./hapi-fhir-cli migrate-database -d H2_EMBEDDED -u "jdbc:h2:directory:target/jpaserver_h2_files;create=true" -n "" -p ""
```
* Rebuild, and start HAPI FHIR JPA again.

# Database Migration

As of version 4.2.0, HAPI FHIR JPA now uses Flyway for schema migrations.  The "from" and "to" parameters are no longer used.  Flyway maintains a list of completed migrations in a table called `FLY_HFJ_MIGRATION`.  When you run the migration command, flyway scans the list of completed migrations in this table and compares them to the list of known migrations, and runs only the new ones.

As of version 6.2.0, HAPI FHIR JPA no longer relies on Flyway for schema migrations.  HAPI FHIR still maintains a list of completed migrations in a table called `FLY_HFJ_MIGRATION`.  When you run the migration command, HAPI FHIR scans the list of completed migrations in this table and compares them to the list of known migrations and executes only the new ones.
