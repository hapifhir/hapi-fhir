package ca.uhn.fhir.util;

import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
public class TaskChunkerTest {

	@Mock
	private Consumer<List<Integer>> myConsumer;
	@Captor
	private ArgumentCaptor<List<Integer>> myConsumerCaptor;

	@Test
	public void testChunk() {
		// Setup
		List<Integer> input = newIntRangeList(0, 35);

		// Execute
		TaskChunker.chunk(input, 10, myConsumer);

		// Verify
		verify(myConsumer, times(4)).accept(myConsumerCaptor.capture());
		assertEquals(newIntRangeList(0, 10), myConsumerCaptor.getAllValues().get(0));
		assertEquals(newIntRangeList(10, 20), myConsumerCaptor.getAllValues().get(1));
		assertEquals(newIntRangeList(20, 30), myConsumerCaptor.getAllValues().get(2));
		assertEquals(newIntRangeList(30, 35), myConsumerCaptor.getAllValues().get(3));

	}

	/**
	 * A consumer can remove entries from its chunk, which removes them from the input list too.
	 * Every entry must still be offered to the consumer exactly once.
	 */
	@Test
	void testChunkOffersEveryEntryWhenTheConsumerRemovesEntries() {
		// Setup
		List<Integer> input = new ArrayList<>(newIntRangeList(0, 2500));
		List<Integer> offered = new ArrayList<>();

		// Execute: drop the even entries of each chunk, as a pre-access hook blocking resources would
		TaskChunker.chunk(input, 500, chunk -> {
			offered.addAll(chunk);
			chunk.removeIf(i -> i % 2 == 0);
		});

		// Verify
		assertThat(offered).isEqualTo(newIntRangeList(0, 2500));
		assertThat(input).hasSize(1250).allMatch(i -> i % 2 == 1);
	}

	@Test
	void testChunkOffersEveryEntryWhenTheConsumerClearsEachChunk() {
		// Setup
		List<Integer> input = new ArrayList<>(newIntRangeList(0, 2500));
		List<Integer> offered = new ArrayList<>();

		// Execute
		TaskChunker.chunk(input, 500, chunk -> {
			offered.addAll(chunk);
			chunk.clear();
		});

		// Verify
		assertThat(offered).isEqualTo(newIntRangeList(0, 2500));
		assertThat(input).isEmpty();
	}

	@Nonnull
	private static List<Integer> newIntRangeList(int startInclusive, int endExclusive) {
		return IntStream.range(startInclusive, endExclusive).boxed().toList();
	}

	@ParameterizedTest
	@MethodSource("testIteratorChunkArguments")
	void testIteratorChunk(List<Integer> theListToChunk, List<List<Integer>> theExpectedChunks) {
	    // given
		Iterator<Integer> iter = theListToChunk.iterator();
		ArrayList<List<Integer>> result = new ArrayList<>();

	    // when
		new TaskChunker<Integer>().chunk(iter, 3, result::add);

	    // then
	    assertEquals(theExpectedChunks, result);
	}

	public static Stream<Arguments> testIteratorChunkArguments() {
		return Stream.of(
			Arguments.of(Collections.emptyList(), Collections.emptyList()),
			Arguments.of(List.of(1), List.of(List.of(1))),
			Arguments.of(List.of(1,2), List.of(List.of(1,2))),
			Arguments.of(List.of(1,2,3), List.of(List.of(1,2,3))),
			Arguments.of(List.of(1,2,3,4), List.of(List.of(1,2,3), List.of(4))),
			Arguments.of(List.of(1,2,3,4,5,6,7,8,9), List.of(List.of(1,2,3), List.of(4,5,6), List.of(7,8,9)))
		);
	}
}
