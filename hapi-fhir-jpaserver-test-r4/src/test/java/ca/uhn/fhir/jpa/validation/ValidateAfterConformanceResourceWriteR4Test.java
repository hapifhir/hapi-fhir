package ca.uhn.fhir.jpa.validation;

import ca.uhn.fhir.context.support.ConceptValidationOptions;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.test.BaseJpaR4Test;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.api.PatchTypeEnum;
import ca.uhn.fhir.rest.api.ValidationModeEnum;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.ElementDefinition;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Each test caches a validation answer, writes a {@literal ValueSet}, {@literal CodeSystem} or
 * {@literal StructureDefinition}, then asks again.
 * Tests here turn pre-expansion off, because the pre-expansion job clears the cache when it finishes and could
 * hide a stale cached answer.
 */
// Created by Claude Opus 5.5
public class ValidateAfterConformanceResourceWriteR4Test extends BaseJpaR4Test {

	private static final String CS_URL = "http://example.org/fhir/CodeSystem/colour";
	private static final String VS_URL = "http://example.org/fhir/ValueSet/colour";
	private static final String PROFILE_URL = "http://example.org/fhir/StructureDefinition/ColourObservation";
	private static final String NOTE_PROFILE_URL = "http://example.org/fhir/StructureDefinition/NoteObservation";
	private static final String NOTE_PROFILE_ID = "note-observation";
	private static final String CS_ID = "colour-cs";
	private static final String VS_ID = "colour-vs";

	@BeforeEach
	void beforeDisablePreExpansion() {
		myStorageSettings.setPreExpandValueSets(false);
	}

	@AfterEach
	void afterRestorePreExpansion() {
		myStorageSettings.setPreExpandValueSets(new JpaStorageSettings().isPreExpandValueSets());
	}

	@Test
	void validateCode_valueSetUpdatedToSwapItsCode_answersFromTheNewContent() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncluding("a");
		assertThat(isValidInValueSet("a")).isTrue();
		assertThat(isValidInValueSet("b")).isFalse();

