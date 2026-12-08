package ca.uhn.fhir.rest.server.interceptor;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.interceptor.auth.AuthorizationConstants;
import ca.uhn.fhir.rest.server.interceptor.auth.AuthorizationInterceptor;
import ca.uhn.fhir.rest.server.interceptor.auth.IAuthRule;
import ca.uhn.fhir.rest.server.interceptor.auth.PolicyEnum;
import ca.uhn.fhir.rest.server.interceptor.auth.RuleBuilder;
import ca.uhn.fhir.rest.server.interceptor.consent.ConsentInterceptor;
import ca.uhn.fhir.rest.server.interceptor.consent.ConsentOperationStatusEnum;
import ca.uhn.fhir.rest.server.interceptor.consent.ConsentOutcome;
import ca.uhn.fhir.rest.server.interceptor.consent.IConsentContextServices;
import ca.uhn.fhir.rest.server.interceptor.consent.IConsentService;
import ca.uhn.fhir.test.utilities.HttpTestResponse;
import ca.uhn.fhir.test.utilities.server.HashMapResourceProviderExtension;
import ca.uhn.fhir.test.utilities.server.RestfulServerExtension;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Composition;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.MedicationAdministration;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

public class FhirPathFilterInterceptorR4Test {

	private static FhirContext ourCtx = FhirContext.forR4();
	@Order(0)
	@RegisterExtension
	public RestfulServerExtension myServerExtension = new RestfulServerExtension(ourCtx);
	@Order(1)
	@RegisterExtension
	public HashMapResourceProviderExtension<Patient> myPatientProvider = new HashMapResourceProviderExtension<>(myServerExtension, Patient.class);
	@Order(1)
	@RegisterExtension
	public HashMapResourceProviderExtension<MedicationAdministration> myMedicationAdministrationProvider = new HashMapResourceProviderExtension<>(myServerExtension, MedicationAdministration.class);
	@Order(1)
	@RegisterExtension
	public HashMapResourceProviderExtension<Bundle> myBundleProvider = new HashMapResourceProviderExtension<>(myServerExtension, Bundle.class);
	private IGenericClient myClient;
	private String myBaseUrl;

	@BeforeEach
	public void before() {
		myServerExtension.getRestfulServer().getInterceptorService().unregisterAllInterceptors();
		myServerExtension.getRestfulServer().getInterceptorService().registerInterceptor(new FhirPathFilterInterceptor());

		myClient = myServerExtension.getFhirClient();
		myBaseUrl = "http://localhost:" + myServerExtension.getPort();
	}

