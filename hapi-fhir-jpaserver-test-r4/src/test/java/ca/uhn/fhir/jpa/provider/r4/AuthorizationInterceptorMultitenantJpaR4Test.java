package ca.uhn.fhir.jpa.provider.r4;

import static org.junit.jupiter.api.Assertions.assertEquals;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.merge.MergeProvenanceGroupWriteInterceptor;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.interceptor.auth.IAuthRule;
import ca.uhn.fhir.rest.server.interceptor.auth.RuleBuilder;
import ca.uhn.fhir.rest.server.provider.ProviderConstants;
import ca.uhn.fhir.test.utilities.ITestDataBuilder;
import ca.uhn.fhir.util.HapiExtensions;
import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import jakarta.annotation.Nullable;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static ca.uhn.fhir.jpa.config.r4.FhirContextR4Config.DEFAULT_PRESERVE_VERSION_REFS_R4_AND_LATER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("Duplicates")
public class AuthorizationInterceptorMultitenantJpaR4Test extends BaseMultitenantResourceProviderR4Test implements ITestDataBuilder {

	private static final Logger ourLog = LoggerFactory.getLogger(AuthorizationInterceptorMultitenantJpaR4Test.class);

	@Autowired
	private MergeProvenanceGroupWriteInterceptor myMergeProvenanceGroupWriteInterceptor;

	@Test
	public void testCreateInTenant_Allowed() {
		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().create().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		IIdType idA = createPatient(withTenant(TENANT_A), withActiveTrue());

		runInTransaction(() -> {
			Optional<ResourceTable> patient = myResourceTableDao.findById(idA.getIdPartAsLong());
			assertTrue(patient.isPresent());
		});
	}

