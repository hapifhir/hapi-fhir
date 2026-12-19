package ca.uhn.fhir.rest.server;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.DeleteCascadeModeEnum;
import ca.uhn.fhir.rest.api.EncodingEnum;
import ca.uhn.fhir.rest.api.PreferHandlingEnum;
import ca.uhn.fhir.rest.api.PreferHeader;
import ca.uhn.fhir.rest.api.PreferReturnEnum;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import org.apache.commons.lang3.StringUtils;
import org.hl7.fhir.instance.model.api.IBaseBinary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static ca.uhn.fhir.rest.api.RequestTypeEnum.GET;
import static ca.uhn.fhir.rest.api.RequestTypeEnum.POST;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class RestfulServerUtilsTest {

	@Mock
	private RequestDetails myRequestDetails;

	@Mock
	private RestfulServerUtils.ResponseEncoding myResponseEncoding;

	@Mock
	private IBaseBinary myBinary;

	@Mock
	private FhirContext myFhirContext;

	@Mock
	private IRestfulServerDefaults myServerDefaults;

	@ParameterizedTest
	@CsvSource({
		"JSON, false, true",
		"XML,  false, true",
		"RDF,  false, false",
		"RDF,  true,  true",
	})
	void testIsEncodingSupported(EncodingEnum theEncoding, boolean theRdfSupported, boolean theExpected) {
		if (theEncoding == EncodingEnum.RDF) {
			when(myFhirContext.isFormatRdfSupported()).thenReturn(theRdfSupported);
		}

		assertThat(RestfulServerUtils.isEncodingSupported(myFhirContext, theEncoding)).isEqualTo(theExpected);
	}

	@ParameterizedTest
	@CsvSource({
		"XML, false, XML",
		"RDF, false, JSON",
		"RDF, true,  RDF",
	})
	void testDetermineDefaultResponseEncoding(EncodingEnum theDefault, boolean theRdfSupported, EncodingEnum theExpected) {
		when(myServerDefaults.getDefaultResponseEncoding()).thenReturn(theDefault);
		when(myServerDefaults.getFhirContext()).thenReturn(myFhirContext);
		if (theDefault == EncodingEnum.RDF) {
			when(myFhirContext.isFormatRdfSupported()).thenReturn(theRdfSupported);
		}

		assertThat(RestfulServerUtils.determineDefaultResponseEncoding(myServerDefaults)).isEqualTo(theExpected);
	}

	@Test
	public void testParsePreferReturn() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "return=representation");
		assertEquals(PreferReturnEnum.REPRESENTATION, header.getReturn());
		assertFalse(header.getRespondAsync());
	}

	@Test
	public void testParsePreferReturnAndAsync() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "return=OperationOutcome; respond-async");
		assertEquals(PreferReturnEnum.OPERATION_OUTCOME, header.getReturn());
		assertTrue(header.getRespondAsync());
	}

	@Test
	public void testParsePreferAsync() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "respond-async");
		assertNull(header.getReturn());
		assertTrue(header.getRespondAsync());
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
		wait=5                     | 5
		wait=120                   | 120
		wait="30"                  | 30
		respond-async; wait=30     | 30
		return=minimal, wait = 7   | 7
		wait=0                     | 0
		wait=abc                   | abc
		wait=-1                    | -1
		wait=                      | NULL
		return=minimal             | NULL
		""")
	void testParsePreferWait(String theHeader, String theExpectedWait) {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, theHeader);
		assertThat(header.getWait()).isEqualTo(theExpectedWait);
	}

	@Test
	void testParsePreferReturnQuoted() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "return=\"minimal\"");
		assertThat(header.getReturn()).isEqualTo(PreferReturnEnum.MINIMAL);
	}

	@Test
	void testParsePreferReturnWithSingleCharacterValueIsIgnored() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "return=x");
		assertThat(header.getReturn()).isNull();
	}

	/**
	 * DELETE is deliberately excluded from {@code ourOperationsWhichAllowPreferHeader}, which is why a DELETE
	 * response body is never suppressed by a client-supplied {@code Prefer: return=minimal}. If DELETE is ever
	 * added here, the read-authorization design in {@code AuthorizationInterceptor} (which relies on DELETE
	 * never carrying a Prefer-suppressible resource body) needs to be revisited.
	 */
	@Test
	public void respectPreferHeader_forDelete_returnsFalse() {
		assertFalse(RestfulServerUtils.respectPreferHeader(RestOperationTypeEnum.DELETE));
	}

	@Test
	public void testParseHandlingLenient() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "handling=lenient");
		assertNull(header.getReturn());
		assertFalse(header.getRespondAsync());
		assertEquals(PreferHandlingEnum.LENIENT, header.getHanding());
	}

	@Test
	public void testParseHandlingLenientAndReturnRepresentation_CommaSeparated() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "handling=lenient, return=representation");
		assertEquals(PreferReturnEnum.REPRESENTATION, header.getReturn());
		assertFalse(header.getRespondAsync());
		assertEquals(PreferHandlingEnum.LENIENT, header.getHanding());
	}

	@Test
	public void testParseHandlingLenientAndReturnRepresentation_SemicolonSeparated() {
		PreferHeader header = RestfulServerUtils.parsePreferHeader(null, "handling=lenient; return=representation");
		assertEquals(PreferReturnEnum.REPRESENTATION, header.getReturn());
		assertFalse(header.getRespondAsync());
		assertEquals(PreferHandlingEnum.LENIENT, header.getHanding());
	}

	@ParameterizedTest
	@CsvSource({
		"         ,     ,                       , NONE    ,",
		"foo      ,     ,                       , NONE  ,  ",
		"delete   ,     ,                       , DELETE  ,",
		"delete   , 10  ,                       , DELETE  , 10",
		"delete   , abc ,                       , DELETE  , -1", // -1 means exception
		"         ,     , delete                , DELETE  ,",
		"         ,     , delete;               , DELETE  ,",
		"         ,     , delete; max-rounds=   , DELETE  , ",
		"         ,     , delete; max-rounds    , DELETE  , ",
		"         ,     , delete; max-rounds=10 , DELETE  , 10",
		"         ,     , delete; max-rounds=10 , DELETE  , 10",
	})
	public void testParseCascade(String theCascadeParam, String theCascadeMaxRoundsParam, String theCascadeHeader, DeleteCascadeModeEnum theExpectedMode, Integer theExpectedMaxRounds) {
		HashMap<String, String[]> params = new HashMap<>();
		when(myRequestDetails.getParameters()).thenReturn(params);

		if (isNotBlank(theCascadeParam)) {
			params.put(Constants.PARAMETER_CASCADE_DELETE, new String[]{theCascadeParam.trim()});
		}
		if (isNotBlank(theCascadeMaxRoundsParam)) {
			params.put(Constants.PARAMETER_CASCADE_DELETE_MAX_ROUNDS, new String[]{theCascadeMaxRoundsParam.trim()});
		}

		if (isNotBlank(theCascadeHeader)) {
			when(myRequestDetails.getHeader(Constants.HEADER_CASCADE)).thenReturn(theCascadeHeader);
		}

		if (theExpectedMaxRounds != null && theExpectedMaxRounds == -1) {
			try {
				RestfulServerUtils.extractDeleteCascadeParameter(myRequestDetails);
				fail();			} catch (InvalidRequestException e) {
				// good
			}
		} else {
			RestfulServerUtils.DeleteCascadeDetails outcome = RestfulServerUtils.extractDeleteCascadeParameter(myRequestDetails);
			assertEquals(theExpectedMode, outcome.getMode());
			assertEquals(theExpectedMaxRounds, outcome.getMaxRounds());
		}
	}


	@Test
	public void testCreateSelfLinks() {
		//Given
		String baseUrl = "http://localhost:8000";
		Map<String, String[]> parameters = new HashMap<>();
		parameters.put("_format", new String[]{"json"});
		parameters.put("_count", new String[]{"10"});
		parameters.put("_offset", new String[]{"100"});
		List<String> paramsToRemove = Arrays.asList("_count", "_offset");

		ServletRequestDetails servletRequestDetails = new ServletRequestDetails();
		servletRequestDetails.setFhirServerBase("http://localhost:8000");
		servletRequestDetails.setRequestPath("$my-operation");
		servletRequestDetails.setRequestType(GET);
		servletRequestDetails.setParameters(parameters);

		//When
		String linkSelf = RestfulServerUtils.createLinkSelf(baseUrl, servletRequestDetails);
		//Then
		assertThat(linkSelf).contains("http://localhost:8000/$my-operation?");
		assertThat(linkSelf).contains("_format=json");
		assertThat(linkSelf).contains("_count=10");
		assertThat(linkSelf).contains("_offset=100");


		//When
		String linkSelfWithoutGivenParameters = RestfulServerUtils.createLinkSelfWithoutGivenParameters(baseUrl, servletRequestDetails, paramsToRemove);
		//Then
		assertThat(linkSelfWithoutGivenParameters).contains("http://localhost:8000/$my-operation?");
		assertThat(linkSelfWithoutGivenParameters).contains("_format=json");
	}

	@Test
	void testReadBinaryAndRequestFhirJson() {
		// Given
		when(myBinary.getContentType()).thenReturn(Constants.CT_FHIR_JSON);
		when(myBinary.getContent()).thenReturn(new byte[0]);
		when(myResponseEncoding.getContentType()).thenReturn(Constants.CT_FHIR_JSON);

		// When
		final var shouldStream = RestfulServerUtils.shouldStreamContents(myResponseEncoding, myBinary);

		// Then
		assertFalse(shouldStream);
	}

	@Test
	void testReadBinaryAndRequestFhirXml() {
		// Given
		when(myBinary.getContentType()).thenReturn(Constants.CT_FHIR_JSON);
		when(myBinary.getContent()).thenReturn(new byte[0]);
		when(myResponseEncoding.getContentType()).thenReturn(Constants.CT_FHIR_XML);

		// When
		final var shouldStream = RestfulServerUtils.shouldStreamContents(myResponseEncoding, myBinary);

		// Then
		assertFalse(shouldStream);
	}

	@Test
	void testReadBinaryAndRequestOctetStream() {
		// Given
		when(myBinary.getContentType()).thenReturn("");
		when(myBinary.getContent()).thenReturn(new byte[0]);
		when(myResponseEncoding.getContentType()).thenReturn(Constants.CT_OCTET_STREAM);

		// When
		final var shouldStream = RestfulServerUtils.shouldStreamContents(myResponseEncoding, myBinary);

		// Then
		assertTrue(shouldStream);
	}

	@Test
	void testReadBinaryAndRequestNothing() {
		// Given
		when(myBinary.getContentType()).thenReturn(Constants.CT_FHIR_JSON);
		when(myBinary.getContent()).thenReturn(new byte[0]);

		// When
		final var shouldStream = RestfulServerUtils.shouldStreamContents(null, myBinary);

		// Then
		assertTrue(shouldStream);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
		# Accept-Encoding                           | Gzip Acceptable
		''                                          | false
		gzip                                        | true
		GZip                                        | true
		deflate, gzip                               | true
		gzip, deflate, br                           | true
		gzip;q=1.0, deflate;q=0.6, identity;q=0.3   | true
		deflate;q=1.0, gzip ; q=0.5                 | true
		gzip;Q=0.001                                | true
		gzip;q=0.5000                               | true
		foobar;foo=bar, gzip;bla="quoted"           | true
		gzip;q=0                                    | false
		gzip;q=0.0                                  | false
		gzip;q=0.000, deflate                       | false
		gzip;q=abc                                  | false
		gzip;q=NaN                                  | false
		gzip;q=1.5                                  | false
		gzip;q=.5                                   | false
		deflate, identity                           | false
		xgzip                                       | false
		<>gzip                                      | false
		gzipped                                     | false
		*                                           | true
		*;q=0.5                                     | true
		foo, *                                      | true
		*;q=0                                       | false
		*;q=abc                                     | false
		gzip;q=0, *                                 | false
		*, gzip;q=0                                 | false
		*;q=0, gzip                                 | true
		gzip;q=abc, gzip                            | true
		""")
	void testIsGzipAcceptable(String theAcceptEncoding, boolean theExpected) {
		SystemRequestDetails requestDetails = new SystemRequestDetails();
		requestDetails.addHeader(Constants.HEADER_ACCEPT_ENCODING, theAcceptEncoding);

		assertThat(RestfulServerUtils.isGzipAcceptable(requestDetails)).isEqualTo(theExpected);
	}

	@ParameterizedTest
	@MethodSource("acceptEncodingHeaderLines")
	void testIsGzipAcceptable_multipleHeaderLines(List<String> theAcceptEncodingLines, boolean theExpected) {
		SystemRequestDetails requestDetails = new SystemRequestDetails();
		theAcceptEncodingLines.forEach(line -> requestDetails.addHeader(Constants.HEADER_ACCEPT_ENCODING, line));

		assertThat(RestfulServerUtils.isGzipAcceptable(requestDetails)).isEqualTo(theExpected);
	}

	static Stream<Arguments> acceptEncodingHeaderLines() {
		return Stream.of(
			Arguments.of(List.of(), false),
			Arguments.of(List.of("foo", "gzip"), true),
			Arguments.of(List.of("<>", "gzip"), true),
			Arguments.of(List.of("gzip;q=abc", "gzip"), true),
			Arguments.of(List.of("foo", "gzip;q=0"), false),
			Arguments.of(List.of("gzip;q=0", "*"), false),
			Arguments.of(List.of("*", "gzip;q=0"), false),
			Arguments.of(List.of("*;q=0", "gzip"), true),
			Arguments.of(List.of("gzip", "*;q=0"), true)
		);
	}

	@ParameterizedTest
	@MethodSource("testParameters")
	public void testCreateSelfLinks_withDifferentResourcePathAndTenantId(String theServerBaseUrl, String theRequestPath,
	String theTenantId, String theExpectedUrl) {
		//When
		ServletRequestDetails servletRequestDetails = new ServletRequestDetails();
		servletRequestDetails.setRequestType(POST);
		servletRequestDetails.setTenantId(StringUtils.defaultString(theTenantId));
		servletRequestDetails.setRequestPath(StringUtils.defaultString(theRequestPath));

		//Then
		String linkSelfWithoutGivenParameters = RestfulServerUtils.createLinkSelfWithoutGivenParameters(theServerBaseUrl, servletRequestDetails, null);
		//Test
		assertEquals(theExpectedUrl, linkSelfWithoutGivenParameters);
	}
	static Stream<Arguments> testParameters(){
		return Stream.of(
			Arguments.of("http://localhost:8000/Partition-B","" ,"Partition-B","http://localhost:8000/Partition-B"),
			Arguments.of("http://localhost:8000/Partition-B","Partition-B" ,"Partition-B","http://localhost:8000/Partition-B"),
			Arguments.of("http://localhost:8000/Partition-B","Partition-B/Patient" ,"Partition-B","http://localhost:8000/Partition-B/Patient"),
			Arguments.of("http://localhost:8000/Partition-B","Partition-B/$my-operation" ,"Partition-B","http://localhost:8000/Partition-B/$my-operation"),
			Arguments.of("http://localhost:8000","","","http://localhost:8000"),
			Arguments.of("", "","",""),
			Arguments.of("http://localhost:8000","Patient","","http://localhost:8000/Patient"),
			Arguments.of("http://localhost:8000/Patient","","","http://localhost:8000/Patient")
		);
	}
}
