package ca.uhn.fhir.batch2.jobs.bulkmodify.framework.common;

import ca.uhn.fhir.batch2.api.IJobDataSink;
import ca.uhn.fhir.batch2.api.IJobStepExecutionServices;
import ca.uhn.fhir.batch2.api.RunOutcome;
import ca.uhn.fhir.batch2.api.StepExecutionDetails;
import ca.uhn.fhir.batch2.jobs.bulkmodify.framework.base.BaseBulkModifyJobParameters;
import ca.uhn.fhir.batch2.jobs.chunk.ResourceIdListWorkChunkJson;
import ca.uhn.fhir.batch2.jobs.chunk.TypedPidAndVersionJson;
import ca.uhn.fhir.batch2.jobs.chunk.TypedPidAndVersionListWorkChunkJson;
import ca.uhn.fhir.batch2.model.JobInstance;
import ca.uhn.fhir.batch2.model.WorkChunk;
import ca.uhn.fhir.batch2.model.WorkChunkData;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDao;
import ca.uhn.fhir.jpa.api.svc.IIdHelperService;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.dao.tx.NonTransactionalHapiTransactionService;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.rest.api.server.storage.IResourcePersistentId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
// Created by claude-fable-5-2
class TypedPidToTypedPidAndVersionStepTest {

	private static final int BATCH_SIZE = 10;

	@Spy
	private IHapiTransactionService myTransactionService = new NonTransactionalHapiTransactionService();

	@Mock
	private IIdHelperService<JpaPid> myIdHelperService;

	@Mock
	private DaoRegistry myDaoRegistry;

	@Mock
	private IJobStepExecutionServices myJobStepExecutionServices;

	@InjectMocks
	private TypedPidToTypedPidAndVersionStep<MyParameters> myStep;

	private final MyParameters myParameters = new MyParameters();
	private final ResourceIdListWorkChunkJson myInput =
			new ResourceIdListWorkChunkJson(List.of(), RequestPartitionId.allPartitions());
	private final MySink mySink = new MySink();

	@BeforeEach
	void beforeEach() {
		myParameters.setBatchSize(BATCH_SIZE);
		when(myIdHelperService.newPidFromStringIdAndResourceName(any(), anyString(), anyString()))
				.thenAnswer(t -> JpaPid.fromIdAndResourceType(Long.parseLong(t.getArgument(1)), t.getArgument(2)));
	}

	/**
	 * A version which appears in more than one chunk is loaded and processed once per chunk, so the cost of
	 * the job would grow with the square of the number of versions rather than in proportion to it.
	 */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
		# resources | versions per resource | expected chunk sizes
		1           | 1                     | 1
		3           | 3                     | 9
		1           | 10                    | 10
		1           | 11                    | 10,1
		1           | 25                    | 10,10,5
		5           | 4                     | 10,10
		10          | 5                     | 10,10,10,10,10
		""")
	void testRun_eachVersionIsSubmittedInExactlyOneChunk(
			int theResourceCount, int theVersionsPerResource, String theExpectedChunkSizes) {
		// Setup
		List<TypedPidAndVersionJson> expected =
				addResources("Patient", 1, theResourceCount, theVersionsPerResource);

		// Test
		RunOutcome outcome = runStep();

		// Verify
		assertThat(outcome).isSameAs(RunOutcome.SUCCESS);
		assertThat(mySink.getChunkSizes()).containsExactly(parseSizes(theExpectedChunkSizes));
		assertThat(mySink.getAllVersions()).containsExactlyInAnyOrderElementsOf(expected);
	}

	/**
	 * The versions of one resource type must not be submitted again along with those of the next type.
	 */
	@Test
	void testRun_multipleResourceTypes_eachVersionIsSubmittedInExactlyOneChunk() {
		// Setup
		List<TypedPidAndVersionJson> expected = new ArrayList<>();
		expected.addAll(addResources("Patient", 1, 1, 12));
		expected.addAll(addResources("Observation", 100, 1, 3));

		// Test
		runStep();

		// Verify
		assertThat(mySink.getChunkSizes()).containsExactlyInAnyOrder(10, 2, 3);
		assertThat(mySink.getAllVersions()).containsExactlyInAnyOrderElementsOf(expected);
	}

	@Test
	void testRun_limitResourceVersionCountAboveBatchSize_stopsAtLimitWithoutDuplicates() {
		// Setup
		List<TypedPidAndVersionJson> allVersions = addResources("Patient", 1, 1, 25);
		myParameters.setLimitResourceVersionCount(15);

		// Test
		runStep();

		// Verify
		assertThat(mySink.getChunkSizes()).containsExactly(10, 5);
		assertThat(mySink.getAllVersions()).containsExactlyElementsOf(allVersions.subList(0, 15));
	}

	private RunOutcome runStep() {
		return myStep.run(
				new StepExecutionDetails<>(
						myParameters,
						myInput,
						new JobInstance(),
						new WorkChunk().setId("my-chunk-id"),
						myJobStepExecutionServices),
				mySink);
	}

	/**
	 * Adds resources to the step input, and makes their versions available from the DAO.
	 *
	 * @return All versions of all the added resources
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	private List<TypedPidAndVersionJson> addResources(
			String theResourceType, long theFirstPid, int theResourceCount, int theVersionsPerResource) {
		List<TypedPidAndVersionJson> retVal = new ArrayList<>();
		for (long pid = theFirstPid; pid < theFirstPid + theResourceCount; pid++) {
			myInput.addTypedPidWithNullPartitionForUnitTest(theResourceType, pid);
			for (long version = 1; version <= theVersionsPerResource; version++) {
				retVal.add(new TypedPidAndVersionJson(theResourceType, null, Long.toString(pid), version));
			}
		}

		IFhirResourceDao dao = mock(IFhirResourceDao.class);
		when(myDaoRegistry.getResourceDao(theResourceType)).thenReturn(dao);
		doAnswer(t -> {
					Collection<IResourcePersistentId<?>> pids = t.getArgument(1);
					return pids.stream().flatMap(pid -> streamVersions((JpaPid) pid, theVersionsPerResource));
				})
				.when(dao)
				.fetchAllVersionsOfResources(any(), any());

		return retVal;
	}

	private static Stream<JpaPid> streamVersions(JpaPid thePid, int theVersionCount) {
		return LongStream.rangeClosed(1, theVersionCount)
				.mapToObj(version -> JpaPid.fromIdAndVersion(thePid.getId(), version));
	}

	private static Integer[] parseSizes(String theSizes) {
		return Arrays.stream(theSizes.split(",")).map(Integer::valueOf).toArray(Integer[]::new);
	}

	private static class MyParameters extends BaseBulkModifyJobParameters {}

	/**
	 * Copies the contents of each chunk when it is accepted. The real sink serializes a chunk at that point, so
	 * changes which the step makes to the list afterward have no effect on the chunk.
	 */
	private static class MySink implements IJobDataSink<TypedPidAndVersionListWorkChunkJson> {
		private final List<List<TypedPidAndVersionJson>> myChunks = new ArrayList<>();

		@Override
		public void accept(WorkChunkData<TypedPidAndVersionListWorkChunkJson> theData) {
			myChunks.add(List.copyOf(theData.getData().getTypedPidAndVersions()));
		}

		@Override
		public void recoveredError(String theMessage) {
			throw new UnsupportedOperationException(theMessage);
		}

		List<Integer> getChunkSizes() {
			return myChunks.stream().map(List::size).toList();
		}

		List<TypedPidAndVersionJson> getAllVersions() {
			return myChunks.stream().flatMap(List::stream).toList();
		}
	}
}
