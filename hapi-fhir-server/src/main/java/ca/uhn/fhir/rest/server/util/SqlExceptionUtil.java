/*
 * #%L
 * HAPI FHIR - Server Framework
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
package ca.uhn.fhir.rest.server.util;

import ca.uhn.fhir.i18n.Msg;
import jakarta.annotation.Nonnull;
import org.apache.commons.lang3.exception.ExceptionUtils;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The message of a database error usually contains the SQL statement and other details about the database.
 * This class helps to keep these details out of responses (CWE-209).
 *
 * @since 9.2.0
 */
public final class SqlExceptionUtil {

	private static final org.slf4j.Logger ourLog = org.slf4j.LoggerFactory.getLogger(SqlExceptionUtil.class);

	/**
	 * SQL standard state "query canceled", used e.g. by PostgreSQL and H2 when a statement timeout is hit
	 */
	private static final String SQL_STATE_QUERY_CANCELED = "57014";

	/**
	 * SQL standard state class "connection exception"
	 */
	private static final String SQL_STATE_CLASS_CONNECTION_EXCEPTION = "08";

	private static final Pattern MESSAGE_CODE = Pattern.compile("^(HAPI-\\d+):");

	private SqlExceptionUtil() {}

	/**
	 * Returns whether the given exception or one of its causes is a {@link SQLException}
	 */
	public static boolean isCausedBySqlException(@Nonnull Throwable theThrowable) {
		return ExceptionUtils.indexOfType(theThrowable, SQLException.class) != -1;
	}

	/**
	 * Returns the OperationOutcome issue code for the database error that caused the given exception:
	 * <ul>
	 *     <li><code>timeout</code> for a query timeout, i.e. a {@link SQLTimeoutException} or SQL state
	 *     <code>57014</code></li>
	 *     <li><code>transient</code> if the database is not available, i.e. a {@link SQLTransientConnectionException}
	 *     (e.g. no pooled connection became available in time), a {@link SQLNonTransientConnectionException} or an
	 *     SQL state of class <code>08</code></li>
	 *     <li><code>processing</code> for any other database error</li>
	 * </ul>
	 */
	@Nonnull
	public static String getIssueCode(@Nonnull Throwable theThrowable) {
		return DatabaseError.of(theThrowable).myIssueCode;
	}

	/**
	 * Logs the given exception together with a new tracking ID and returns a message for the client which
	 * contains the tracking ID and the HAPI error code of the exception, but no details of the database error.
	 *
	 * @param theLogMessage The message to log along with the tracking ID and the exception
	 * @param theThrowable  The exception caused by the database error
	 */
	@Nonnull
	public static String logAndCreateClientMessage(@Nonnull String theLogMessage, @Nonnull Throwable theThrowable) {
		String trackingId = UUID.randomUUID().toString();
		ourLog.error("{}, tracking ID: {}", theLogMessage, trackingId, theThrowable);

		StringBuilder b = new StringBuilder(Msg.code(2819));
		b.append(DatabaseError.of(theThrowable).myClientMessage);
		Matcher matcher = MESSAGE_CODE.matcher(String.valueOf(theThrowable.getMessage()));
		if (matcher.find()) {
			b.append(" (").append(matcher.group(1)).append(')');
		}
		b.append(". Details are not returned to the client, tracking ID: ").append(trackingId);
		return b.toString();
	}

	private enum DatabaseError {
		QUERY_TIMEOUT("The database query timed out", "timeout"),
		CONNECTION_FAILURE("The database is not available", "transient"),
		OTHER("A database error occurred", "processing");

		private final String myClientMessage;
		private final String myIssueCode;

		DatabaseError(String theClientMessage, String theIssueCode) {
			myClientMessage = theClientMessage;
			myIssueCode = theIssueCode;
		}

		static DatabaseError of(Throwable theThrowable) {
			List<SQLException> sqlExceptions = ExceptionUtils.getThrowableList(theThrowable).stream()
					.filter(SQLException.class::isInstance)
					.map(SQLException.class::cast)
					.toList();
			if (sqlExceptions.stream().anyMatch(DatabaseError::isQueryTimeout)) {
				return QUERY_TIMEOUT;
			}
			if (sqlExceptions.stream().anyMatch(DatabaseError::isConnectionFailure)) {
				return CONNECTION_FAILURE;
			}
			return OTHER;
		}

		private static boolean isQueryTimeout(SQLException theSqlException) {
			return theSqlException instanceof SQLTimeoutException
					|| SQL_STATE_QUERY_CANCELED.equals(theSqlException.getSQLState());
		}

		private static boolean isConnectionFailure(SQLException theSqlException) {
			String sqlState = theSqlException.getSQLState();
			return theSqlException instanceof SQLTransientConnectionException
					|| theSqlException instanceof SQLNonTransientConnectionException
					|| (sqlState != null && sqlState.startsWith(SQL_STATE_CLASS_CONNECTION_EXCEPTION));
		}
	}
}
