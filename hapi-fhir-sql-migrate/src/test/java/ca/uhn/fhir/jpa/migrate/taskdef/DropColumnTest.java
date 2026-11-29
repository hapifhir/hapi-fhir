package ca.uhn.fhir.jpa.migrate.taskdef;

import ca.uhn.fhir.jpa.migrate.JdbcUtils;
import ca.uhn.fhir.jpa.migrate.tasks.api.BaseMigrationTasks;
import ca.uhn.fhir.jpa.migrate.tasks.api.Builder;
import ca.uhn.fhir.util.VersionEnum;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.SQLException;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

public class DropColumnTest extends BaseTest {

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	public void testDropColumn(Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);

		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255))");

		DropColumnTask task = new DropColumnTask("1", "1");
		task.setTableName("SOMETABLE");
		task.setColumnName("TEXTCOL");
		getMigrator().addTask(task);

		getMigrator().migrate();

		assertThat(JdbcUtils.getColumnNames(getConnectionProperties(), "SOMETABLE")).containsExactlyInAnyOrder("PID");

		// Do it again to make sure there is no error
		getMigrator().migrate();
		getMigrator().migrate();

	}

	/**
	 * With onlyIfColumnTypeIsNot, a column that already has the given type is kept, and one with another type or length
	 * is dropped
	 */
	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	public void testDropColumn_onlyIfColumnTypeIsNot(Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);
		executeSql("create table SOMETABLE (PID bigint not null, TEXTCOL varchar(255), LONGCOL bigint, SHORTCOL varchar(100))");

		BaseMigrationTasks<VersionEnum> tasks = new BaseMigrationTasks<>();
		Builder.BuilderWithTableName table = tasks.forVersion(VersionEnum.V4_0_0).onTable("SOMETABLE");
		table.dropColumn("20240101.1", "TEXTCOL")
			.onlyIfColumnTypeIsNot(ColumnTypeEnum.STRING, 255L, "already a varchar(255)");
		table.dropColumn("20240101.2", "LONGCOL")
			.onlyIfColumnTypeIsNot(ColumnTypeEnum.DATE_TIMESTAMP, null, "already a timestamp");
		table.dropColumn("20240101.3", "SHORTCOL")
			.onlyIfColumnTypeIsNot(ColumnTypeEnum.STRING, 255L, "already a varchar(255)");
		getMigrator().addTasks(tasks.getTaskList(VersionEnum.V0_1, VersionEnum.V4_0_0));
		getMigrator().migrate();

		assertThat(JdbcUtils.getColumnNames(getConnectionProperties(), "SOMETABLE")).containsExactlyInAnyOrder("PID", "TEXTCOL");
	}

	@ParameterizedTest(name = "{index}: {0}")
	@MethodSource("data")
	public void testDropForeignKeyColumn(Supplier<TestDatabaseDetails> theTestDatabaseDetails) throws SQLException {
		before(theTestDatabaseDetails);

		executeSql("create table PARENT (PID bigint not null, TEXTCOL varchar(255), primary key (PID))");
		executeSql("create table SIBLING (PID bigint not null, TEXTCOL varchar(255), primary key (PID))");
		executeSql("create table CHILD (PID bigint not null, PARENTREF bigint, SIBLINGREF bigint)");
		executeSql("alter table CHILD add constraint FK_MOM foreign key (PARENTREF) references PARENT(PID)");
		executeSql("alter table CHILD add constraint FK_BROTHER foreign key (SIBLINGREF) references SIBLING(PID)");

		assertThat(JdbcUtils.getForeignKeys(getConnectionProperties(), "PARENT", "CHILD")).hasSize(1);
		assertThat(JdbcUtils.getForeignKeys(getConnectionProperties(), "SIBLING", "CHILD")).hasSize(1);

		assertThat(JdbcUtils.getForeignKeysForColumn(getConnectionProperties(), "PARENTREF", "CHILD")).containsExactlyInAnyOrder("FK_MOM");
		assertThat(JdbcUtils.getForeignKeysForColumn(getConnectionProperties(), "SIBLINGREF", "CHILD")).containsExactlyInAnyOrder("FK_BROTHER");

		DropColumnTask task = new DropColumnTask("1", "1");
		task.setTableName("CHILD");
		task.setColumnName("PARENTREF");
		getMigrator().addTask(task);

		getMigrator().migrate();

		assertThat(JdbcUtils.getColumnNames(getConnectionProperties(), "CHILD")).containsExactlyInAnyOrder("PID", "SIBLINGREF");

		assertThat(JdbcUtils.getForeignKeys(getConnectionProperties(), "PARENT", "CHILD")).hasSize(0);
		assertThat(JdbcUtils.getForeignKeys(getConnectionProperties(), "SIBLING", "CHILD")).hasSize(1);

		assertThat(JdbcUtils.getForeignKeysForColumn(getConnectionProperties(), "PARENTREF", "CHILD")).hasSize(0);
		assertThat(JdbcUtils.getForeignKeysForColumn(getConnectionProperties(), "SIBLINGREF", "CHILD")).containsExactlyInAnyOrder("FK_BROTHER");

		// Do it again to make sure there is no error
		getMigrator().migrate();
		getMigrator().migrate();

	}

}
