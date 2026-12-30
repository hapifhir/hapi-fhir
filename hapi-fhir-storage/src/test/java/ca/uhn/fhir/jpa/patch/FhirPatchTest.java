package ca.uhn.fhir.jpa.patch;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.test.utilities.ITestDataBuilder;
import ca.uhn.fhir.util.FhirPatchBuilder;
import org.hl7.fhir.instance.model.api.IBaseParameters;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.EpisodeOfCare;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Specimen;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r5.model.Encounter;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FhirPatchTest implements ITestDataBuilder {
	private final FhirContext myFhirContext = FhirContext.forR4Cached();
	private final IParser myParser = myFhirContext.newJsonParser();
	org.slf4j.Logger ourLog = org.slf4j.LoggerFactory.getLogger(FhirPatchTest.class);
	private FhirPatch myPatch;
	private FhirContext myR5FhirContext;
	private FhirPatch myR5Patch;

	@BeforeEach
	public void before() {
		myPatch = new FhirPatch(myFhirContext);
		myR5FhirContext = FhirContext.forR5Cached();
		myR5Patch = new FhirPatch(myR5FhirContext);
	}

	@Override
	public IIdType doCreateResource(IBaseResource theResource) {
		throw new UnsupportedOperationException();
	}

	@Override
	public IIdType doUpdateResource(IBaseResource theResource) {
		throw new UnsupportedOperationException();
	}

	@Override
	public FhirContext getFhirContext() {
		return myFhirContext;
	}

	@ParameterizedTest
	@MethodSource("patchParams")
	public void patchApply_withValidParams_works(Parameters thePatch, String theReplacedPatientId, List<String> theExpectedContainedResources) {
		// setup
		String originalPatientId = "Patient/p1";

		ourLog.info("\n" + thePatch.getParameter().get(0).getPart().stream().filter(f -> f.getName().equals("path")).findFirst().get().getValue());

		Appointment appointment;
		{
			@Language("JSON")
			String appointmentStr = """
				{
				  "resourceType": "Appointment",
				  "id": "a1",
				  "status": "booked",
				  "participant": [
					{
					  "actor": {
						"reference": "Patient/p1"
					  },
					  "status": "accepted"
					},
					{
					  "actor": {
					    "reference": "Location/l1"
					  },
					  "status": "accepted"
					},
					{
					  "actor": {
					    "reference": "Patient/p3"
					  }
					}
				  ]
				}
				""";
			appointment = myParser.parseResource(Appointment.class, appointmentStr);
		}

		Predicate<Appointment.AppointmentParticipantComponent> originalPatientPred = p -> {
			return p.getActor() != null && p.getActor().getReference().equals(originalPatientId);
		};
		Predicate<Appointment.AppointmentParticipantComponent> newPatientPred = p -> {
			return p.getActor() != null && p.getActor().getReference().equals(theReplacedPatientId);
		};

		// precheck
		// should be no replacement id, but should have the original
		assertTrue(appointment.getParticipant()
			.stream().anyMatch(originalPatientPred));
		assertFalse(appointment.getParticipant()
			.stream().anyMatch(newPatientPred));

		// test
		myPatch.apply(appointment, thePatch);

		// verify
		ourLog.info("\n" + myParser.encodeResourceToString(appointment));

		List<String> original = new ArrayList<>();
		original.add("Patient/p1");
		original.add("Location/l1");
		original.add("Patient/p3");
		for (String expectedParticipant : theExpectedContainedResources) {
			original.remove(expectedParticipant);
			assertTrue(
				appointment.getParticipant().stream().anyMatch(p -> {
						return p.getActor().getReference().equals(expectedParticipant);
					}
				), "Does not contain " + expectedParticipant
			);
		}
		// and verify any original values that were replaced are not there
		for (String orig : original) {
			assertFalse(
				appointment.getParticipant().stream().anyMatch(p -> {
					return p.getActor().getReference().equals(orig);
				}), "Contains " + orig + " when it shouldn't"
			);
		}
	}

	@Test
	public void patchApply_singleThatIsntASingleTarget_throws() {
		// setup
		Appointment appointment;
		Parameters parameters;
		{
			@Language("JSON")
			String appointmentStr = """
				{
				  "resourceType": "Appointment",
				  "id": "a1",
				  "status": "booked",
				  "participant": [
					{
					  "actor": {
						"reference": "Patient/p1"
					  },
					  "status": "accepted"
					},
					{
					  "actor": {
					  	"reference": "Patient/p2"
					  },
					  "status": "accepted"
					}
				  ]
				}
				""";
			appointment = myParser.parseResource(Appointment.class, appointmentStr);

			@Language("JSON")
			String patchStr = """
				{
				  "resourceType": "Parameters",
				  "parameter": [
					{
					  "name": "operation",
					  "part": [
						{
						  "name": "type",
						  "valueCode": "replace"
						},
						{
						  "name": "path",
						  "valueString": "Appointment.participant.actor.reference.where(startsWith('Patient')).single()"
						},
						{
						  "name": "value",
						  "valueString": "Patient/p2"
						}
					  ]
					}
				  ]
				}
				""";
			parameters = myParser.parseResource(Parameters.class, patchStr);
		}

		// test
		try {
			myPatch.apply(appointment, parameters);
		} catch (InvalidRequestException ex) {
			assertTrue(ex.getMessage().contains("List contains more than a single element"));
		}
	}

	/**
	 * Test case directly from the FHIR Patch spec
	 */
	@Test
	void testAdd_ObjectWithExtension() {
		String patchXml = """
			<Parameters xmlns="http://hl7.org/fhir">
			  <parameter>
			      <name value="operation"/>
			      <part>
			        <name value="type"/>
			        <valueString value="add"/>
			      </part>
			      <part>
			        <name value="path"/>
			        <valueString value="Specimen"/>
			      </part>
			      <part>
			        <name value="name"/>
			        <valueString value="processing"/>
			      </part>
			      <part>
			        <name value="value" />
			        <part>
			          <name value="description" />
			          <valueString value="test" />
			        </part>
			        <part>
			          <name value="time" />
			          <valueDateTime value="2021-08-13T07:44:38.342+00:00" />
			        </part>
			        <part>
			          <name value="extension" />
			          <part>
			            <name value="url" />
			            <valueUri value="http://example.org/fhir/DeviceExtension" />
			          </part>
			          <part>
			            <name value="value" />
			            <valueReference>
			              <reference value="Device/1"/>
			            </valueReference>
			          </part>
			        </part>
			      </part>
			  </parameter>
			</Parameters>""";
		Parameters patch = myFhirContext.newXmlParser().parseResource(Parameters.class, patchXml);

		Specimen input = new Specimen();
		myPatch.apply(input, patch);

		ourLog.info("Result:\n{}", myParser.encodeResourceToString(input));

		assertEquals("test", input.getProcessingFirstRep().getDescription());
		assertEquals("2021-08-13T07:44:38.342+00:00", input.getProcessingFirstRep().getTimeDateTimeType().getValueAsString());
		assertEquals(1, input.getProcessingFirstRep().getExtension().size());
		assertEquals("http://example.org/fhir/DeviceExtension", input.getProcessingFirstRep().getExtension().get(0).getUrl());
		assertEquals("Device/1", ((Reference) input.getProcessingFirstRep().getExtension().get(0).getValue()).getReference());
	}

	@Test
	public void testInsert_InvalidPath_NoDots() {
		FhirPatchBuilder builder = new FhirPatchBuilder(myFhirContext);
		builder
			.insert()
			.path("Patient")
			.index(1)
			.value(new Identifier().setValue("value-new"));
		IBaseParameters patch = builder.build();

		Patient input = new Patient();
		input.addIdentifier().setValue("value-0");
		input.addIdentifier().setValue("value-1");
		input.addIdentifier().setValue("value-2");

		assertThatThrownBy(() -> myPatch.apply(input, patch))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("Invalid path for insert operation (must point to a repeatable element): Patient");
	}

	@Test
	void testReplace_PathEndingInFilter() {
		FhirPatchBuilder builder = new FhirPatchBuilder(myFhirContext);
		IBaseParameters patch = builder
			.replace()
			.path("Observation.code.coding.where(system='http://loinc.org')")
			.value(new Coding().setSystem("http://foo").setCode("code-new"))
			.andThen()
			.build();

		Observation input = (Observation) buildObservation(
			withObservationCode("http://loinc.org", "code"),
			withObservationCode("http://foo", "code")
		);

		myPatch.apply(input, patch);

		assertEquals("code-new", input.getCode().getCoding().get(0).getCode());
		assertEquals("code", input.getCode().getCoding().get(1).getCode());
	}

	@Test
	void fail_Delete_MatchesMultipleElements() {
		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.delete()
			.path("Patient.identifier")
			.andThen()
			.build();

		IBaseResource patient = buildPatient(
			withIdentifier("http://system0", "value0"),
			withIdentifier("http://system1", "value1"));

		assertThatThrownBy(() -> myPatch.apply(patient, patch))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("Multiple elements found at Patient.identifier when deleting");

	}

	@Test
	void fail_Delete_MatchesMultipleElements_WithFilter() {
		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.delete()
			.path("Patient.identifier.where(system='http://system0')")
			.andThen()
			.build();

		IBaseResource patient = buildPatient(
			withIdentifier("http://system0", "value0"),
			withIdentifier("http://system0", "value1"),
			withIdentifier("http://system1", "value2"));

		assertThatThrownBy(()->myPatch.apply(patient, patch)).hasMessageContaining(
			"Multiple elements found at Patient.identifier.where(system='http://system0') when deleting"
		);
	}

	@Test
	void testDelete_PathEndingInFilterWithNestedPath() {
		// https://github.com/hapifhir/hapi-fhir/issues/9102
		// The list name must come from the element before where(), not from a path inside the filter.
		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.delete()
			.path("Patient.identifier.where(period.end.exists())")
			.andThen()
			.build();

		Patient patient = new Patient();
		patient.addIdentifier().setSystem("http://example.org/a").setValue("1")
			.setPeriod(new Period().setEndElement(new DateTimeType("2020-01-01")));
		patient.addIdentifier().setSystem("http://example.org/a").setValue("2");

		myPatch.apply(patient, patch);

		assertEquals(1, patient.getIdentifier().size());
		assertEquals("2", patient.getIdentifier().get(0).getValue());
	}

	@Test
	void fail_Patch_PathResolvesToMultipleElements() {
		FhirPatchBuilder builder = new FhirPatchBuilder(myFhirContext);
		IBaseParameters patch = builder
			.replace()
			.path("Patient.name.given")
			.value(new StringType("Bart"))
			.andThen()
			.build();

		Patient input = (Patient) buildPatient(
			withGiven("Homer"),
			withGiven("Jay")
		);

		assertThatThrownBy(()->myPatch.apply(input, patch))
			.hasMessageContaining("FhirPath returns more than 1 element: Patient.name.given");

	}

	@ParameterizedTest
	@ValueSource(strings = {
		"Appointment.participant.actor.reference.where(startsWith('Patient')",
		"Appointment.participant.actor.reference.where(contains(')')"
	})
	void fail_invalidPaths_throw(String thePath) {
		// setup
		Appointment appointment;
		{
			@Language("JSON")
			String apStr = """
				{
				      "participant": [
				          {
				              "actor": {
				                  "reference": "Patient/1"
				              },
				              "required": "required",
				              "status": "accepted"
				          }
				      ],
				      "resourceType": "Appointment"
				}
				""";
			appointment = myParser.parseResource(Appointment.class, apStr);
		}

		Parameters patch;
		{
			@Language("JSON")
			String patchStr = """
					{
				     "resourceType":"Parameters",
				     "parameter":[
				       {
				         "name":"operation",
				         "part":[
				           {
				             "name":"type",
				             "valueCode":"replace"
				           },
				           {
				             "name":"path",
				             "valueString": "FINDME"
				           },
				           {
				             "name":"value",
				             "valueString":"Patient/2"
				           }
				         ]
				       }
				     ]
				   }
				""".replace("FINDME", thePath);
			patch = myParser.parseResource(Parameters.class, patchStr);
		}

		// test
		assertThatThrownBy(() -> myPatch.apply(appointment, patch))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("is not a valid fhir path");

	}

	@Test
	void testValidate() {
		Parameters parameters = new Parameters();
		parameters.addParameter().setName("foo");

		FhirPatch.PatchOutcome outcome = myPatch.validate(parameters);
		assertThat(outcome.getErrors()).
			containsExactly(
				"Unknown patch parameter name: foo"
			);
	}

	@Test
	void testReplace_ExtensionFilterSyntax_StringValue() {
		// Setup: Patient with an extension containing a string value
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName")
			.setValue(new StringType("One"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName').value")
			.value(new StringType("Two"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		Extension ext = input.getExtensionByUrl("http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName");
		assertThat(ext).isNotNull();
		assertThat(ext.getValue()).isInstanceOf(StringType.class);
		assertThat(((StringType) ext.getValue()).getValue()).isEqualTo("Two");
	}

	@Test
	void testReplace_ExtensionFilterSyntax_DateTimeValue() {
		// Setup: EpisodeOfCare with an extension containing a dateTime value (mirrors original bug report)
		EpisodeOfCare input = new EpisodeOfCare();
		input.addExtension()
			.setUrl("http://example.org/fhir/StructureDefinition/episodeOfCare-nextReviewDate")
			.setValue(new DateTimeType("2025-01-01"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("EpisodeOfCare.extension('http://example.org/fhir/StructureDefinition/episodeOfCare-nextReviewDate').value")
			.value(new DateTimeType("2026-06-15"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		Extension ext = input.getExtensionByUrl("http://example.org/fhir/StructureDefinition/episodeOfCare-nextReviewDate");
		assertThat(ext).isNotNull();
		assertThat(ext.getValue()).isInstanceOf(DateTimeType.class);
		assertThat(((DateTimeType) ext.getValue()).getValueAsString()).isEqualTo("2026-06-15");
	}

	@Test
	void testReplace_ExtensionFilterSyntax_MultipleExtensions() {
		// Setup: Patient with multiple extensions, replace only the targeted one
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-a")
			.setValue(new StringType("ValueA"));
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-b")
			.setValue(new StringType("ValueB"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://example.org/fhir/ext-b').value")
			.value(new StringType("ValueB-Updated"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify: ext-a unchanged, ext-b updated
		assertThat(((StringType) input.getExtensionByUrl("http://example.org/fhir/ext-a").getValue()).getValue())
			.isEqualTo("ValueA");
		assertThat(((StringType) input.getExtensionByUrl("http://example.org/fhir/ext-b").getValue()).getValue())
			.isEqualTo("ValueB-Updated");
	}

	@Test
	void testReplace_ExtensionFilterSyntax_ReferenceValue() {
		// Setup: Patient with an extension containing a Reference value
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-ref")
			.setValue(new Reference("Practitioner/old"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://example.org/fhir/ext-ref').value")
			.value(new Reference("Practitioner/new"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		Extension ext = input.getExtensionByUrl("http://example.org/fhir/ext-ref");
		assertThat(ext).isNotNull();
		assertThat(((Reference) ext.getValue()).getReference()).isEqualTo("Practitioner/new");
	}

	@Test
	void testDelete_ExtensionWhereUrlSyntax() {
		// Control test: delete extension using .where(url='...') syntax (should already work)
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-delete")
			.setValue(new StringType("ToDelete"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.delete()
			.path("Patient.extension.where(url='http://example.org/fhir/ext-delete')")
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		assertThat(input.getExtensionByUrl("http://example.org/fhir/ext-delete")).isNull();
	}

	@Test
	void testReplace_ExtensionWhereUrlSyntax_StringValue() {
		// Replace extension value using .where(url='...') syntax
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName")
			.setValue(new StringType("One"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension.where(url='http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName').value")
			.value(new StringType("Two"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		Extension ext = input.getExtensionByUrl("http://hl7.org/fhir/StructureDefinition/patient-mothersMaidenName");
		assertThat(ext).isNotNull();
		assertThat(((StringType) ext.getValue()).getValue()).isEqualTo("Two");
	}

	@Test
	void fail_Replace_ExtensionFilterSyntax_UrlNotFound() {
		// Negative test: extension URL that does not exist should give HAPI-2761
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-exists")
			.setValue(new StringType("Value"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://example.org/fhir/ext-nonexistent').value")
			.value(new StringType("NewValue"))
			.andThen()
			.build();

		assertThatThrownBy(() -> myPatch.apply(input, patch))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("HAPI-2761");
	}

	@Test
	void testReplace_ExtensionFilterSyntax_NestedExtension() {
		// Setup: Patient with nested extensions: extension('url1').extension('url2').value
		Patient input = (Patient) buildPatient(withGiven("Sunny"), withFamily("Day"));
		Extension outerExt = input.addExtension();
		outerExt.setUrl("http://example.org/fhir/ext-outer");
		outerExt.addExtension()
			.setUrl("http://example.org/fhir/ext-inner")
			.setValue(new StringType("InnerOld"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://example.org/fhir/ext-outer').extension('http://example.org/fhir/ext-inner').value")
			.value(new StringType("InnerNew"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		Extension outer = input.getExtensionByUrl("http://example.org/fhir/ext-outer");
		assertThat(outer).isNotNull();
		Extension inner = outer.getExtensionByUrl("http://example.org/fhir/ext-inner");
		assertThat(inner).isNotNull();
		assertThat(((StringType) inner.getValue()).getValue()).isEqualTo("InnerNew");
	}

	@Test
	void testReplace_ExtensionFilterSyntax_SingleExtension() {
		// Minimal case: resource with exactly one extension, replace its value
		Patient input = new Patient();
		input.addExtension()
			.setUrl("http://example.org/fhir/ext-only")
			.setValue(new StringType("Old"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.extension('http://example.org/fhir/ext-only').value")
			.value(new StringType("New"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		assertThat(input.getExtension()).hasSize(1);
		assertThat(((StringType) input.getExtension().get(0).getValue()).getValue()).isEqualTo("New");
	}

	@Test
	void testReplace_ModifierExtensionFilterSyntax_StringValue() {
		// Setup: Patient with a modifierExtension containing a string value
		Patient input = new Patient();
		input.addModifierExtension()
			.setUrl("http://example.org/fhir/mod-ext")
			.setValue(new StringType("Old"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.modifierExtension('http://example.org/fhir/mod-ext').value")
			.value(new StringType("New"))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		assertThat(input.getModifierExtension()).hasSize(1);
		Extension ext = input.getModifierExtension().get(0);
		assertThat(ext.getUrl()).isEqualTo("http://example.org/fhir/mod-ext");
		assertThat(((StringType) ext.getValue()).getValue()).isEqualTo("New");
	}

	@Test
	public void testReplace_ChoiceType() {
		// Setup: Patient with a choice type element (deceased[x]) initially set to a dateTime value
		Patient input = new Patient();
		input.setDeceased(new DateTimeType("2025-01-01"));

		IBaseParameters patch = new FhirPatchBuilder(myFhirContext)
			.replace()
			.path("Patient.deceased")
			.value(new BooleanType(true))
			.andThen()
			.build();

		// Test
		myPatch.apply(input, patch);

		// Verify
		assertThat(input.getDeceased()).isInstanceOf(BooleanType.class);
		assertThat(((BooleanType) input.getDeceased()).getValue()).isTrue();
	}

	@Test
	void testReplace_UnqualifiedPath() {
		ValueSet valueSet = new ValueSet();
		valueSet.setStatus(Enumerations.PublicationStatus.DRAFT);

		// Path has no resource type prefix
		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.replace()
			.path("status")
			.value(new CodeType("active"));
		IBaseParameters patchDocument = patchBuilder.build();

		// Test
		myPatch.apply(valueSet, patchDocument);

		// Verify
		assertEquals(Enumerations.PublicationStatus.ACTIVE, valueSet.getStatus());

	}

	@Test
	void testInsert_UnqualifiedPath() {
		ValueSet valueSet = new ValueSet();
		valueSet.setStatus(Enumerations.PublicationStatus.DRAFT);

		// Path has no resource type prefix
		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.insert()
			.path("identifier")
			.index(0)
			.value(new Identifier().setSystem("http://system").setValue("value-new"));
		IBaseParameters patchDocument = patchBuilder.build();

		// Test
		myPatch.apply(valueSet, patchDocument);

		// Verify
		assertEquals("http://system", valueSet.getIdentifier().get(0).getSystem());
	}

	@Test
	void testAdd_UnqualifiedPath() {
		Observation obs = new Observation();
		obs.getCode().setText("foo");

		// Path has no resource type prefix
		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.add()
			.path("code")
			.name("coding")
			.value(new Coding().setSystem("http://system").setCode("code-new"));
		IBaseParameters patchDocument = patchBuilder.build();

		// Test
		myPatch.apply(obs, patchDocument);

		// Verify
		assertEquals("http://system", obs.getCode().getCodingFirstRep().getSystem());
		assertEquals("foo", obs.getCode().getText());
	}

	@Test
	void testDelete_UnqualifiedPath() {
		Observation obs = new Observation();
		obs.getCode().addCoding().setSystem("http://system").setCode("code-old");

		// Path has no resource type prefix
		FhirPatchBuilder patchBuilder = new FhirPatchBuilder(myFhirContext);
		patchBuilder
			.delete()
			.path("code.coding");
		IBaseParameters patchDocument = patchBuilder.build();

		// Test
		myPatch.apply(obs, patchDocument);

		// Verify
		assertEquals(null, obs.getCode().getCodingFirstRep().getSystem());
	}

	/**
	 * Reproduces GitHub issue #7578: JSON Patch "add" operation fails with HAPI-1272
	 * when adding a member to a Group resource that has no existing members.
	 * The "member" field is absent from the serialized JSON when the Group has no members.
	 * JSON Patch should still be able to add a member at /member/0.
	 *
	 * @author Claude Opus 4.6
	 */
	@Test
	void testJsonPatch_AddMemberToEmptyGroup() {
		// Setup: Group with no members
		Group group = new Group();
		group.setId("Group/test-group");
		group.setType(Group.GroupType.PERSON);
		group.setActual(true);
		group.setActive(true);

		// JSON Patch: add a member at /member/0
		@Language("JSON")
		String patchBody = """
			[{
				"op": "add",
				"path": "/member/0",
				"value": {
					"entity": { "reference": "Patient/123" },
					"period": { "start": "2025-01-01" },
					"inactive": false
				}
			}]
			""";

		// Test: adding a member to an empty group should succeed
		Group result = JsonPatchUtils.apply(myFhirContext, group, patchBody);

		// Verify: the group should now have one member
		assertThat(result.getMember()).hasSize(1);
		assertThat(result.getMember().get(0).getEntity().getReference()).isEqualTo("Patient/123");
		assertThat(result.getMember().get(0).getPeriod().getStartElement().getValueAsString()).isEqualTo("2025-01-01");
		assertThat(result.getMember().get(0).getInactive()).isFalse();
	}

	/**
	 * Verifies that JSON Patch "add" with the append path ({@code /-}) works on an empty
	 * repeating element, complementing {@link #testJsonPatch_AddMemberToEmptyGroup()}.
	 *
	 * @author Claude Opus 4.6
	 */
	@Test
	void testJsonPatch_AddMemberToEmptyGroup_AppendPath() {
		// Setup: Group with no members
		Group group = new Group();
		group.setId("Group/test-group");
		group.setType(Group.GroupType.PERSON);
		group.setActual(true);

		// JSON Patch: add a member using "-" (append to end) path
		@Language("JSON")
		String patchBody = """
			[{
				"op": "add",
				"path": "/member/-",
				"value": {
					"entity": { "reference": "Patient/456" },
					"inactive": false
				}
			}]
			""";

		// Test: adding via append path on empty array should succeed
		Group result = JsonPatchUtils.apply(myFhirContext, group, patchBody);

		// Verify
		assertThat(result.getMember()).hasSize(1);
		assertThat(result.getMember().get(0).getEntity().getReference()).isEqualTo("Patient/456");
	}

	/**
	 * Verifies that JSON Patch "replace" on an empty repeating element still fails with HAPI-1272,
	 * since only "add" operations trigger parent array pre-population. Per RFC 6902, "replace"
	 * requires the target to already exist.
	 *
	 * @author Claude Opus 4.6
	 */
	@Test
	void testJsonPatch_ReplaceMemberOnEmptyGroup_Fails() {
		// Setup: Group with no members
		Group group = new Group();
		group.setId("Group/test-group");
		group.setType(Group.GroupType.PERSON);
		group.setActual(true);

		// JSON Patch: replace a member at /member/0 — but there are no members
		@Language("JSON")
		String patchBody = """
			[{
				"op": "replace",
				"path": "/member/0",
				"value": {
					"entity": { "reference": "Patient/123" },
					"inactive": false
				}
			}]
			""";

		// Test: replace on a missing parent should still fail
		assertThatThrownBy(() -> JsonPatchUtils.apply(myFhirContext, group, patchBody))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("HAPI-1272");
	}

	/**
	 * Verifies that two "add" operations in a single JSON Patch can add two members
	 * to a Group that has no existing members.
	 *
	 * @author Claude Opus 4.6
	 */
	@Test
	void testJsonPatch_AddTwoMembersToEmptyGroup() {
		// Setup: Group with no members
		Group group = new Group();
		group.setId("Group/test-group");
		group.setType(Group.GroupType.PERSON);
		group.setActual(true);

		// JSON Patch: add two members in a single patch
		@Language("JSON")
		String patchBody = """
			[{
				"op": "add",
				"path": "/member/0",
				"value": {
					"entity": { "reference": "Patient/123" },
					"inactive": false
				}
			},
			{
				"op": "add",
				"path": "/member/1",
				"value": {
					"entity": { "reference": "Patient/456" },
					"inactive": true
				}
			}]
			""";

		// Test: both members should be added
		Group result = JsonPatchUtils.apply(myFhirContext, group, patchBody);

		// Verify
		assertThat(result.getMember()).hasSize(2);
		assertThat(result.getMember().get(0).getEntity().getReference()).isEqualTo("Patient/123");
		assertThat(result.getMember().get(0).getInactive()).isFalse();
		assertThat(result.getMember().get(1).getEntity().getReference()).isEqualTo("Patient/456");
		assertThat(result.getMember().get(1).getInactive()).isTrue();
	}

	/**
	 * Returns a list of parameters for the
	 * patchApply_withValidParams_works test.
	 * <p>
	 * All inputs should assume an Appointment with the following references:
	 * * Patient/p1
	 * * Location/l1
	 * * Patient/p3
	 */
	static List<Arguments> patchParams() {
		List<Arguments> params = new ArrayList<>();

		// 1 - Appointment.participant.actor.reference.where(startsWith('Patient/')).first()
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");

			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(startsWith('Patient/')).first()"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p2", "Location/l1", "Patient/p3")));
		}

		// 2 - Appointment.participant.actor.where(reference.startsWith('Patient/')).first()
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");

			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.where(reference.startsWith('Patient/')).first()"));
			comp.addPart().setName("value").setValue(new Reference("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/P2", List.of("Patient/p2", "Location/l1", "Patient/p3")));
		}

		// 3 - Appointment.participant.actor.where(reference.startsWith('Patient/'))[0]
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");

			comp.addPart().setName("type").setValue(new CodeType("replace"));
			// should act like "first"
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.where(reference.startsWith('Patient/'))[0]"));
			comp.addPart().setName("value").setValue(new Reference("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p2", "Location/l1", "Patient/p3")));
		}

		// 4 - Appointment.participant.actor.where(reference.startsWith('Patient/'))[1]
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");

			comp.addPart().setName("type").setValue(new CodeType("replace"));
			// should act like "first"
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.where(reference.startsWith('Patient/'))[1]"));
			comp.addPart().setName("value").setValue(new Reference("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p1", "Location/l1", "Patient/p2")));
		}

		// 5 - Appointment.participant.actor.reference.where(startsWith('Patient/')).last()
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");
			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(startsWith('Patient/')).last()"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p1", "Location/l1", "Patient/p2")));
		}

		// 6 - Appointment.participant.actor.reference.where(endsWith('Patient/p1')).single()
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");
			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(endsWith('Patient/p1')).single()"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p3", "Location/l1", "Patient/p2")));
		}

		// 7 - Appointment.participant.actor.reference.where(startsWith('Patient/')).tail()
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");
			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(startsWith('Patient/')).tail()"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			// tail should be the same as replacing everything (that matches Patient/) except Patient/p1
			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p1", "Location/l1", "Patient/p2")));
		}

		// 8 - Appointment.participant.actor.reference.where(startsWith('Patient/')).skip(1)
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");
			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(startsWith('Patient/')).skip(1)"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			// skip should skip the first value that matches "Patient" and replace it (ie, skip Patient/p1 and replace Patient/p3)
			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p1", "Location/l1", "Patient/p2")));
		}

		// 9 - Appointment.participant.actor.reference.where(startsWith('Patient/')).take(1)
		{
			Parameters parameters = new Parameters();
			Parameters.ParametersParameterComponent comp = parameters.addParameter()
				.setName("operation");
			comp.addPart().setName("type").setValue(new CodeType("replace"));
			comp.addPart().setName("path").setValue(new StringType("Appointment.participant.actor.reference.where(startsWith('Patient/')).take(1)"));
			comp.addPart().setName("value").setValue(new StringType("Patient/p2"));

			// take should grab the first value that matches "Patient" (ie, take should grab Patient/p1 and not Patient/p3)
			params.add(Arguments.of(parameters, "Patient/p2", List.of("Patient/p3", "Location/l1", "Patient/p2")));
		}

		return params;
	}

	@Test
	void testAdd_R5EncounterLocation_WithInvalidSubFieldName_ThrowsInvalidRequestException() {
		Encounter encounter = buildR5EncounterWithLocation();

		org.hl7.fhir.r5.model.Parameters parameters = buildR5EncounterLocationAddPatch("physicalType");

		assertThatThrownBy(() -> myR5Patch.apply(encounter, parameters))
				.isInstanceOf(InvalidRequestException.class)
				.hasMessageContaining("HAPI-2930")
				.hasMessageContaining("physicalType");
	}

	@Test
	void testAdd_R5EncounterLocation_WithValidSubFieldName_Succeeds() {
		Encounter encounter = buildR5EncounterWithLocation();

		org.hl7.fhir.r5.model.Parameters parameters = buildR5EncounterLocationAddPatch("form");

		myR5Patch.apply(encounter, parameters);
		assertThat(encounter.getLocation()).hasSize(2);
		assertThat(encounter.getLocation().get(1).getLocation().getReference()).isEqualTo("Location/loc-2");
		assertThat(encounter.getLocation().get(1).getForm().getCodingFirstRep().getCode()).isEqualTo("ro");
	}

	@Test
	void testReplace_R5EncounterLocation_WithInvalidSubFieldName_ThrowsInvalidRequestException() {
		Encounter encounter = buildR5EncounterWithLocation();

		// "physicalType" is the R4 name — renamed to "form" in R5, so getChildByName() returns null
		org.hl7.fhir.r5.model.Parameters parameters = buildR5EncounterLocationReplacePatch("physicalType");

		assertThatThrownBy(() -> myR5Patch.apply(encounter, parameters))
				.isInstanceOf(InvalidRequestException.class)
				.hasMessageContaining("HAPI-2930")
				.hasMessageContaining("physicalType")
				.hasMessageContaining("Encounter.location");
	}

	@Test
	void testReplace_R5EncounterLocation_WithValidSubFieldName_Succeeds() {
		Encounter encounter = buildR5EncounterWithLocation();

		org.hl7.fhir.r5.model.Parameters parameters = buildR5EncounterLocationReplacePatch("form");

		myR5Patch.apply(encounter, parameters);

		assertThat(encounter.getLocation()).hasSize(1);
		assertThat(encounter.getLocation().get(0).getLocation().getReference()).isEqualTo("Location/loc-2");
		assertThat(encounter.getLocation().get(0).getForm().getCodingFirstRep().getCode()).isEqualTo("ro");
	}

	private org.hl7.fhir.r5.model.Parameters buildR5EncounterLocationReplacePatch(String theSubFieldName) {
		@Language("JSON")
		String patchJson = """
			{
			  "resourceType": "Parameters",
			  "parameter": [{
			    "name": "operation",
			    "part": [
			      { "name": "type", "valueCode": "replace" },
			      { "name": "path", "valueString": "Encounter.location" },
			      {
			        "name": "value",
			        "part": [
			          { "name": "location", "valueReference": { "reference": "Location/loc-2" } },
			          {
			            "name": "%s",
			            "valueCodeableConcept": {
			              "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/location-physical-type", "code": "ro" }]
			            }
			          }
			        ]
			      }
			    ]
			  }]
			}
			""".formatted(theSubFieldName);
		return myR5FhirContext.newJsonParser().parseResource(org.hl7.fhir.r5.model.Parameters.class, patchJson);
	}

	private org.hl7.fhir.r5.model.Parameters buildR5EncounterLocationAddPatch(String theSubFieldName) {
		@Language("JSON")
		String patchJson = """
			{
			  "resourceType": "Parameters",
			  "parameter": [{
			    "name": "operation",
			    "part": [
			      { "name": "type", "valueCode": "add" },
			      { "name": "path", "valueString": "Encounter" },
			      { "name": "name", "valueString": "location" },
			      {
			        "name": "value",
			        "part": [
			          { "name": "location", "valueReference": { "reference": "Location/loc-2" } },
			          {
			            "name": "%s",
			            "valueCodeableConcept": {
			              "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/location-physical-type", "code": "ro" }]
			            }
			          }
			        ]
			      }
			    ]
			  }]
			}
			""".formatted(theSubFieldName);
		return myR5FhirContext.newJsonParser().parseResource(org.hl7.fhir.r5.model.Parameters.class, patchJson);
	}

	private Encounter buildR5EncounterWithLocation() {
		Encounter encounter = new Encounter();
		encounter.setId("Encounter/test-enc");
		encounter.addLocation().setLocation(new org.hl7.fhir.r5.model.Reference("Location/loc-1"));
		return encounter;
	}

}