	@Test
	public void testUnfilteredResponse() {
		IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue()).get().getBody();
		assertThat(responseText).contains("\"system\": \"http://identifiers/1\"");
		assertThat(responseText).contains("\"given\": [ \"Homer\", \"Jay\" ]");
	}


	@Test
	public void testUnfilteredResponse_WithResponseHighlightingInterceptor() {
		myServerExtension.getRestfulServer().registerInterceptor(new ResponseHighlighterInterceptor());
		final IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue() + "?_format=" + Constants.FORMATS_HTML_JSON)
			.get()
			.getBody();
		assertThat(responseText).contains("<span class='hlTagName'>&quot;system&quot;</span>: <span class='hlQuot'>&quot;http://identifiers/1&quot;");
		assertThat(responseText).contains("<span class='hlTagName'>&quot;given&quot;</span>: <span class='hlControl'>[</span> <span class='hlTagName'>&quot;Homer&quot;</span><span class='hlControl'>,</span> <span class='hlTagName'>&quot;Jay&quot;</span> ]</div>");
	}

	@Test
	public void testFilteredResponse() {
		final IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue() + "?_fhirpath=Patient.identifier&_pretty=true")
			.get()
			.getBody();
		assertThat(responseText).contains("\"system\": \"http://identifiers/1\"");
		assertThat(responseText).doesNotContain("\"given\": [ \"Homer\", \"Jay\" ]");

	}

	@Test
	public void testFilteredResponse_ExpressionReturnsExtension() {
		final IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue() + "?_fhirpath=Patient.extension('http://hl7.org/fhir/us/core/StructureDefinition/us-core-race')&_pretty=true")
			.get()
			.getBody();
		assertThat(responseText).contains("\"url\": \"http://hl7.org/fhir/us/core/StructureDefinition/us-core-race\"");

	}

	@Test
	public void testFilteredResponse_ExpressionReturnsResource() {
		final IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue() + "?_fhirpath=Patient&_pretty=true")
			.get()
			.getBody();
		assertThat(responseText).contains("\"resource\": {");
		assertThat(responseText).contains("\"system\": \"http://identifiers/1\"");
		assertThat(responseText).contains("\"given\": [ \"Homer\", \"Jay\" ]");

	}

	@Test
	public void testFilteredResponse_ExpressionIsInvalid() {
		final IIdType patientId = createPatient();

		myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue())
				.withQueryParam("_fhirpath", "***")
				.get()
				.assertStatus(400)
				.assertBodyContains("left operand to * can only have 1 value, but has 8 values");

	}

	@Test
	public void testFilteredResponseBundle() {
		createPatient();

		String responseText = myServerExtension.fhirRequest("/Patient?_fhirpath=Bundle.entry.resource.as(Patient).name&_pretty=true")
			.get()
			.getBody();
		assertThat(responseText).contains("      \"valueHumanName\": {\n" +
			"        \"family\": \"Simpson\",\n" +
			"        \"given\": [ \"Homer\", \"Jay\" ]\n" +
			"      }");

	}

	@Test
	public void testFilteredResponse_WithResponseHighlightingInterceptor() {
		myServerExtension.getRestfulServer().registerInterceptor(new ResponseHighlighterInterceptor());
		final IIdType patientId = createPatient();

		String responseText = myServerExtension.fhirRequest("/" + patientId.toUnqualified().getValue() + "?_fhirpath=Patient.identifier&_format=" + Constants.FORMATS_HTML_JSON)
			.get()
			.getBody();
		assertThat(responseText).contains("<span class='hlTagName'>&quot;system&quot;</span>: <span class='hlQuot'>&quot;http://identifiers/1&quot;");
		assertThat(responseText).doesNotContain("<span class='hlTagName'>&quot;given&quot;</span>: <span class='hlControl'>[</span> <span class='hlTagName'>&quot;Homer&quot;</span><span class='hlControl'>,</span> <span class='hlTagName'>&quot;Jay&quot;</span> ]</div>");

	}

	public static Stream<Arguments> getBundleParameters() {
		return Stream.of(
				Arguments.of("Bundle.entry.resource.type", "valueCodeableConcept"),
				Arguments.of("Bundle.entry.resource.ofType(Patient).identifier", "valueIdentifier"),
				Arguments.of("Bundle.entry.resource.ofType(MedicationAdministration).effective", "valuePeriod"),
				Arguments.of("Bundle.entry[0].resource.as(Composition).type", "valueCodeableConcept"),
				Arguments.of("Bundle.entry[0].resource.as(Composition).subject.resolve().as(Patient).identifier", "valueIdentifier"),
				Arguments.of("Bundle.entry[0].resource.as(Composition).section.entry.resolve().as(MedicationAdministration).effective", "valuePeriod")
		);
	}

	@ParameterizedTest
	@MethodSource(value = "getBundleParameters")
	public void testFilteredResponse_withBundleComposition_returnsResult(final String theFhirPathExpression, final String expectedResult) {
		IIdType bundle = createBundleDocument();

		HttpTestResponse response = myServerExtension.fhirRequest("/" + bundle.toUnqualified().getValue() + "?_fhirpath=" + theFhirPathExpression)
				.get();
		Parameters parameters = response.getBodyAsResource(Parameters.class);
		Parameters.ParametersParameterComponent parameterComponent = parameters.getParameter("result");
		assertThat(parameterComponent).isNotNull();
		assertThat(parameterComponent.getPart()).hasSize(2);
		Parameters.ParametersParameterComponent resultComponent = parameterComponent.getPart().get(1);
		assertThat(resultComponent.getName()).isEqualTo("result");
		response.assertBodyContains(expectedResult);

	}

	@ParameterizedTest
	@ValueSource(strings = {
		"Observation.value.allTrue()",
		"iif(Observation.status = 'final', (1|2).single(), true)",
		"iif(Observation.status != 'final', (1|2).single(), true)",
		"Observation.value",
		"***"
	})
	void testFilteredResponse_resourceDeniedByAuthorization_returns403WithoutResourceData(String theExpression) {
		registerObservationProviderWithoutPreShow();
		registerAuthorization("Patient/other");

		readObservation(theExpression)
			.assertStatus(403)
			.assertBodyDoesNotContain("secret-value");
	}

	@Test
	void testFilteredResponse_resourceAllowedByAuthorization_returnsResult() {
		registerObservationProviderWithoutPreShow();
		registerAuthorization("Patient/owner");

		readObservation("Observation.value")
			.assertStatus(200)
			.assertBodyContains("secret-value");
	}

	@Test
	void testFilteredResponse_resourceRedactedByConsent_evaluatesRedactedResource() {
		registerObservationProviderWithoutPreShow();
		Observation redacted = newObservation();
		redacted.setValue(null);
		registerConsent(new ConsentOutcome(ConsentOperationStatusEnum.PROCEED, redacted));

		readObservation("Observation.value | Observation.status")
			.assertStatus(200)
			.assertBodyContains("final")
			.assertBodyDoesNotContain("secret-value");
	}

	@ParameterizedTest
	@ValueSource(strings = {"Observation.value", "Observation.value.allTrue()"})
	void testFilteredResponse_resourceRejectedByConsent_returnsNoResourceData(String theExpression) {
		registerObservationProviderWithoutPreShow();
		registerConsent(ConsentOutcome.REJECT);

		readObservation(theExpression).assertBodyDoesNotContain("secret-value");
	}

	@Test
	void testInterceptorOrder_isBetweenAuthorizationAndConverter() {
		Interceptor annotation = FhirPathFilterInterceptor.class.getAnnotation(Interceptor.class);

		assertThat(annotation).isNotNull();
		assertThat(annotation.order())
			.isGreaterThan(AuthorizationConstants.ORDER_AUTH_INTERCEPTOR)
			.isLessThan(AuthorizationConstants.ORDER_CONVERTER_INTERCEPTOR);
	}

	private HttpTestResponse readObservation(String theExpression) {
		return myServerExtension.fhirRequest("/Observation/obs")
			.withQueryParam("_fhirpath", theExpression)
			.get();
	}

	private void registerObservationProviderWithoutPreShow() {
		myServerExtension.getRestfulServer().registerProvider(new ObservationProviderWithoutPreShow());
	}

	private void registerAuthorization(String theCompartmentOwner) {
		myServerExtension.getRestfulServer().registerInterceptor(new AuthorizationInterceptor(PolicyEnum.DENY) {
			@Override
			public List<IAuthRule> buildRuleList(RequestDetails theRequestDetails) {
				return new RuleBuilder()
					.allow().read().allResources().inCompartment("Patient", new IdType(theCompartmentOwner))
					.build();
			}
		});
	}

	private void registerConsent(ConsentOutcome theObservationOutcome) {
		myServerExtension.getRestfulServer().registerInterceptor(new ConsentInterceptor(new IConsentService() {
			@Override
			public ConsentOutcome willSeeResource(RequestDetails theRequestDetails, IBaseResource theResource, IConsentContextServices theContextServices) {
				return theResource instanceof Observation ? theObservationOutcome : ConsentOutcome.PROCEED;
			}
		}));
	}

	private static Observation newObservation() {
		Observation observation = new Observation();
		observation.setId("Observation/obs");
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.setSubject(new Reference("Patient/owner"));
		observation.setValue(new StringType("secret-value"));
		return observation;
	}

	private static class ObservationProviderWithoutPreShow implements IResourceProvider {

		@Override
		public Class<Observation> getResourceType() {
			return Observation.class;
		}

		@Read
		public Observation read(@IdParam IdType theId) {
			return newObservation();
		}
	}

	private IIdType createPatient() {
		Patient p = new Patient();
		p.addExtension()
				.setUrl("http://hl7.org/fhir/us/core/StructureDefinition/us-core-race")
				.addExtension()
				.setUrl("ombCategory")
				.setValue(new Coding("urn:oid:2.16.840.1.113883.6.238", "2106-3", "White"));
		p.setActive(true);
		p.addIdentifier().setSystem("http://identifiers/1").setValue("value-1");
		p.addIdentifier().setSystem("http://identifiers/2").setValue("value-2");
		p.addName().setFamily("Simpson").addGiven("Homer").addGiven("Jay");
		p.addName().setFamily("Simpson").addGiven("Grandpa");
		return myClient.create().resource(p).execute().getId().withServerBase(myBaseUrl, "Patient");
	}

	private IIdType createBundleDocument() {
		Patient patient = new Patient();
		patient.setActive(true);
		patient.addIdentifier().setSystem("http://identifiers/1").setValue("value-1");
		patient.addName().setFamily("Simpson").addGiven("Homer").addGiven("Jay");
		patient = (Patient) myClient.create().resource(patient).execute().getResource();

		MedicationAdministration medicationAdministration = new MedicationAdministration();
		medicationAdministration.setEffective(new Period().setStartElement(DateTimeType.now()));
		medicationAdministration = (MedicationAdministration) myClient.create().resource(medicationAdministration).execute().getResource();

		Bundle bundle = new Bundle();
		bundle.setType(Bundle.BundleType.DOCUMENT);
		Composition composition = new Composition();
		composition.setType(new CodeableConcept().addCoding(new Coding().setCode("code").setSystem("http://example.org")));
		bundle.addEntry().setResource(composition);
		composition.getSubject().setReference(patient.getIdElement().getValue());
		composition.addSection().addEntry(new Reference(medicationAdministration.getIdElement()));
		bundle.addEntry().setResource(patient);
		bundle.addEntry().setResource(medicationAdministration);

		return myClient.create().resource(bundle).execute().getId().withServerBase(myBaseUrl, "Bundle");
	}
}