	@Test
	public void testCreateInTenant_Blocked() {
		createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType idB = createPatient(withTenant(TENANT_B), withActiveFalse());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().create().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_B);
		try {
			myClient.read().resource(Patient.class).withId(idB).execute();
			fail();
		} catch (ForbiddenOperationException e) {
			// good
		}
	}

	@Test
	public void testReadInTenant_Allowed() {
		IIdType idA = createPatient(withTenant(TENANT_A), withActiveTrue());
		createPatient(withTenant(TENANT_B), withActiveFalse());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_A);
		Patient p = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(p.getActive());
	}

	@Test
	public void testReadInTenant_Blocked() {
		createPatient(withTenant(TENANT_A), withActiveTrue());
		IIdType idB = createPatient(withTenant(TENANT_B), withActiveFalse());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_B);
		try {
			myClient.read().resource(Patient.class).withId(idB).execute();
			fail();
		} catch (ForbiddenOperationException e) {
			// good
		}
	}

	@Test
	public void testReadInDefaultTenant_Allowed() {
		IIdType idA = createPatient(withTenant("DEFAULT"), withActiveTrue());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds("DEFAULT")
			.build());

		myTenantClientInterceptor.setTenantId("DEFAULT");
		Patient p = myClient.read().resource(Patient.class).withId(idA).execute();
		assertTrue(p.getActive());
	}

	@Test
	public void testReadInDefaultTenant_Blocked() {
		IIdType idA = createPatient(withTenant(TENANT_A), withActiveTrue());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds("DEFAULT")
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_A);
		try {
			myClient.read().resource(Patient.class).withId(idA).execute();
			fail();
		} catch (ForbiddenOperationException e) {
			// good
		}
	}

	@Test
	public void testReadAcrossTenants_Allowed() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		IIdType patientId = createPatient(withTenant(TENANT_A), withActiveTrue()).toUnqualifiedVersionless();
		IIdType id = createObservation(withTenant(TENANT_B)).toUnqualifiedVersionless();

		Observation obs = myClient.read().resource(Observation.class).withId(id).execute();
		obs.setSubject(new Reference(patientId));
		myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
		myClient.update().resource(obs).execute();

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A, TENANT_B)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_B);

		Bundle output = myClient
			.search()
			.forResource("Observation")
			.include(IBaseResource.INCLUDE_ALL)
			.returnBundle(Bundle.class)
			.execute();
		assertThat(output.getEntry()).hasSize(2);
	}

	@Test
	public void testReadAcrossTenants_Blocked() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		IIdType patientId = createPatient(withTenant(TENANT_A), withActiveTrue()).toUnqualifiedVersionless();
		IIdType id = createObservation(withTenant(TENANT_B)).toUnqualifiedVersionless();

		Observation obs = myClient.read().resource(Observation.class).withId(id).execute();
		obs.setSubject(new Reference(patientId));
		myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
		myClient.update().resource(obs).execute();

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_B);

		try {
			myClient
				.search()
				.forResource("Observation")
				.include(IBaseResource.INCLUDE_ALL)
				.returnBundle(Bundle.class)
				.execute();
			fail();
		} catch (ForbiddenOperationException e) {
			// good
		}
	}

	@Test
	public void testSearchPagingAcrossTenants_Blocked() {
		myPartitionSettings.setAllowReferencesAcrossPartitions(PartitionSettings.CrossPartitionReferenceMode.ALLOWED_UNQUALIFIED);

		// Create 9 Observations: 1-8 have no subject, 9 has a subject in a different tenant
		IIdType patientIdA = createPatient(withTenant(TENANT_A), withActiveTrue()).toUnqualifiedVersionless();
		IIdType patientIdB = createPatient(withTenant(TENANT_B), withActiveTrue()).toUnqualifiedVersionless();
		List<IIdType> observationIds = Lists.newArrayList();
		for (int i = 1; i <= 9; i++) {
			IIdType subject = i == 9 ? patientIdB : patientIdA;
			IIdType id = createObservation(withTenant(TENANT_A), withIdentifier("foo" + i, "val" + i), withStatus("final")).toUnqualifiedVersionless();
			observationIds.add(id);

			Observation obs = myClient.read().resource(Observation.class).withId(id).execute();
			obs.setSubject(new Reference(subject));
			myTenantClientInterceptor.setTenantId(ProviderConstants.ALL_PARTITIONS_TENANT_NAME);
			myClient.update().resource(obs).execute();
		}

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_A);

		// Search and fetch the first 3
		Bundle bundle = myClient
			.search()
			.forResource("Observation")
			.include(IBaseResource.INCLUDE_ALL)
			.sort().ascending(Observation.IDENTIFIER)
			.returnBundle(Bundle.class)
			.count(3)
			.execute();
		ourLog.debug(myFhirContext.newJsonParser().setPrettyPrint(true).setEncodeElements(Sets.newHashSet("Bundle.link")).encodeResourceToString(bundle));
		assertThat(toUnqualifiedVersionlessIds(bundle)).as(toUnqualifiedVersionlessIds(bundle).toString()).containsExactly(observationIds.get(0), observationIds.get(1), observationIds.get(2), patientIdA);

		// Fetch the next 3
		bundle = myClient
			.loadPage()
			.next(bundle)
			.execute();
		ourLog.debug(myFhirContext.newJsonParser().setPrettyPrint(true).setEncodeElements(Sets.newHashSet("Bundle.link")).encodeResourceToString(bundle));
		assertThat(toUnqualifiedVersionlessIds(bundle)).as(toUnqualifiedVersionlessIds(bundle).toString()).containsExactly(observationIds.get(3), observationIds.get(4), observationIds.get(5), patientIdA);

		// Fetch the next 3 - This should fail as the last observation has a cross-partition reference
		try {
			bundle = myClient
				.loadPage()
				.next(bundle)
				.execute();
			fail();
		} catch (ForbiddenOperationException e) {
			// good
		}
	}

	@Test
	public void testPaginNextUrl_Blocked() {
		// We're going to create 4 patients, then request all patients, giving us two pages of results
		myPagingProvider.setMaximumPageSize(2);

		createPatient(withTenant(TENANT_A), withActiveTrue());
		createPatient(withTenant(TENANT_A), withActiveTrue());
		createPatient(withTenant(TENANT_A), withActiveTrue());
		createPatient(withTenant(TENANT_A), withActiveTrue());

		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_A)
			.build());

		myTenantClientInterceptor.setTenantId(TENANT_A);

		Bundle patientBundle = myClient
			.search()
			.forResource("Patient")
			.include(Observation.INCLUDE_ALL)
			.returnBundle(Bundle.class)
			.execute();

		assertTrue(patientBundle.hasLink());
		assertTrue(patientBundle.getLink().stream().anyMatch(link -> link.hasRelation() && link.getRelation().equals("next")));
		String nextLink = patientBundle.getLink().stream().filter(link -> link.hasRelation() && link.getRelation().equals("next")).findFirst().get().getUrl();
		assertThat(nextLink).isNotBlank();

		// Now come in as an imposter from a diff tenant with a stolen next link
		// Request as a user with only access to TENANT_B
		setupAuthorizationInterceptorWithRules(() -> new RuleBuilder()
			.allow().read().allResources().withAnyId().forTenantIds(TENANT_B)
			.build());

		try {
			Bundle resp2 = myClient.search().byUrl(nextLink).returnBundle(Bundle.class).execute();
			fail();
		} catch (ForbiddenOperationException e) {
			assertEquals("HTTP 403 Forbidden: HAPI-0334: Access denied by default policy (no applicable rules)", e.getMessage());
		}
	}

	/**
	 * Security tests for {@code $hapi.fhir.undo-merge} with grouped (partition-aware) merge Provenances.
	 *
	 * <p>A grouped member Provenance names the partition its changes are restored in, in its
	 * {@link HapiExtensions#EXT_PROVENANCE_GROUP} extension. A client that may write Provenance can create such
	 * Provenances itself. These tests check that such Provenances can no longer be written, and that the undo
	 * doesn't trust the partition or references a Provenance written before that, such as a forged one, names.
	 *
	 * <p>The attacker is a client confined to {@code TENANT-A}: an {@code AuthorizationInterceptor} scopes its rules
	 * to that tenant, and {@link TenantAOnlyPartitionInterceptor} refuses any other partition for non-system requests.
	 */
	// Created by Claude Opus 5.5
	@Nested
	class UndoMergeWithForgedProvenance {

		/**
		 * References starting with this prefix are treated as logical references, so they are stored without a
		 * referential integrity check. The undo-merge restorer still parses them into local resource IDs.
		 */
		private static final String LOGICAL_REFERENCE_PREFIX = "http://fhir.org/guides/argonaut/";

		private static final String MERGE_ACTIVITY_SYSTEM = "http://terminology.hl7.org/CodeSystem/iso-21089-lifecycle";
		private static final String MERGE_ACTIVITY_CODE = "merge";
		private static final String FORGED_GROUP_ID = "merge|Patient|forged";
		private static final int UNKNOWN_PARTITION_ID = 77;

		private final TenantAOnlyPartitionInterceptor myTenantAOnlyPartitionInterceptor =
			new TenantAOnlyPartitionInterceptor();

		private IIdType myTargetPatientId;
		private IIdType mySourcePatientId;

		@BeforeEach
		void beforeUndoMerge() {
			myFhirContext.getParserOptions().setDontStripVersionsFromReferencesAtPaths("Provenance.target");

			// the merge target and source live in the attacker's own partition
			myTargetPatientId = createPatientInTenant(TENANT_A);
			mySourcePatientId = createPatientInTenant(TENANT_A);
		}

		@AfterEach
		void afterUndoMerge() {
			myInterceptorRegistry.unregisterInterceptor(myTenantAOnlyPartitionInterceptor);
			myFhirContext.getParserOptions().setDontStripVersionsFromReferencesAtPaths(
				DEFAULT_PRESERVE_VERSION_REFS_R4_AND_LATER);
		}

		@Test
		void forgedProvenanceNamesAnotherTenantsPartition_doesNotDeleteThatTenantsResource() {
			// setup
			IIdType victimObservationId = createObservationInTenant(TENANT_B);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			storeForgedProvenancesWrittenBeforeTheFix(TENANT_B_ID, logicalReference(victimObservationId, 1));

			// execute & verify
			assertThatThrownBy(this::callUndoMergeAsCaller).isInstanceOf(ForbiddenOperationException.class);
			assertThat(observationExistsInPartition(victimObservationId, TENANT_B_ID))
				.as("the other tenant's Observation must not be deleted")
				.isTrue();
		}

		@Test
		void forgedProvenanceNamesAnotherTenantsPartition_doesNotRevealThatTenantsResourceVersion() {
			// setup
			IIdType victimObservationId = createObservationInTenant(TENANT_B);
			updateObservationInTenant(victimObservationId, TENANT_B);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			// the recorded version (1) does not match the current version (2), so the restorer reports the mismatch
			storeForgedProvenancesWrittenBeforeTheFix(TENANT_B_ID, logicalReference(victimObservationId, 1));

			// execute & verify
			assertThatThrownBy(this::callUndoMergeAsCaller)
				.isInstanceOfSatisfying(ForbiddenOperationException.class, e -> assertThat(e.getResponseBody())
					.as("the response must not reveal anything about the other tenant's Observation")
					.doesNotContain(victimObservationId.getIdPart()));
		}

		@Test
		void forgedProvenanceNamesUnknownPartition_isRefusedLikeAForbiddenPartition() {
			// setup
			IIdType anyObservationId = createObservationInTenant(TENANT_B);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			storeForgedProvenancesWrittenBeforeTheFix(UNKNOWN_PARTITION_ID, logicalReference(anyObservationId, 1));

			// execute & verify
			// answering differently for an unknown partition would let the caller enumerate partition IDs
			assertThatThrownBy(this::callUndoMergeAsCaller)
				.isInstanceOfSatisfying(ForbiddenOperationException.class, e -> assertThat(e.getResponseBody())
					// as a whole number, so resource IDs such as 1077 don't match
					.doesNotContainPattern("\\b" + UNKNOWN_PARTITION_ID + "\\b"));
		}

		@Test
		void forgedProvenanceWithAReferenceThatHasABaseUrl_isRefused() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			// the restorer must not turn the logical reference into the local Observation it resembles
			storeForgedProvenancesWrittenBeforeTheFix(TENANT_A_ID, logicalReference(ownObservationId, 1));

			// execute & verify
			assertThatThrownBy(this::callUndoMergeAsCaller)
				.isInstanceOfSatisfying(InvalidRequestException.class, e -> assertThat(e.getResponseBody())
					.contains("HAPI-3104"));
			assertThat(observationExistsInPartition(ownObservationId, TENANT_A_ID))
				.as("the Observation must not be deleted")
				.isTrue();
		}

		@Test
		void forgedProvenanceWithAReferenceThatHasABaseUrl_isRefusedBeforeAnythingIsRestored() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			updateObservationInTenant(ownObservationId, TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			// the "delete" member is undone first, and its version (1) doesn't match the current one (2); the
			// "create" member, undone last, has a reference with a base URL
			Provenance deleteMember = newMergeProvenance(FORGED_GROUP_ID + ";partition=" + TENANT_A_ID + ";changeType=delete");
			deleteMember.addTarget(new Reference(localReference(ownObservationId, 1)));
			Provenance createMember = newMergeProvenance(FORGED_GROUP_ID + ";partition=" + TENANT_A_ID + ";changeType=create");
			createMember.addTarget(new Reference(logicalReference(ownObservationId, 2)));
			storeForgedProvenancesWrittenBeforeTheFix(
				List.of(newMergeProvenance(FORGED_GROUP_ID), deleteMember, createMember));

			// execute & verify
			// the base URL is refused up front, before the first member's restore runs into the version mismatch
			assertThatThrownBy(this::callUndoMergeAsCaller)
				.isInstanceOfSatisfying(InvalidRequestException.class, e -> assertThat(e.getResponseBody())
					.contains("HAPI-3104"));
		}

		@Test
		void forgingGroupedMergeProvenancesInOwnPartition_isRefused() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			assertThatThrownBy(() -> myClient.delete().resourceById(ownObservationId).execute())
				.as("precondition: the caller may not delete the Observation directly")
				.isInstanceOf(ForbiddenOperationException.class);

			// execute & verify
			for (Provenance forged : newForgedProvenances(TENANT_A_ID, localReference(ownObservationId, 1))) {
				assertThatThrownBy(() -> myClient.create().resource(forged).execute())
					.isInstanceOf(ForbiddenOperationException.class)
					.hasMessageContaining("HAPI-3105");
			}
			assertThatThrownBy(this::callUndoMergeAsCaller)
				.as("no merge Provenance was stored, so there is nothing to undo")
				.isInstanceOf(ResourceNotFoundException.class);
			assertThat(observationExistsInPartition(ownObservationId, TENANT_A_ID))
				.as("the undo must not delete a resource the caller cannot delete directly")
				.isTrue();
		}

		@Test
		void forgedProvenanceWrittenBeforeTheFixInOwnPartition_doesNotDeleteWithoutADeleteGrant() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			// a plain local reference in the caller's own partition passes the partition and base URL checks
			storeForgedProvenancesWrittenBeforeTheFix(TENANT_A_ID, localReference(ownObservationId, 1));

			// execute & verify
			assertThatThrownBy(this::callUndoMergeAsCaller).isInstanceOf(ForbiddenOperationException.class);
			assertThat(observationExistsInPartition(ownObservationId, TENANT_A_ID))
				.as("the undo must not delete a resource the caller cannot delete directly")
				.isTrue();
		}

		@Test
		void forgedProvenanceWithALeadingZeroVersion_doesNotDeleteWithoutADeleteGrant() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			// the restore reads "01" as version 1, so the delete check must too
			storeForgedProvenancesWrittenBeforeTheFix(
				TENANT_A_ID, ownObservationId.toUnqualifiedVersionless().getValue() + "/_history/01");

			// execute & verify
			assertThatThrownBy(this::callUndoMergeAsCaller).isInstanceOf(ForbiddenOperationException.class);
			assertThat(observationExistsInPartition(ownObservationId, TENANT_A_ID))
				.as("the undo must not delete a resource the caller cannot delete directly")
				.isTrue();
		}

		@Test
		void groupedProvenanceInOwnPartition_deletesWithADeleteGrant() {
			// setup
			IIdType ownObservationId = createObservationInTenant(TENANT_A);
			confineCallerToTenantA(rulesForTenantAWithDeleteGrant());
			storeForgedProvenancesWrittenBeforeTheFix(TENANT_A_ID, localReference(ownObservationId, 1));

			// execute
			callUndoMergeAsCaller();

			// verify
			assertThat(observationExistsInPartition(ownObservationId, TENANT_A_ID))
				.as("the caller may delete the Observation, so the undo deletes it")
				.isFalse();
		}

		@Test
		void updatingAProvenanceToAddTheGroupExtension_isRefused() {
			// setup
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			Provenance provenance = newMergeProvenance(null);
			provenance.setId(myClient.create().resource(provenance).execute().getId().toUnqualifiedVersionless());
			provenance.addExtension(HapiExtensions.EXT_PROVENANCE_GROUP, new StringType(FORGED_GROUP_ID));

			// execute & verify
			assertThatThrownBy(() -> myClient.update().resource(provenance).execute())
				.isInstanceOf(ForbiddenOperationException.class)
				.hasMessageContaining("HAPI-3105");
		}

		@Test
		void updatingAGroupedMergeProvenance_isRefused() {
			// setup
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			Provenance stored = storeForgedProvenancesWrittenBeforeTheFix(TENANT_A_ID, null).get(0);
			Provenance provenance = newMergeProvenance(null);
			provenance.setId(stored.getIdElement().toUnqualifiedVersionless());

			// execute & verify
			// even removing the extension changes a record that undo-merge relies on
			assertThatThrownBy(() -> myClient.update().resource(provenance).execute())
				.isInstanceOf(ForbiddenOperationException.class)
				.hasMessageContaining("HAPI-3105");
		}

		@Test
		void patchingTheGroupExtensionOntoAProvenance_isRefused() {
			// setup
			confineCallerToTenantA(rulesForTenantAWithoutDeleteGrant());
			IIdType provenanceId = myClient.create()
				.resource(newMergeProvenance(null))
				.execute()
				.getId()
				.toUnqualifiedVersionless();
			String patch = "[{\"op\": \"add\", \"path\": \"/extension\", \"value\": [{\"url\": \""
				+ HapiExtensions.EXT_PROVENANCE_GROUP + "\", \"valueString\": \"" + FORGED_GROUP_ID + "\"}]}]";

			// execute & verify
			assertThatThrownBy(() -> myClient.patch()
					.withBody(patch)
					.withId(provenanceId)
					.preferResponseType(Provenance.class)
					.execute())
				.isInstanceOf(ForbiddenOperationException.class)
				.hasMessageContaining("HAPI-3105");
		}

		@Test
		void systemRequestCreatingAGroupedMergeProvenance_isRefused() {
			// setup
			Provenance forged = newMergeProvenance(FORGED_GROUP_ID);
			SystemRequestDetails requestDetails =
				SystemRequestDetails.forRequestPartitionId(RequestPartitionId.fromPartitionId(TENANT_A_ID));

			// execute & verify
			// only the merge itself may write these, whoever the request comes from
			assertThatThrownBy(() -> myProvenanceDao.create(forged, requestDetails))
				.isInstanceOf(ForbiddenOperationException.class)
				.hasMessageContaining("HAPI-3105");
		}

		private IIdType createPatientInTenant(String theTenantId) {
			myTenantClientInterceptor.setTenantId(theTenantId);
			return myClient.create().resource(new Patient()).execute().getId().toUnqualifiedVersionless();
		}

		private IIdType createObservationInTenant(String theTenantId) {
			myTenantClientInterceptor.setTenantId(theTenantId);
			Observation observation = new Observation();
			observation.setStatus(Observation.ObservationStatus.FINAL);
			return myClient.create().resource(observation).execute().getId().toUnqualifiedVersionless();
		}

		private void updateObservationInTenant(IIdType theObservationId, String theTenantId) {
			myTenantClientInterceptor.setTenantId(theTenantId);
			Observation observation = new Observation();
			observation.setId(theObservationId);
			observation.setStatus(Observation.ObservationStatus.AMENDED);
			myClient.update().resource(observation).execute();
		}

		/**
		 * From here on, every client request goes to {@code TENANT-A} and is limited to the given rules and to
		 * the {@code TENANT-A} partition.
		 */
		private void confineCallerToTenantA(List<IAuthRule> theRules) {
			setupAuthorizationInterceptorWithRules(() -> theRules);
			myInterceptorRegistry.registerInterceptor(myTenantAOnlyPartitionInterceptor);
			myTenantClientInterceptor.setTenantId(TENANT_A);
		}

		private List<IAuthRule> rulesForTenantAWithDeleteGrant() {
			return new RuleBuilder()
				.allow().read().allResources().withAnyId().forTenantIds(TENANT_A).andThen()
				.allow().write().resourcesOfType("Provenance").withAnyId().forTenantIds(TENANT_A).andThen()
				.allow().delete().allResources().withAnyId().forTenantIds(TENANT_A).andThen()
				.allow().operation().named(ProviderConstants.OPERATION_UNDO_MERGE).onType(Patient.class)
					.andAllowAllResponses().forTenantIds(TENANT_A)
				.build();
		}

		private List<IAuthRule> rulesForTenantAWithoutDeleteGrant() {
			return new RuleBuilder()
				.allow().read().allResources().withAnyId().forTenantIds(TENANT_A).andThen()
				.allow().write().resourcesOfType("Provenance").withAnyId().forTenantIds(TENANT_A).andThen()
				.allow().patch().allRequests().andThen()
				.allow().operation().named(ProviderConstants.OPERATION_UNDO_MERGE).onType(Patient.class)
					.andAllowAllResponses().forTenantIds(TENANT_A)
				.build();
		}

		/**
		 * Builds a main merge Provenance and, if {@code theReferenceToRestore} is given, one member Provenance that
		 * asks the undo to restore {@code theReferenceToRestore} in partition {@code thePartitionId}.
		 */
		private List<Provenance> newForgedProvenances(int thePartitionId, @Nullable String theReferenceToRestore) {
			Provenance main = newMergeProvenance(FORGED_GROUP_ID);
			if (theReferenceToRestore == null) {
				return List.of(main);
			}
			Provenance member =
				newMergeProvenance(FORGED_GROUP_ID + ";partition=" + thePartitionId + ";changeType=create");
			member.addTarget(new Reference(theReferenceToRestore));
			return List.of(main, member);
		}

		/**
		 * Stores {@link #newForgedProvenances forged Provenances} in {@code TENANT-A} with the guard against them
		 * switched off, as if they had been written before that guard existed.
		 *
		 * @return the stored Provenances
		 */
		private List<Provenance> storeForgedProvenancesWrittenBeforeTheFix(
				int thePartitionId, @Nullable String theReferenceToRestore) {
			return storeForgedProvenancesWrittenBeforeTheFix(newForgedProvenances(thePartitionId, theReferenceToRestore));
		}

		/**
		 * Stores the given Provenances in {@code TENANT-A} with the guard against forged ones switched off, as if they
		 * had been written before that guard existed.
		 *
		 * @return the stored Provenances
		 */
		private List<Provenance> storeForgedProvenancesWrittenBeforeTheFix(List<Provenance> theForgedProvenances) {
			SystemRequestDetails requestDetails =
				SystemRequestDetails.forRequestPartitionId(RequestPartitionId.fromPartitionId(TENANT_A_ID));
			myInterceptorRegistry.unregisterInterceptor(myMergeProvenanceGroupWriteInterceptor);
			try {
				List<Provenance> forgedProvenances = theForgedProvenances;
				for (Provenance forged : forgedProvenances) {
					forged.setId(myProvenanceDao.create(forged, requestDetails).getId());
				}
				return forgedProvenances;
			} finally {
				myInterceptorRegistry.registerInterceptor(myMergeProvenanceGroupWriteInterceptor);
			}
		}

		private Provenance newMergeProvenance(@Nullable String theGroupExtensionValue) {
			Provenance provenance = new Provenance();
			provenance.setRecorded(new Date());
			provenance.getActivity()
				.addCoding(new Coding().setSystem(MERGE_ACTIVITY_SYSTEM).setCode(MERGE_ACTIVITY_CODE));
			provenance.addTarget(new Reference(localReference(myTargetPatientId, 1)));
			provenance.addTarget(new Reference(localReference(mySourcePatientId, 1)));
			if (theGroupExtensionValue != null) {
				provenance.addExtension(HapiExtensions.EXT_PROVENANCE_GROUP, new StringType(theGroupExtensionValue));
			}
			return provenance;
		}

		private void callUndoMergeAsCaller() {
			Parameters undoParams = new Parameters();
			undoParams.addParameter().setName("source-resource").setValue(new Reference(mySourcePatientId));
			undoParams.addParameter().setName("target-resource").setValue(new Reference(myTargetPatientId));
			myClient.operation()
				.onType(Patient.class)
				.named(ProviderConstants.OPERATION_UNDO_MERGE)
				.withParameters(undoParams)
				.returnResourceType(Parameters.class)
				.execute();
		}

		private boolean observationExistsInPartition(IIdType theObservationId, int thePartitionId) {
			SystemRequestDetails requestDetails =
				SystemRequestDetails.forRequestPartitionId(RequestPartitionId.fromPartitionId(thePartitionId));
			return !myObservationDao.read(theObservationId, requestDetails, true).isDeleted();
		}

		private static String localReference(IIdType theId, long theVersion) {
			return theId.toUnqualifiedVersionless().withVersion(Long.toString(theVersion)).getValue();
		}

		private static String logicalReference(IIdType theId, long theVersion) {
			return LOGICAL_REFERENCE_PREFIX + localReference(theId, theVersion);
		}
	}

	/**
	 * Stands in for a partition security interceptor: a non-system request may only select the
	 * {@code TENANT-A} partition. System requests are let through, as such interceptors usually do.
	 */
	@Interceptor
	public static class TenantAOnlyPartitionInterceptor {

		@Hook(Pointcut.STORAGE_PARTITION_SELECTED)
		public void partitionSelected(
				@Nullable RequestDetails theRequestDetails, RequestPartitionId theRequestPartitionId) {
			if (theRequestDetails == null || theRequestDetails instanceof SystemRequestDetails) {
				return;
			}
			if (!isTenantAOnly(theRequestPartitionId)) {
				// deliberately says nothing about the partition, so tests can check that responses don't leak it
				throw new ForbiddenOperationException("Access to this partition is not allowed");
			}
		}

		private static boolean isTenantAOnly(RequestPartitionId theRequestPartitionId) {
			if (theRequestPartitionId.isAllPartitions()) {
				return false;
			}
			if (theRequestPartitionId.hasPartitionIds()) {
				return theRequestPartitionId.getPartitionIds().stream()
					.allMatch(id -> Objects.equals(id, TENANT_A_ID));
			}
			return theRequestPartitionId.hasPartitionNames()
				&& theRequestPartitionId.getPartitionNames().stream().allMatch(TENANT_A::equals);
		}
	}
}
