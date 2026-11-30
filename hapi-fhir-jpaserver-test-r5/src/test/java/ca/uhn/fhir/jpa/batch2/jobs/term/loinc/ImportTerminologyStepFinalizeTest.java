package ca.uhn.fhir.jpa.batch2.jobs.term.loinc;

import ca.uhn.fhir.batch2.api.ChunkExecutionDetails;
import ca.uhn.fhir.batch2.api.IJobDataSink;
import ca.uhn.fhir.batch2.api.IJobStepExecutionServices;
import ca.uhn.fhir.batch2.api.StepExecutionDetails;
import ca.uhn.fhir.batch2.model.BatchInstanceStepStatisticsDTO;
import ca.uhn.fhir.batch2.model.JobDefinition;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.WorkChunk;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyJobParameters;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyModeEnum;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyResultJson;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.ImportTerminologyStepFinalize;
import ca.uhn.fhir.jpa.batch2.jobs.term.base.TerminologyFileSetJson;
import ca.uhn.fhir.rest.api.PatchTypeEnum;
import org.hl7.fhir.instance.model.api.IIdType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImportTerminologyStepFinalizeTest extends BaseImportLoincStepTest {

	private static final Logger ourLog = LoggerFactory.getLogger(ImportTerminologyStepFinalizeTest.class);
	@Mock
	private IJobStepExecutionServices myStepExecutionSvc;
	@Mock
	private IJobDataSink<ImportTerminologyResultJson> myDataSink;
	@InjectMocks
	private ImportTerminologyStepFinalize<ImportTerminologyJobParameters> myStep;
	@Captor
	private ArgumentCaptor<ImportTerminologyResultJson> myDataCaptor;
	@Captor
	private ArgumentCaptor<IIdType> myIdCaptor;
	@Captor
	private ArgumentCaptor<String> myPatchBodyCaptor;

	@Test
	void testProcess_GenerateReport() {
		mockFetchJobMetadataAttachment();
		when(myJobPersistence.calculateStepStatistics("my-instance-id")).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of(
			"import-concepts", new BatchInstanceStepStatisticsDTO.StepStatistics(10, 20),
			"import-hierarchy", new BatchInstanceStepStatisticsDTO.StepStatistics(20, 30),
			"import-answer-lists", new BatchInstanceStepStatisticsDTO.StepStatistics(40, 50)
		)));

		// Test
		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		TerminologyFileSetJson data = newData();
		data.getRecordsAddedCounter("import-concepts").incrementConceptsAdded(1);
		data.getRecordsAddedCounter("import-hierarchy").incrementConceptsAdded(2);
		data.getRecordsAddedCounter("import-answer-lists").incrementConceptsAdded(3);
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "my-instance-id", "chunk-id"));

		data = newData();
		data.getRecordsAddedCounter("import-concepts").incrementConceptsAdded(2);
		data.getRecordsAddedCounter("import-hierarchy").incrementConceptsAdded(3);
		data.getRecordsAddedCounter("import-answer-lists").incrementConceptsAdded(4);
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "my-instance-id", "chunk-id"));

		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");
		myStep.run(new StepExecutionDetails<>(parameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);

		// Verify
		verify(myDataSink, times(1)).accept(myDataCaptor.capture());
		ImportTerminologyResultJson result = myDataCaptor.getValue();
		String report = result.getReport();
		ourLog.info("Report:\n{}", report);

		assertThat(report).containsSubsequence(
			"Concepts Added               : 15",
			"Step: import-concepts (Import LOINC concepts)",
			"   Total Work Chunks            : 10",
			"   Total Processing Time        : 20ms",
			"   Concepts Added               : 3"
		);
	}

	@Test
	void testProcess_ActivateValueSets() {
		// Setup
		when(myJobPersistence.calculateStepStatistics(any())).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of()));
		mockFetchJobMetadataAttachment();
		when(myDaoRegistry.getFhirContext()).thenReturn(FhirContext.forR4Cached());
		when(myDaoRegistry.getResourceDao("ValueSet")).thenReturn(myValueSetDao);

		// Test
		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		TerminologyFileSetJson data = newData();
		data.addResourceToActivate("ValueSet/A");
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "instance-id", "chunk-id"));

		data = newData();
		data.addResourceToActivate("ValueSet/A");
		data.addResourceToActivate("ValueSet/B");
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "instance-id", "chunk-id"));

		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");
		myStep.run(new StepExecutionDetails<>(parameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);

		// Verify
		verify(myValueSetDao, times(2)).patch(myIdCaptor.capture(), isNull(), eq(PatchTypeEnum.FHIR_PATCH_JSON), myPatchBodyCaptor.capture(), any(), any());

		assertThat(myIdCaptor.getAllValues().stream().map(IIdType::getValue)).containsExactlyInAnyOrder("ValueSet/A", "ValueSet/B");

		String expectedPatchBody = "{\"resourceType\":\"Parameters\",\"parameter\":[{\"name\":\"operation\",\"part\":[{\"name\":\"type\",\"valueString\":\"replace\"},{\"name\":\"path\",\"valueString\":\"status\"},{\"name\":\"value\",\"valueCode\":\"active\"}]}]}";
		assertEquals(expectedPatchBody, myPatchBodyCaptor.getAllValues().get(0));
	}

	/**
	 * Patching a ValueSet to ACTIVE starts a pre-expansion job as soon as that patch commits, and the
	 * pre-expansion resolves its CodeSystem through the current version. The imported CodeSystem
	 * version therefore has to be activated and made current before any ValueSet is activated,
	 * otherwise the pre-expansion runs against a CodeSystem that has no current version and falls
	 * back to an unvalidated in-memory expansion.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8321">Issue #8321</a>
	 */
	@Test
	void run_valueSetsToActivate_activatesCodeSystemVersionBeforeValueSets() {
		// Setup
		when(myJobPersistence.calculateStepStatistics(any())).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of()));
		mockFetchJobMetadataAttachment();
		when(myDaoRegistry.getFhirContext()).thenReturn(FhirContext.forR4Cached());
		when(myDaoRegistry.getResourceDao("ValueSet")).thenReturn(myValueSetDao);

		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		TerminologyFileSetJson data = newData();
		data.addResourceToActivate("ValueSet/A");
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "instance-id", "chunk-id"));

		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");

		// Test
		myStep.run(new StepExecutionDetails<>(parameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);

		// Verify
		InOrder inOrder = inOrder(myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myValueSetDao);
		inOrder.verify(myTermCodeSystemStorageSvc).activateStagingCodeSystemVersion(any(), eq("my-staging-version-id"), eq(true));
		inOrder.verify(myTermValueSetStorageSvc).reExpandValueSetsUsingCodeSystem(any());
		inOrder.verify(myTermCodeSystemStorageSvc).invalidateExpansionsAndCachesForCodeSystem("http://loinc.org");
		inOrder.verify(myValueSetDao).patch(any(), isNull(), eq(PatchTypeEnum.FHIR_PATCH_JSON), any(), any(), any());
	}

	/**
	 * As above, for a non-SNAPSHOT import, which makes the existing CodeSystem version current
	 * instead of activating a staged one.
	 *
	 * @see <a href="https://github.com/hapifhir/hapi-fhir/issues/8321">Issue #8321</a>
	 */
	@Test
	void run_addModeWithValueSetsToActivate_makesCodeSystemCurrentBeforeValueSets() {
		// Setup
		when(myJobPersistence.calculateStepStatistics(any())).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of()));
		mockFetchJobMetadataAttachment();
		when(myDaoRegistry.getFhirContext()).thenReturn(FhirContext.forR4Cached());
		when(myDaoRegistry.getResourceDao(eq("ValueSet"))).thenReturn(myValueSetDao);

		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		parameters.setMode(ImportTerminologyModeEnum.ADD);
		TerminologyFileSetJson data = newData();
		data.addResourceToActivate("ValueSet/A");
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "instance-id", "chunk-id"));

		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");

		// Test
		myStep.run(new StepExecutionDetails<>(parameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);

		// Verify
		InOrder inOrder = inOrder(myTermCodeSystemStorageSvc, myValueSetDao);
		inOrder.verify(myTermCodeSystemStorageSvc).makeCodeSystemCurrent(any(), eq("1.234"));
		inOrder.verify(myTermCodeSystemStorageSvc).invalidateExpansionsAndCachesForCodeSystem("http://loinc.org");
		inOrder.verify(myValueSetDao).patch(any(), isNull(), eq(PatchTypeEnum.FHIR_PATCH_JSON), any(), any(), any());
	}

	/**
	 * Every import invalidates the code system's expansions and caches once, before it activates the import's
	 * ValueSets, so it cannot invalidate the pre-expansion that activation starts.
	 */
	@ParameterizedTest
	@EnumSource(ImportTerminologyModeEnum.class)
	void run_anyMode_invalidatesExpansionsAndCachesBeforeActivatingValueSets(ImportTerminologyModeEnum theMode) {
		// Setup
		when(myJobPersistence.calculateStepStatistics(any())).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of()));
		mockFetchJobMetadataAttachment();
		when(myDaoRegistry.getFhirContext()).thenReturn(FhirContext.forR4Cached());
		when(myDaoRegistry.getResourceDao(eq("ValueSet"))).thenReturn(myValueSetDao);

		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		parameters.setMode(theMode);
		TerminologyFileSetJson data = newData();
		data.addResourceToActivate("ValueSet/A");
		myStep.consume(new ChunkExecutionDetails<>(data, parameters, "instance-id", "chunk-id"));

		// Test
		runStep(parameters);

		// Verify
		InOrder inOrder = inOrder(myTermCodeSystemStorageSvc, myValueSetDao);
		inOrder.verify(myTermCodeSystemStorageSvc).invalidateExpansionsAndCachesForCodeSystem("http://loinc.org");
		inOrder.verify(myValueSetDao).patch(any(), isNull(), eq(PatchTypeEnum.FHIR_PATCH_JSON), any(), any(), any());
		verify(myTermCodeSystemStorageSvc, times(1)).invalidateExpansionsAndCachesForCodeSystem(any());
	}

	private void runStep(ImportTerminologyJobParameters theParameters) {
		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");
		myStep.run(new StepExecutionDetails<>(theParameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);
	}

	/**
	 * A delta import that does not make the version current still changed that version in place, so the ValueSets
	 * that use the CodeSystem are expanded again.
	 */
	// Created by Claude Opus 5.5
	@Test
	void run_addModeNotMadeCurrent_reExpandsValueSetsWithoutMakingTheVersionCurrent() {
		// Setup
		when(myJobPersistence.calculateStepStatistics(any())).thenReturn(new BatchInstanceStepStatisticsDTO(Map.of()));
		mockFetchJobMetadataAttachment();

		ImportTerminologyJobParameters parameters = new ImportTerminologyJobParameters();
		parameters.setMode(ImportTerminologyModeEnum.ADD);
		parameters.setDontMakeCurrent(true);
		myStep.consume(new ChunkExecutionDetails<>(newData(), parameters, "instance-id", "chunk-id"));

		JobDefinition<ImportTerminologyJobParameters> jobDefinition = new ImportLoincJobAppCtx(myDaoRegistry, myTermCodeSystemStorageSvc, myTermValueSetStorageSvc, myJobPersistence, myTransactionService).importLoincJobDefinition();
		JobInstance instance = new JobInstance();
		instance.setInstanceId("my-instance-id");

		// Test
		myStep.run(new StepExecutionDetails<>(parameters, null, instance, new WorkChunk(), myStepExecutionSvc, jobDefinition, null, null), myDataSink);

		// Verify
		verify(myTermValueSetStorageSvc).reExpandValueSetsUsingCodeSystem(any());
		verify(myTermCodeSystemStorageSvc, never()).makeCodeSystemCurrent(any(), any());
	}

}