		// Test
		storeValueSetIncluding("b");

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
		assertThat(isValidInValueSet("b")).isTrue();
	}

	@Test
	void validateCode_valueSetUpdatedInATransaction_answersFromTheNewContent() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncluding("a");
		assertThat(isValidInValueSet("a")).isTrue();
		assertThat(isValidInValueSet("b")).isFalse();

		// Test
		Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
		transaction
				.addEntry()
				.setResource(valueSetIncluding("b"))
				.getRequest()
				.setMethod(Bundle.HTTPVerb.PUT)
				.setUrl("ValueSet/" + VS_ID);
		mySystemDao.transaction(mySrd, transaction);
		myTerminologyDeferredStorageSvc.saveAllDeferred();

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
		assertThat(isValidInValueSet("b")).isTrue();
	}

	@Test
	void validateCode_valueSetPatchedToSwapItsCode_answersFromTheNewContent() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncluding("a");
		assertThat(isValidInValueSet("a")).isTrue();
		assertThat(isValidInValueSet("b")).isFalse();

		// Test
		String patch = "[{\"op\":\"replace\",\"path\":\"/compose/include/0/concept/0/code\",\"value\":\"b\"}]";
		myValueSetDao.patch(new IdType("ValueSet", VS_ID), null, PatchTypeEnum.JSON_PATCH, patch, null, mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
		assertThat(isValidInValueSet("b")).isTrue();
	}

	@Test
	void validateCode_valueSetCreatedAfterItsUrlWasAskedFor_answersFromTheNewValueSet() {
		// Setup: the pre-expansion job start looks the new ValueSet up, so a cached "not found" fails the create
		myStorageSettings.setPreExpandValueSets(true);
		storeCodeSystem("a", "b");
		assertThat(isValidInValueSet("a")).isFalse();

		// Test
		storeValueSetIncluding("a");

		// Verify
		assertThat(isValidInValueSet("a")).isTrue();
	}

	@Test
	void validateCode_valueSetDeleted_isNotValid() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncluding("a");
		assertThat(isValidInValueSet("a")).isTrue();

		// Test
		myValueSetDao.delete(new ValueSet().setId(VS_ID).getIdElement(), mySrd);

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
	}

	@Test
	void validateCode_codeSystemCreatedAfterItsUrlWasAskedFor_answersFromTheNewCodeSystem() {
		// Setup: the CodeSystem is not stored yet
		storeValueSetIncludingTheWholeCodeSystem();
		assertThat(isValidInValueSet("a")).isFalse();

		// Test
		storeCodeSystem("a", "b");

		// Verify
		assertThat(isValidInValueSet("a")).isTrue();
	}

	@Test
	void validateCode_codeSystemUpdatedToSwapACode_answersFromTheNewContent() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncludingTheWholeCodeSystem();
		assertThat(isValidInValueSet("a")).isTrue();
		assertThat(isValidInValueSet("c")).isFalse();

		// Test
		storeCodeSystem("b", "c");

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
		assertThat(isValidInValueSet("c")).isTrue();
	}

	@Test
	void validateCode_codeSystemDeleted_isNotValid() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncludingTheWholeCodeSystem();
		assertThat(isValidInValueSet("a")).isTrue();

		// Test
		myCodeSystemDao.delete(new CodeSystem().setId(CS_ID).getIdElement(), mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();

		// Verify
		assertThat(isValidInValueSet("a")).isFalse();
	}

	@Test
	void validate_valueSetOfARequiredBindingUpdatedToSwapItsCode_answersFromTheNewContent() {
		// Setup
		storeCodeSystem("a", "b");
		storeValueSetIncluding("a");
		createProfileBoundTo(VS_URL);
		assertHasNoErrors(validateObservationWithCode("a"));
		assertHasErrors(validateObservationWithCode("b"));

		// Test
		storeValueSetIncluding("b");

		// Verify
		assertHasErrors(validateObservationWithCode("a"));
		assertHasNoErrors(validateObservationWithCode("b"));
	}

	/**
	 * A {@literal PUT} that makes {@literal Observation.note} required is applied to the next validation.
	 */
	@Test
	void validate_profileUpdated_usesNewProfile() {
		//set up
		storeNoteProfile(false);
		assertHasNoErrors(validateObservationWithoutNote());

		//execute
		storeNoteProfile(true);

		//validate
		assertHasMissingNoteError(validateObservationWithoutNote());
	}

	/**
	 * A {@literal PATCH} that makes {@literal Observation.note} required is applied to the next validation.
	 */
	@Test
	void validate_profilePatched_usesNewProfile() {
		//set up
		storeNoteProfile(false);
		assertHasNoErrors(validateObservationWithoutNote());

		//execute
		String patch = "[{\"op\":\"add\",\"path\":\"/differential/element/-\","
				+ "\"value\":{\"id\":\"Observation.note\",\"path\":\"Observation.note\",\"min\":1}}]";
		myStructureDefinitionDao.patch(
				new IdType("StructureDefinition", NOTE_PROFILE_ID), null, PatchTypeEnum.JSON_PATCH, patch, null, mySrd);

		//validate
		assertHasMissingNoteError(validateObservationWithoutNote());
	}

	/**
	 * After a {@literal DELETE}, the next validation reports the profile as unknown instead of using the cached copy.
	 */
	@Test
	void validate_profileDeleted_reportsUnknownProfile() {
		//set up
		storeNoteProfile(false);
		assertHasNoErrors(validateObservationWithoutNote());

		//execute
		myStructureDefinitionDao.delete(new IdType("StructureDefinition", NOTE_PROFILE_ID), mySrd);

		//validate
		OperationOutcome outcome = validateObservationWithoutNote();
		assertThat(outcome.getIssue())
				.as(() -> myFhirContext.newJsonParser().encodeResourceToString(outcome))
				.anyMatch(issue -> issue.getDiagnostics()
						.contains("Profile reference '" + NOTE_PROFILE_URL
								+ "' has not been checked because it could not be found"));
	}

	/**
	 * The cache must be cleared after the write commits, not before. A {@literal PUT} inside a FHIR transaction
	 * makes {@literal Observation.note} required; just before the transaction commits, another thread validates
	 * and caches the old profile. The first validation after the commit must still use the new profile.
	 */
	@Test
	void validate_profileLoadedBeforeUpdateCommits_usesNewProfile() {
		//set up
		storeNoteProfile(false);
		assertHasNoErrors(validateObservationWithoutNote());
		ValidateBeforeCommitInterceptor interceptor = new ValidateBeforeCommitInterceptor();
		registerInterceptor(interceptor);

		//execute
		Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
		transaction
				.addEntry()
				.setResource(noteProfile(true))
				.getRequest()
				.setMethod(Bundle.HTTPVerb.PUT)
				.setUrl("StructureDefinition/" + NOTE_PROFILE_ID);
		mySystemDao.transaction(mySrd, transaction);

		//validate
		assertThat(interceptor.getOutcomeBeforeCommit())
				.as("a validation before the commit sees the old profile")
				.isNotNull();
		assertHasNoErrors(interceptor.getOutcomeBeforeCommit());
		assertHasMissingNoteError(validateObservationWithoutNote());
	}

	private void storeCodeSystem(String... theCodes) {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setId(CS_ID);
		codeSystem.setUrl(CS_URL);
		codeSystem.setStatus(Enumerations.PublicationStatus.ACTIVE);
		codeSystem.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		for (String code : theCodes) {
			codeSystem.addConcept().setCode(code).setDisplay(code);
		}
		myCodeSystemDao.update(codeSystem, mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
	}

	private void storeValueSetIncluding(String theCode) {
		myValueSetDao.update(valueSetIncluding(theCode), mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
	}

	private void storeValueSetIncludingTheWholeCodeSystem() {
		ValueSet valueSet = newValueSet();
		valueSet.getCompose().addInclude().setSystem(CS_URL);
		myValueSetDao.update(valueSet, mySrd);
		myTerminologyDeferredStorageSvc.saveAllDeferred();
	}

	private ValueSet valueSetIncluding(String theCode) {
		ValueSet valueSet = newValueSet();
		valueSet.getCompose().addInclude().setSystem(CS_URL).addConcept().setCode(theCode);
		return valueSet;
	}

	private ValueSet newValueSet() {
		ValueSet valueSet = new ValueSet();
		valueSet.setId(VS_ID);
		valueSet.setUrl(VS_URL);
		valueSet.setStatus(Enumerations.PublicationStatus.ACTIVE);
		return valueSet;
	}

	private boolean isValidInValueSet(String theCode) {
		IValidationSupport.CodeValidationResult result = myValidationSupport.validateCode(
				new ValidationSupportContext(myValidationSupport),
				new ConceptValidationOptions(),
				CS_URL,
				theCode,
				null,
				VS_URL);
		return result != null && result.isOk();
	}

	private void createProfileBoundTo(String theValueSetUrl) {
		StructureDefinition profile = new StructureDefinition();
		profile.setUrl(PROFILE_URL);
		profile.setName("ColourObservation");
		profile.setStatus(Enumerations.PublicationStatus.ACTIVE);
		profile.setFhirVersion(Enumerations.FHIRVersion._4_0_1);
		profile.setKind(StructureDefinition.StructureDefinitionKind.RESOURCE);
		profile.setAbstract(false);
		profile.setType("Observation");
		profile.setBaseDefinition("http://hl7.org/fhir/StructureDefinition/Observation");
		profile.setDerivation(StructureDefinition.TypeDerivationRule.CONSTRAINT);

		ElementDefinition root = profile.getDifferential().addElement();
		root.setId("Observation");
		root.setPath("Observation");

		ElementDefinition code = profile.getDifferential().addElement();
		code.setId("Observation.code");
		code.setPath("Observation.code");
		code.getBinding().setStrength(Enumerations.BindingStrength.REQUIRED).setValueSet(theValueSetUrl);

		myStructureDefinitionDao.create(profile, mySrd);
	}

	private OperationOutcome validateObservationWithCode(String theCode) {
		Observation observation = new Observation();
		observation.getMeta().addProfile(PROFILE_URL);
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.getCode().addCoding().setSystem(CS_URL).setCode(theCode).setDisplay(theCode);
		return validate(observation);
	}

	private void storeNoteProfile(boolean theNoteRequired) {
		myStructureDefinitionDao.update(noteProfile(theNoteRequired), mySrd);
	}

	private StructureDefinition noteProfile(boolean theNoteRequired) {
		StructureDefinition profile = new StructureDefinition();
		profile.setId(NOTE_PROFILE_ID);
		profile.setUrl(NOTE_PROFILE_URL);
		profile.setName("NoteObservation");
		profile.setStatus(Enumerations.PublicationStatus.ACTIVE);
		profile.setFhirVersion(Enumerations.FHIRVersion._4_0_1);
		profile.setKind(StructureDefinition.StructureDefinitionKind.RESOURCE);
		profile.setAbstract(false);
		profile.setType("Observation");
		profile.setBaseDefinition("http://hl7.org/fhir/StructureDefinition/Observation");
		profile.setDerivation(StructureDefinition.TypeDerivationRule.CONSTRAINT);

		ElementDefinition root = profile.getDifferential().addElement();
		root.setId("Observation");
		root.setPath("Observation");

		if (theNoteRequired) {
			ElementDefinition note = profile.getDifferential().addElement();
			note.setId("Observation.note");
			note.setPath("Observation.note");
			note.setMin(1);
		}
		return profile;
	}

	private OperationOutcome validateObservationWithoutNote() {
		Observation observation = new Observation();
		observation.getMeta().addProfile(NOTE_PROFILE_URL);
		observation.setStatus(Observation.ObservationStatus.FINAL);
		observation.getCode().setText("colour");
		return validate(observation);
	}

	private void assertHasMissingNoteError(OperationOutcome theOutcome) {
		assertThat(theOutcome.getIssue())
				.as(() -> myFhirContext.newJsonParser().encodeResourceToString(theOutcome))
				.anyMatch(issue -> issue.getSeverity() == OperationOutcome.IssueSeverity.ERROR
						&& issue.getDiagnostics().contains("Observation.note")
						&& issue.getDiagnostics().contains("minimum required = 1"));
	}

	private OperationOutcome validate(Observation theObservation) {
		try {
			MethodOutcome outcome =
					myObservationDao.validate(theObservation, null, null, null, ValidationModeEnum.CREATE, null, mySrd);
			return (OperationOutcome) outcome.getOperationOutcome();
		} catch (PreconditionFailedException e) {
			return (OperationOutcome) e.getOperationOutcome();
		}
	}

	/**
	 * Validates an {@literal Observation} without a note on another thread just before the write transaction
	 * commits, so that validation reads the profile as it was before the write.
	 */
	private class ValidateBeforeCommitInterceptor {

		private OperationOutcome myOutcomeBeforeCommit;

		@Hook(Pointcut.STORAGE_PRECOMMIT_RESOURCE_UPDATED)
		public void registerValidationBeforeCommit() {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void beforeCommit(boolean theReadOnly) {
					ExecutorService executor = Executors.newSingleThreadExecutor();
					try {
						myOutcomeBeforeCommit = executor.submit(ValidateAfterConformanceResourceWriteR4Test.this
										::validateObservationWithoutNote)
								.get(30, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(e);
					} catch (ExecutionException | TimeoutException e) {
						throw new IllegalStateException(e);
					} finally {
						executor.shutdownNow();
					}
				}
			});
		}

		OperationOutcome getOutcomeBeforeCommit() {
			return myOutcomeBeforeCommit;
		}
	}
}
