package ca.uhn.fhir.rest.server.interceptor;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.RequiredParam;
import ca.uhn.fhir.rest.annotation.Search;
import ca.uhn.fhir.rest.api.EncodingEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.ResponseDetails;
import ca.uhn.fhir.rest.param.StringParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ca.uhn.fhir.rest.server.util.SqlExceptionUtil;
import ca.uhn.fhir.test.utilities.HttpTestResponse;
import ca.uhn.fhir.test.utilities.server.RestfulServerExtension;
import ca.uhn.fhir.util.TestUtil;
import ca.uhn.test.util.LogbackTestExtension;
import ch.qos.logback.classic.Level;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.opentest4j.AssertionFailedError;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.List;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

public class ExceptionHandlingInterceptorTest {

	private static FhirContext ourCtx = FhirContext.forR4();
	private static final org.slf4j.Logger ourLog = org.slf4j.LoggerFactory.getLogger(ExceptionHandlingInterceptorTest.class);

	@RegisterExtension
	private static final RestfulServerExtension ourServer = new RestfulServerExtension(ourCtx)
		.withDefaultResponseEncoding(EncodingEnum.XML)
		.registerProvider(new DummyPatientResourceProvider());

	@RegisterExtension
	private final LogbackTestExtension myLogbackTestExtension = new LogbackTestExtension(SqlExceptionUtil.class);

	private ExceptionHandlingInterceptor myInterceptor;
	private static final String OPERATION_OUTCOME_DETAILS = "OperationOutcomeDetails";
	private static final String SQL_TEXT = "SELECT t1.RES_ID FROM HFJ_RESOURCE t1 WHERE (t1.RES_TYPE = ?)";
	private static Class<? extends Exception> ourExceptionType;
	private static boolean ourGenerateOperationOutcome;

	@BeforeEach
	public void beforeEach() {
		ourGenerateOperationOutcome = false;
		ourExceptionType=null;

		myInterceptor = new ExceptionHandlingInterceptor();
		myInterceptor.setReturnStackTracesForExceptionTypes(Throwable.class);
		ourServer.registerInterceptor(myInterceptor);
	}

	@AfterEach
	void afterEach() {
		// The server is kept alive between tests, so interceptors registered by one test must not leak into the next
		ourServer.unregisterAllInterceptors();
	}

	@Test
	public void testInternalError() {
		myInterceptor.setReturnStackTracesForExceptionTypes(Throwable.class);
		{
			OperationOutcome oo = ourServer.fhirRequest("/Patient?throwInternalError=aaa")
					.get()
					.assertStatus(500)
					.getBodyAsResource(OperationOutcome.class);
			assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("Exception Text");
			assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("InternalErrorException: Exception Text");
		}
	}

	@Test
	public void ExceptionHandlingInterceptor_HandlesFailure_WhenWriting() {

		//Given: We have an interceptor which causes a failure after the response output stream has been started.
		ProblemGeneratingInterceptor interceptor = new ProblemGeneratingInterceptor();
		ourServer.registerInterceptor(interceptor);

		//When: We make a request to the server, triggering this exception to be thrown on an otherwise successful request
		HttpTestResponse response = ourServer.fhirRequest("/Patient?succeed=true")
			.withHeader("Accept-encoding", "gzip")
			.get();
		ourServer.unregisterInterceptor(interceptor);

		//Then: This should still return an OperationOutcome, and not explode with an HTML IllegalState response.
		OperationOutcome oo = response
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);
		ourLog.debug(ourCtx.newXmlParser().encodeResourceToString(oo));
		assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("Simulated IOException");
	}

	@Test
	public void ExceptionHandlingInterceptor_ReturnsHttpResponseCode_WhenExceptionThrown() {

		//Given: We have an interceptor which throws an Exception
		ProblemGeneratingInterceptor problemInterceptor = new ProblemGeneratingInterceptor();
		ourServer.registerInterceptor(problemInterceptor);

		AlterHttpResponseCodeInterceptorToValid404Value alterHttpResponseCodeInterceptorToValid404Value =
			 new AlterHttpResponseCodeInterceptorToValid404Value();
		//When: We make a request to the server, triggering this exception to be thrown on an otherwise successful request
		HttpTestResponse response = ourServer.fhirRequest("/Patient?succeed=true")
			.withHeader("Accept-encoding", "gzip")
			.get();

		//Then: This should still return an OperationOutcome, and not explode with an HTML IllegalState response.
		OperationOutcome oo = response
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);
		ourLog.debug(ourCtx.newXmlParser().encodeResourceToString(oo));
		assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("Simulated IOException");

		//When: We add an Interceptor which will return an alternate Http Response Code, it gets returned to the caller
		ourServer.registerInterceptor(alterHttpResponseCodeInterceptorToValid404Value);
		response = ourServer.fhirRequest("/Patient?succeed=true").withHeader("Accept-encoding", "gzip").get();
		ourServer.unregisterInterceptor(alterHttpResponseCodeInterceptorToValid404Value);

		//Then: This should still return an OperationOutcome, and not explode with an HTML IllegalState response.
		oo = response
				.assertStatus(404)
				.getBodyAsResource(OperationOutcome.class);
		ourLog.debug(ourCtx.newXmlParser().encodeResourceToString(oo));
		assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("Simulated IOException");

	}

	@Test
	public void testInternalErrorFormatted() {
		{
			OperationOutcome oo = ourServer.fhirRequest("/Patient?throwInternalError=aaa&_format=true")
					.get()
					.assertStatus(500)
					.getBodyAsResource(OperationOutcome.class);
			assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("Exception Text");
			assertThat(oo.getIssueFirstRep().getDiagnosticsElement().getValue()).contains("InternalErrorException: Exception Text");
		}
	}



	@Test
	void testSqlExceptionDetailsAreNotReturned() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssue()).hasSize(1);
		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: A database error occurred (HAPI-1262). Details are not returned to the client, tracking ID: ");
		assertThat(diagnostics).doesNotContain("SELECT", "HFJ_RESOURCE", "relation");
		assertThat(oo.getIssueFirstRep().getCode().toCode()).isEqualTo("processing");
	}

	@Test
	void testSqlExceptionDetailsAreNotReturnedForUnwrappedException() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwUnwrappedSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: A database error occurred");
		assertThat(diagnostics).doesNotContain("SELECT", "HFJ_RESOURCE", "relation");
	}

	@Test
	void testSqlExceptionDetailsAreNotReturnedByDefaultExceptionHandler() {
		ourServer.unregisterInterceptor(myInterceptor);

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: A database error occurred (HAPI-1262).");
		assertThat(diagnostics).doesNotContain("SELECT", "HFJ_RESOURCE", "relation");
	}

	@Test
	void testSqlExceptionDetailsAreNotReturnedForServerErrorWithAdditionalMessages() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwServerErrorWithAdditionalMessages=aaa")
				.get()
				.assertStatus(503)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssue()).hasSize(1);
		assertThat(oo.getIssueFirstRep().getDiagnostics()).startsWith("HAPI-2819: A database error occurred.");
		assertThat(oo.getIssueFirstRep().getDiagnostics()).doesNotContain("SELECT", "HFJ_RESOURCE");
	}

	@Test
	void testSqlExceptionTrackingIdIsLoggedWithException() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		String trackingId = diagnostics.substring(diagnostics.indexOf("tracking ID: ") + "tracking ID: ".length());
		assertThat(myLogbackTestExtension.getLogEvents(e -> e.getFormattedMessage().contains(trackingId)))
				.singleElement()
				.satisfies(e -> {
					assertThat(e.getLevel()).isEqualTo(Level.ERROR);
					assertThat(e.getThrowableProxy().getMessage()).contains(SQL_TEXT);
				});
	}

	@Test
	void testSqlStatementTimeoutIsReportedAsTimeout() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlStatementTimeout=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: The database query timed out (HAPI-1262). Details are not returned to the client, tracking ID: ");
		assertThat(diagnostics).doesNotContain("SELECT", "HFJ_RESOURCE", "canceling statement");
		assertThat(oo.getIssueFirstRep().getCode().toCode()).isEqualTo("timeout");
	}

	@Test
	void testSqlTimeoutExceptionIsReportedAsTimeout() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlTimeoutException=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssueFirstRep().getDiagnostics()).startsWith("HAPI-2819: The database query timed out. Details are not returned");
		assertThat(oo.getIssueFirstRep().getCode().toCode()).isEqualTo("timeout");
	}

	@Test
	void testDatabaseConnectionFailureIsReportedAsTransient() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlConnectionPoolTimeout=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: The database is not available");
		assertThat(diagnostics).doesNotContain("HikariPool");
		assertThat(oo.getIssueFirstRep().getCode().toCode()).isEqualTo("transient");
	}

	@Test
	void testDatabaseConnectionSqlStateIsReportedAsTransient() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlConnectionRefused=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		String diagnostics = oo.getIssueFirstRep().getDiagnostics();
		assertThat(diagnostics).startsWith("HAPI-2819: The database is not available (HAPI-1262).");
		assertThat(diagnostics).doesNotContain("5432");
		assertThat(oo.getIssueFirstRep().getCode().toCode()).isEqualTo("transient");
	}

	@Test
	void testSqlExceptionDetailsAreReturnedWhenSuppressionIsDisabled() {
		myInterceptor.setReturnStackTracesForExceptionTypes();
		myInterceptor.setSuppressSqlExceptionDetails(false);

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssueFirstRep().getDiagnostics()).contains(SQL_TEXT);
	}

	@Test
	void testSqlExceptionDetailsAreReturnedWhenStackTracesAreRequested() {
		// The interceptor returns stack traces for Throwable, see beforeEach()

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlError=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssueFirstRep().getDiagnostics()).contains(SQL_TEXT);
	}

	@Test
	void testExceptionWithOperationOutcomeIsNotChanged() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwSqlErrorWithOperationOutcome=aaa")
				.get()
				.assertStatus(500)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssueFirstRep().getDiagnostics()).isEqualTo(OPERATION_OUTCOME_DETAILS);
	}

	@Test
	void testClientErrorWithSqlCauseIsNotChanged() {
		myInterceptor.setReturnStackTracesForExceptionTypes();

		OperationOutcome oo = ourServer.fhirRequest("/Patient?throwInvalidRequestWithSqlCause=aaa")
				.get()
				.assertStatus(400)
				.getBodyAsResource(OperationOutcome.class);

		assertThat(oo.getIssueFirstRep().getDiagnostics()).isEqualTo("Invalid request text");
	}

	/**
	 * Stand-in for Hibernate's JDBCException, whose message contains the SQL statement
	 */
	private static RuntimeException newJdbcException(String theDatabaseMessage, String theSqlState) {
		SQLException cause = new SQLException(theDatabaseMessage, theSqlState);
		return new RuntimeException("JDBC exception executing SQL [" + SQL_TEXT + "] [" + theDatabaseMessage + "]", cause);
	}

	@AfterAll
	public static void afterClassClearContext() throws Exception {
		TestUtil.randomizeLocaleAndTimezone();
	}

	public static class ProblemGeneratingInterceptor {
		@Hook(Pointcut.SERVER_OUTGOING_WRITER_CREATED)
		public void intercept(RequestDetails theRequestDetails) throws IOException {
			if (theRequestDetails.getUserData().get("writer_exception") == null) {
				theRequestDetails.getUserData().put("writer_exception", "called");
				throw new IOException("Simulated IOException");
			}
		}
	}

	public static class AlterHttpResponseCodeInterceptorToValid404Value {
		@Hook(Pointcut.SERVER_OUTGOING_FAILURE_OPERATIONOUTCOME)
		public void intercept(RequestDetails theRequestDetails, ResponseDetails theOutgoingFailureResponse) {
			theOutgoingFailureResponse.setResponseCode(HttpStatus.NOT_FOUND.value());
		}
	}

	/**
	 * Created by dsotnikov on 2/25/2014.
	 */
	public static class DummyPatientResourceProvider implements IResourceProvider {

		@Override
		public Class<Patient> getResourceType() {
			return Patient.class;
		}

		@Read
		public Patient read(@IdParam IdType theId) {
			OperationOutcome oo = null;
			if (ourGenerateOperationOutcome) {
				oo = new OperationOutcome();
				oo.addIssue().setDiagnostics(OPERATION_OUTCOME_DETAILS);
			}
			
			if (ourExceptionType == ResourceNotFoundException.class) {
				throw new ResourceNotFoundException(theId, oo);
			}else {
				throw new AssertionFailedError("Unknown exception type: " + ourExceptionType);
			}
			
		}

		@Search
		public List<Patient> throwInternalError(@RequiredParam(name = "throwInternalError") StringParam theParam) {
			throw new InternalErrorException("Exception Text");
		}

		@Search()
		public List<Patient> throwUnprocessableEntity(@RequiredParam(name = "throwUnprocessableEntity") StringParam theParam) {
			throw new UnprocessableEntityException("Exception Text");
		}

		@Search
		public List<Patient> throwUnprocessableEntityWithMultipleMessages(@RequiredParam(name = "throwUnprocessableEntityWithMultipleMessages") StringParam theParam) {
			throw new UnprocessableEntityException("message1", "message2", "message3");
		}
		@Search
		public List<Patient> throwSqlError(@RequiredParam(name = "throwSqlError") StringParam theParam) {
			RuntimeException jdbcException = newJdbcException("ERROR: relation \"hfj_resource\" does not exist", "42P01");
			// Same wrapping as the JPA server's SearchQueryExecutor
			throw new InternalErrorException("HAPI-1262: " + jdbcException, jdbcException);
		}

		@Search
		public List<Patient> throwUnwrappedSqlError(@RequiredParam(name = "throwUnwrappedSqlError") StringParam theParam) {
			throw newJdbcException("ERROR: relation \"hfj_resource\" does not exist", "42P01");
		}

		@Search
		public List<Patient> throwSqlStatementTimeout(@RequiredParam(name = "throwSqlStatementTimeout") StringParam theParam) {
			RuntimeException jdbcException = newJdbcException("ERROR: canceling statement due to statement timeout", "57014");
			throw new InternalErrorException("HAPI-1262: " + jdbcException, jdbcException);
		}

		@Search
		public List<Patient> throwSqlConnectionPoolTimeout(@RequiredParam(name = "throwSqlConnectionPoolTimeout") StringParam theParam) {
			// Thrown by HikariCP when no connection becomes available in time
			SQLTransientConnectionException cause = new SQLTransientConnectionException(
					"HikariPool-1 - Connection is not available, request timed out after 60000ms.");
			throw new RuntimeException("Unable to acquire JDBC Connection [" + cause.getMessage() + "]", cause);
		}

		@Search
		public List<Patient> throwSqlConnectionRefused(@RequiredParam(name = "throwSqlConnectionRefused") StringParam theParam) {
			RuntimeException jdbcException = newJdbcException("Connection to localhost:5432 refused", "08001");
			throw new InternalErrorException("HAPI-1262: " + jdbcException, jdbcException);
		}

		@Search
		public List<Patient> throwSqlTimeoutException(@RequiredParam(name = "throwSqlTimeoutException") StringParam theParam) {
			throw new InternalErrorException("Query failed: " + SQL_TEXT, new SQLTimeoutException("Query timed out"));
		}

		@Search
		public List<Patient> throwInvalidRequestWithSqlCause(@RequiredParam(name = "throwInvalidRequestWithSqlCause") StringParam theParam) {
			throw new InvalidRequestException("Invalid request text", newJdbcException("ERROR: invalid input syntax", "22P02"));
		}

		@Search
		public List<Patient> throwServerErrorWithAdditionalMessages(@RequiredParam(name = "throwServerErrorWithAdditionalMessages") StringParam theParam) {
			BaseServerResponseException exception = new BaseServerResponseException(503, "message1 " + SQL_TEXT, "message2 " + SQL_TEXT) {};
			exception.initCause(new SQLException("ERROR: relation \"hfj_resource\" does not exist", "42P01"));
			throw exception;
		}

		@Search
		public List<Patient> throwSqlErrorWithOperationOutcome(@RequiredParam(name = "throwSqlErrorWithOperationOutcome") StringParam theParam) {
			OperationOutcome oo = new OperationOutcome();
			oo.addIssue().setDiagnostics(OPERATION_OUTCOME_DETAILS);
			InternalErrorException exception = new InternalErrorException("HAPI-1262: " + SQL_TEXT, oo);
			exception.initCause(new SQLException("ERROR: relation \"hfj_resource\" does not exist", "42P01"));
			throw exception;
		}

		@Search
		public List<Patient> succeed(@RequiredParam(name = "succeed") StringParam theParam) {
			Patient p = new Patient();
			p.setId("Patient/123");
			return List.of(p);
		}
	}


}
