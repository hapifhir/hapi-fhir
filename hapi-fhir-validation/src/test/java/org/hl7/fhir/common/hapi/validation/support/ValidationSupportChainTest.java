package org.hl7.fhir.common.hapi.validation.support;

import ca.uhn.fhir.context.ConfigurationException;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.ConceptValidationOptions;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.LookupCodeRequest;
import ca.uhn.fhir.context.support.TranslateConceptResult;
import ca.uhn.fhir.context.support.TranslateConceptResults;
import ca.uhn.fhir.context.support.ValidateCodeRequest;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.context.support.ValueSetExpansionOptions;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.test.BaseTest;
import ca.uhn.fhir.util.TestUtil;
import com.google.common.collect.Lists;
import io.opentelemetry.instrumentation.testing.LibraryTestRunner;
import io.opentelemetry.sdk.metrics.data.Data;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import jakarta.annotation.Nonnull;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.ListResource;
import org.hl7.fhir.r4.model.SearchParameter;
import org.hl7.fhir.r4.model.StructureDefinition;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ValidationSupportChainTest extends BaseTest {

	public static final String CODE_SYSTEM_URL_0 = "http://code-system-url-0";
	public static final String CODE_0 = "code-0";
	public static final String DISPLAY_0 = "display-0";
	public static final String VALUE_SET_URL_0 = "http://value-set-url-0";
	public static final String CODE_SYSTEM_VERSION_0 = "code-system-version-0";
	public static final String CODE_SYSTEM_VERSION_1 = "code-system-version-1";
	public static final String VALUE_SET_VERSION_0 = "value-set-version-0";
	public static final String VALUE_SET_VERSION_1 = "value-set-version-1";
	public static final String STRUCTURE_DEFINITION_URL_0 = "http://structure-definition-url-0";
	public static final String RESOURCE_VERSION_0 = "resource-version-0";
	private static final Logger ourLog = LoggerFactory.getLogger(ValidationSupportChainTest.class);
	@Mock(strictness = Mock.Strictness.LENIENT)
	private IValidationSupport myValidationSupport0;
	@Mock(strictness = Mock.Strictness.LENIENT)
	private IValidationSupport myValidationSupport1;
	@Mock(strictness = Mock.Strictness.LENIENT)
	private IValidationSupport myValidationSupport2;

	@Test
	public void testVersionCheck() {
		DefaultProfileValidationSupport ctx3 = new DefaultProfileValidationSupport(FhirContext.forDstu3Cached());
		DefaultProfileValidationSupport ctx4 = new DefaultProfileValidationSupport(FhirContext.forR4Cached());

		try {
			new ValidationSupportChain(ctx3, ctx4);
		} catch (ConfigurationException e) {
			assertEquals(Msg.code(709) + "Trying to add validation support of version R4 to chain with 1 entries of version DSTU3", e.getMessage());
		}
	}




	@Test
	public void testFetchIndividualStructureDefinitionThenAll() {
		DefaultProfileValidationSupport ctx = new DefaultProfileValidationSupport(FhirContext.forR4Cached());
		ValidationSupportChain chain = new ValidationSupportChain(ctx);

		assertNotNull(chain.fetchStructureDefinition("http://hl7.org/fhir/StructureDefinition/Patient"));
		assertEquals(649, chain.fetchAllStructureDefinitions().size());
	}

	/**
	 * One instance is cached under its plain and its versioned URL. It is listed and counted once, the list
	 * keeps the order the definitions were first cached, and invalidating the caches forgets them.
	 */
	// Created by Claude Opus 5.5
	@Test
	public void fetchAllStructureDefinitions_instanceCachedUnderTwoUrls_listedAndCountedOnceInFirstCachedOrder() {
		// Setup
		prepareMock(myValidationSupport0);
		StructureDefinition first = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition versioned = new StructureDefinition().setUrl("http://structure-definition-url-1");
		versioned.setVersion(RESOURCE_VERSION_0);
		when(myValidationSupport0.fetchStructureDefinition(eq(versioned.getUrl()), isNull())).thenReturn(versioned);
		when(myValidationSupport0.fetchStructureDefinition(eq(versioned.getUrl()), eq(RESOURCE_VERSION_0)))
			.thenReturn(versioned);
		when(myValidationSupport0.fetchAllStructureDefinitions()).thenReturn(List.of(first, versioned));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		// Test
		chain.fetchStructureDefinition(versioned.getUrl());
		chain.fetchStructureDefinition(versioned.getUrl(), RESOURCE_VERSION_0);
		List<IBaseResource> all = chain.fetchAllStructureDefinitions();

		// Verify
		assertThat(all).containsExactly(versioned, first);
		assertEquals(2, chain.getMetricNonExpiringCacheEntries());

		chain.invalidateCaches();
		assertEquals(0, chain.getMetricNonExpiringCacheEntries());
	}

	/**
	 * FhirInstanceValidator assumes structure definitions do not change for the lifetime of the validator, so
	 * the chain keeps them after the expiring cache has timed out, and forgets them only when all caches are
	 * invalidated.
	 */
	// Created by Claude Opus 5.5
	@Test
	public void fetchStructureDefinition_expiringCacheTimedOut_stillAnswersFromTheNonExpiringCache() {
		// Setup
		prepareMock(myValidationSupport0);
		String listedUrl = "http://structure-definition-url-1";
		StructureDefinition fetched = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition listed = new StructureDefinition().setUrl(listedUrl);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(fetched);
		when(myValidationSupport0.fetchAllStructureDefinitions()).thenReturn(List.of(listed));
		ValidationSupportChain.CacheConfiguration cacheTimeouts = ValidationSupportChain.CacheConfiguration
			.defaultValues()
			.setCacheTimeout(Duration.ofMillis(500));
		ValidationSupportChain chain = new ValidationSupportChain(cacheTimeouts, myValidationSupport0);
		assertSame(fetched, chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0));
		assertThat(chain.fetchAllStructureDefinitions()).containsExactly(fetched, listed);

		// Test
		StructureDefinition fetchedReplacement = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition listedReplacement = new StructureDefinition().setUrl(listedUrl);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(fetchedReplacement);
		when(myValidationSupport0.fetchAllStructureDefinitions()).thenReturn(List.of(listedReplacement));
		TestUtil.sleepAtLeast(750);

		// Verify
		assertSame(fetched, chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0));
		assertThat(chain.fetchAllStructureDefinitions()).containsExactly(fetched, listed);
		verify(myValidationSupport0, times(1)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull());
		verify(myValidationSupport0, times(1)).fetchAllStructureDefinitions();

		chain.invalidateCaches();
		assertSame(fetchedReplacement, chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0));
		assertThat(chain.fetchAllStructureDefinitions()).containsExactly(fetchedReplacement, listedReplacement);
	}

	/**
	 * A structure definition asked for with and without a version can be two different resources, so each is
	 * cached under its own key: neither answers for the other, a repeat is answered from the cache, and both
	 * are listed.
	 */
	// Created by Claude Opus 5.5
	@Test
	public void fetchStructureDefinition_sameUrlVersionedAndUnversioned_cachedAsSeparateResources() {
		// Setup
		prepareMock(myValidationSupport0);
		StructureDefinition unversioned = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition versioned = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		versioned.setVersion(RESOURCE_VERSION_0);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(unversioned);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq(RESOURCE_VERSION_0)))
			.thenReturn(versioned);
		when(myValidationSupport0.fetchAllStructureDefinitions()).thenReturn(List.of());
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		// Test
		IBaseResource firstUnversioned = chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0);
		IBaseResource firstVersioned = chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0, RESOURCE_VERSION_0);
		IBaseResource secondUnversioned = chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0);
		IBaseResource secondVersioned =
			chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0 + "|" + RESOURCE_VERSION_0);

		// Verify
		assertSame(unversioned, firstUnversioned);
		assertSame(versioned, firstVersioned);
		assertSame(unversioned, secondUnversioned);
		assertSame(versioned, secondVersioned);
		verify(myValidationSupport0, times(1)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull());
		verify(myValidationSupport0, times(1))
			.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq(RESOURCE_VERSION_0));
		assertThat(chain.fetchAllStructureDefinitions()).containsExactly(unversioned, versioned);
	}

	/**
	 * Listing the cached structure definitions walks the cache, so it must not run while another thread adds
	 * to it.
	 */
	// Created by Claude Opus 5.5
	@Test
	public void fetchAllStructureDefinitions_whileOtherThreadsCacheDefinitions_neverFails() throws Exception {
		// Setup
		prepareMock(myValidationSupport0);
		when(myValidationSupport0.fetchAllStructureDefinitions()).thenReturn(List.of());
		when(myValidationSupport0.fetchStructureDefinition(any(), isNull()))
			.thenAnswer(t -> new StructureDefinition().setUrl(t.getArgument(0)));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		chain.fetchAllStructureDefinitions();
		int writerCount = 4;
		int urlsPerWriter = 500;
		ExecutorService executor = Executors.newFixedThreadPool(writerCount + 1);

		// Test
		try {
			List<Future<?>> writers = new ArrayList<>();
			for (int writer = 0; writer < writerCount; writer++) {
				String prefix = "http://writer-" + writer + "/";
				writers.add(executor.submit(() -> {
					for (int i = 0; i < urlsPerWriter; i++) {
						chain.fetchStructureDefinition(prefix + i);
					}
				}));
			}
			Future<?> reader = executor.submit(() -> {
				while (writers.stream().anyMatch(t -> !t.isDone())) {
					chain.fetchAllStructureDefinitions();
					chain.getMetricNonExpiringCacheEntries();
				}
			});

			// Verify
			for (Future<?> writer : writers) {
				writer.get(1, TimeUnit.MINUTES);
			}
			reader.get(1, TimeUnit.MINUTES);
		} finally {
			executor.shutdownNow();
		}
		assertThat(chain.fetchAllStructureDefinitions()).hasSize(writerCount * urlsPerWriter);
	}


	/**
	 * A structure definition that has been modified is fetched again on the next request.
	 */
	@Test
	void evictFromCache_cachedStructureDefinition_nextFetchReloadsIt() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition original = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition replacement = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(original, replacement);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(original);

		//execute
		chain.evictFromCache(replacement);

		//validate
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(replacement);
		verify(myValidationSupport0, times(2)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull());
	}

	/**
	 * A structure definition that was cached as not found is found on the next request once it is created.
	 */
	@Test
	void evictFromCache_structureDefinitionPreviouslyNotFound_nextFetchFindsIt() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition created = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(null, created);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isNull();

		//execute
		chain.evictFromCache(created);

		//validate
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(created);
	}

	/**
	 * Evicting one version of a structure definition evicts only the entries that could hold it: its own
	 * version and the versionless URL. Other cached versions keep their instances, because callers can rely on
	 * getting the same instance back.
	 */
	@Test
	void evictFromCache_versionedStructureDefinition_evictsOnlyItsVersionAndTheVersionlessUrl() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition version1 = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0).setVersion("1");
		StructureDefinition version2 = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0).setVersion("2");
		StructureDefinition version2Replacement =
			new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0).setVersion("2");
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(version2, version2Replacement);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq("1")))
			.thenReturn(version1);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq("2")))
			.thenReturn(version2, version2Replacement);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(version2);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0, "1")).isSameAs(version1);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0, "2")).isSameAs(version2);

		//execute
		chain.evictFromCache(version2Replacement);

		//validate
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(version2Replacement);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0, "2")).isSameAs(version2Replacement);
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0, "1")).isSameAs(version1);
		verify(myValidationSupport0, times(2)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull());
		verify(myValidationSupport0, times(2)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq("2"));
		verify(myValidationSupport0, times(1)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq("1"));
	}

	/**
	 * Evicting one structure definition leaves structure definitions with other URLs in the cache.
	 */
	@Test
	void evictFromCache_structureDefinition_keepsStructureDefinitionsWithOtherUrlsCached() {
		//set up
		prepareMock(myValidationSupport0);
		String otherUrl = "http://structure-definition-url-1";
		StructureDefinition evicted = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition other = new StructureDefinition().setUrl(otherUrl);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(evicted);
		when(myValidationSupport0.fetchStructureDefinition(eq(otherUrl), isNull())).thenReturn(other);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0);
		chain.fetchStructureDefinition(otherUrl);

		//execute
		chain.evictFromCache(evicted);

		//validate
		assertThat(chain.fetchStructureDefinition(otherUrl)).isSameAs(other);
		verify(myValidationSupport0, times(1)).fetchStructureDefinition(eq(otherUrl), isNull());
	}

	/**
	 * Once every structure definition has been listed, the list comes from the non-expiring cache, so an
	 * evicted structure definition must be replaced in that list too.
	 */
	@Test
	void evictFromCache_structureDefinition_fetchAllStructureDefinitionsListsTheReplacement() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition original = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition replacement = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition other = new StructureDefinition().setUrl("http://structure-definition-url-1");
		when(myValidationSupport0.fetchAllStructureDefinitions())
			.thenReturn(List.of(original, other), List.of(replacement, other));
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(replacement);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchAllStructureDefinitions()).containsExactlyInAnyOrder(original, other);

		//execute
		chain.evictFromCache(replacement);

		//validate
		assertThat(chain.fetchAllStructureDefinitions()).containsExactlyInAnyOrder(replacement, other);
	}

	/**
	 * The list of non-base structure definitions is cached, so once a structure definition in it has been
	 * modified the list is reloaded. The cached list may still be served while it reloads in the background.
	 */
	@Test
	void evictFromCache_structureDefinition_fetchAllNonBaseStructureDefinitionsListsTheReplacement() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition original = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition replacement = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition other = new StructureDefinition().setUrl("http://structure-definition-url-1");
		when(myValidationSupport0.fetchAllNonBaseStructureDefinitions())
			.thenReturn(List.of(original, other), List.of(replacement, other));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.<IBaseResource>fetchAllNonBaseStructureDefinitions()).containsExactlyInAnyOrder(original, other);

		//execute
		chain.evictFromCache(replacement);

		//validate
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			assertThat(chain.<IBaseResource>fetchAllNonBaseStructureDefinitions()).containsExactlyInAnyOrder(replacement, other));
	}

	/**
	 * The list of all conformance resources is cached, so once a resource in it has been modified the list is
	 * reloaded. The cached list may still be served while it reloads in the background.
	 */
	@Test
	void evictFromCache_structureDefinition_fetchAllConformanceResourcesListsTheReplacement() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition original = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		StructureDefinition replacement = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		ValueSet other = new ValueSet().setUrl(VALUE_SET_URL_0);
		when(myValidationSupport0.fetchAllConformanceResources())
			.thenReturn(List.of(original, other), List.of(replacement, other));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchAllConformanceResources()).containsExactlyInAnyOrder(original, other);

		//execute
		chain.evictFromCache(replacement);

		//validate
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			assertThat(chain.fetchAllConformanceResources()).containsExactlyInAnyOrder(replacement, other));
	}

	/**
	 * The list of search parameters is cached, so once a search parameter in it has been modified the list is
	 * reloaded. The cached list may still be served while it reloads in the background.
	 */
	@Test
	void evictFromCache_searchParameter_fetchAllSearchParametersListsTheReplacement() {
		//set up
		prepareMock(myValidationSupport0);
		String url = "http://search-parameter-url-0";
		SearchParameter original = new SearchParameter().setUrl(url);
		SearchParameter replacement = new SearchParameter().setUrl(url);
		SearchParameter other = new SearchParameter().setUrl("http://search-parameter-url-1");
		when(myValidationSupport0.fetchAllSearchParameters())
			.thenReturn(List.of(original, other), List.of(replacement, other));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.<IBaseResource>fetchAllSearchParameters()).containsExactlyInAnyOrder(original, other);

		//execute
		chain.evictFromCache(replacement);

		//validate
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
			assertThat(chain.<IBaseResource>fetchAllSearchParameters()).containsExactlyInAnyOrder(replacement, other));
	}

	/**
	 * A versionless value set that has been modified is fetched again on the next request, whether it is asked
	 * for as a value set or as a resource. Cached versions of the same URL keep their instances.
	 */
	@Test
	void evictFromCache_versionlessValueSet_reloadsItAndKeepsOtherVersionsCached() {
		//set up
		prepareMock(myValidationSupport0);
		ValueSet original = new ValueSet().setUrl(VALUE_SET_URL_0);
		ValueSet replacement = new ValueSet().setUrl(VALUE_SET_URL_0);
		ValueSet versioned = new ValueSet().setUrl(VALUE_SET_URL_0).setVersion(VALUE_SET_VERSION_0);
		when(myValidationSupport0.fetchValueSet(eq(VALUE_SET_URL_0), isNull())).thenReturn(original, replacement);
		when(myValidationSupport0.fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0))).thenReturn(versioned);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchValueSet(VALUE_SET_URL_0)).isSameAs(original);
		assertThat(chain.fetchValueSet(VALUE_SET_URL_0, VALUE_SET_VERSION_0)).isSameAs(versioned);

		//execute
		chain.evictFromCache(replacement);

		//validate
		assertThat(chain.fetchResource(ValueSet.class, VALUE_SET_URL_0)).isSameAs(replacement);
		assertThat(chain.fetchValueSet(VALUE_SET_URL_0, VALUE_SET_VERSION_0)).isSameAs(versioned);
		verify(myValidationSupport0, times(2)).fetchValueSet(eq(VALUE_SET_URL_0), isNull());
		verify(myValidationSupport0, times(1)).fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0));
	}

	/**
	 * A code system that has been modified is fetched again on the next request.
	 */
	@Test
	void evictFromCache_cachedCodeSystem_nextFetchReloadsIt() {
		//set up
		prepareMock(myValidationSupport0);
		CodeSystem original = new CodeSystem().setUrl(CODE_SYSTEM_URL_0);
		CodeSystem replacement = new CodeSystem().setUrl(CODE_SYSTEM_URL_0);
		when(myValidationSupport0.fetchCodeSystem(eq(CODE_SYSTEM_URL_0), isNull())).thenReturn(original, replacement);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchCodeSystem(CODE_SYSTEM_URL_0)).isSameAs(original);

		//execute
		chain.evictFromCache(replacement);

		//validate
		assertThat(chain.fetchCodeSystem(CODE_SYSTEM_URL_0)).isSameAs(replacement);
		verify(myValidationSupport0, times(2)).fetchCodeSystem(eq(CODE_SYSTEM_URL_0), isNull());
	}

	/**
	 * A resource of a type without a dedicated fetch method is fetched again on the next request once it has
	 * been modified.
	 */
	@Test
	void evictFromCache_cachedResourceOfOtherType_nextFetchReloadsIt() {
		//set up
		prepareMock(myValidationSupport0);
		String url = "http://search-parameter-url-0";
		SearchParameter original = new SearchParameter().setUrl(url);
		SearchParameter replacement = new SearchParameter().setUrl(url);
		when(myValidationSupport0.fetchResource(eq(SearchParameter.class), eq(url), isNull()))
			.thenReturn(original, replacement);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		assertThat(chain.fetchResource(SearchParameter.class, url)).isSameAs(original);

		//execute
		chain.evictFromCache(replacement);

		//validate
		assertThat(chain.fetchResource(SearchParameter.class, url)).isSameAs(replacement);
		verify(myValidationSupport0, times(2)).fetchResource(eq(SearchParameter.class), eq(url), isNull());
	}

	/**
	 * A resource without a URL cannot be in a cache keyed by URL, so evicting it leaves the cache untouched.
	 */
	@Test
	void evictFromCache_resourceWithoutUrl_keepsCachedResources() {
		//set up
		prepareMock(myValidationSupport0);
		StructureDefinition structureDefinition = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull()))
			.thenReturn(structureDefinition);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0);

		//execute
		chain.evictFromCache(new StructureDefinition());

		//validate
		assertThat(chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0)).isSameAs(structureDefinition);
		verify(myValidationSupport0, times(1)).fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), isNull());
	}

	/**
	 * Modules in the chain can keep caches of their own, so each one is asked to evict the resource, whether
	 * or not the chain itself caches.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void evictFromCache_anyCacheConfiguration_evictsFromEveryModuleInTheChain(boolean theUseCache) {
		//set up
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(
			newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);
		StructureDefinition structureDefinition = new StructureDefinition().setUrl(STRUCTURE_DEFINITION_URL_0);

		//execute
		chain.evictFromCache(structureDefinition);

		//validate
		verify(myValidationSupport0, times(1)).evictFromCache(structureDefinition);
		verify(myValidationSupport1, times(1)).evictFromCache(structureDefinition);
		verify(myValidationSupport2, times(1)).evictFromCache(structureDefinition);
	}

	@Test
	public void testMissingContext() {
		when(myValidationSupport0.getFhirContext()).thenReturn(null);

		try {
			new ValidationSupportChain(myValidationSupport0);
		} catch (ConfigurationException e) {
			assertEquals(Msg.code(708) + "Can not add validation support: getFhirContext() returns null", e.getMessage());
		}
	}

	@Test
	public void fetchBinary_normally_returnsExpectedBinaries() {
		// Setup
		final byte[] EXPECTED_BINARY_CONTENT_1 = "dummyBinaryContent1".getBytes();
		final byte[] EXPECTED_BINARY_CONTENT_2 = "dummyBinaryContent2".getBytes();
		final String EXPECTED_BINARY_KEY_1 = "dummyBinaryKey1";
		final String EXPECTED_BINARY_KEY_2 = "dummyBinaryKey2";
		prepareMock(myValidationSupport0);
		prepareMock(myValidationSupport1);
		createMockValidationSupportWithSingleBinary(myValidationSupport0, EXPECTED_BINARY_KEY_1, EXPECTED_BINARY_CONTENT_1);
		createMockValidationSupportWithSingleBinary(myValidationSupport1, EXPECTED_BINARY_KEY_2, EXPECTED_BINARY_CONTENT_2);

		// Test
		ValidationSupportChain validationSupportChain = new ValidationSupportChain(myValidationSupport0, myValidationSupport1);
		final byte[] actualBinaryContent1 = validationSupportChain.fetchBinary(EXPECTED_BINARY_KEY_1);
		final byte[] actualBinaryContent2 = validationSupportChain.fetchBinary(EXPECTED_BINARY_KEY_2);

		// Verify
		assertThat(actualBinaryContent1).containsExactly(EXPECTED_BINARY_CONTENT_1);
		assertThat(actualBinaryContent2).containsExactly(EXPECTED_BINARY_CONTENT_2);
		assertNull(validationSupportChain.fetchBinary("nonExistentKey"));
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testValidateCode_WithValueSetUrl(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test
		IValidationSupport.CodeValidationResult result = chain.validateCode(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, VALUE_SET_URL_0);

		// Verify
		verify(myValidationSupport0, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
		verify(myValidationSupport1, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
		verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
		verify(myValidationSupport0, never()).validateCode(any(), any(), any());
		verify(myValidationSupport1, times(1)).validateCode(any(), any(), any());
		verify(myValidationSupport2, never()).validateCode(any(), any(), any());

		// Setup for second execution (should use cache this time)
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test again (should use cache)
		IValidationSupport.CodeValidationResult result2 = chain.validateCode(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, VALUE_SET_URL_0);

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verifyNoInteractions(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		} else {
			assertNotSame(result, result2);
			verify(myValidationSupport0, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport1, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport0, never()).validateCode(any(), any(), any());
			verify(myValidationSupport1, times(1)).validateCode(any(), any(), any());
			verify(myValidationSupport2, never()).validateCode(any(), any(), any());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testValidateCode_WithoutValueSetUrl(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test
		IValidationSupport.CodeValidationResult result = chain.validateCode(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, null);

		// Verify
		verify(myValidationSupport0, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
		verify(myValidationSupport1, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
		verify(myValidationSupport2, never()).isCodeSystemSupported(any(), any(), any());
		verify(myValidationSupport0, never()).validateCode(any(), any(), any());
		verify(myValidationSupport1, times(1)).validateCode(any(), any(), any());
		verify(myValidationSupport2, never()).validateCode(any(), any(), any());

		// Setup for second execution (should use cache this time)
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test again (should use cache)
		IValidationSupport.CodeValidationResult result2 = chain.validateCode(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, null);

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verifyNoInteractions(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		} else {
			assertNotSame(result, result2);
			verify(myValidationSupport0, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
			verify(myValidationSupport1, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
			verify(myValidationSupport2, never()).isCodeSystemSupported(any(), any(), any());
			verify(myValidationSupport0, never()).validateCode(any(), any(), any());
			verify(myValidationSupport1, times(1)).validateCode(any(), any(), any());
			verify(myValidationSupport2, never()).validateCode(any(), any(), any());
		}
	}

	/**
	 * The older signature has no version parameter, so a caller naming a version can only pack it into the
	 * code system as "system|version". The chain has to split that back out when it builds the request, or
	 * the packed string reaches the downstream support as the code system URL and the version is lost - and
	 * a link which synthesises a compose include from it, as InMemoryTerminologyServerValidationSupport
	 * does, ends up with a pipe inside ConceptSetComponent.system and no version at all.
	 */
	// Created by Claude Opus 5
	@Test
	public void validateCode_codeSystemPackedWithItsVersion_splitsTheVersionOutIntoTheRequest() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test
		chain.validateCode(newValidationCtx(chain), new ConceptValidationOptions(),
			CODE_SYSTEM_URL_0 + "|" + CODE_SYSTEM_VERSION_0, CODE_0, DISPLAY_0, null);

		// Verify
		verify(myValidationSupport0, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
		verify(myValidationSupport0, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, CODE_SYSTEM_VERSION_0, CODE_0, DISPLAY_0, null)));
	}

	/**
	 * A caller who named a version needs to see it in the message, or they cannot tell which version was the
	 * one not found. Whether the code system is known at all is still decided on the URL alone.
	 */
	// Created by Claude Opus 5
	@Test
	public void validateCode_codeSystemIsUnknown_namesTheRequestedVersionInTheMessage() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport0.fetchCodeSystem(eq(CODE_SYSTEM_URL_0), isNull())).thenReturn(null);

		// Test
		IValidationSupport.CodeValidationResult result = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_0);

		// Verify
		assertNotNull(result);
		assertThat(result.getMessage()).contains(CODE_SYSTEM_URL_0 + "|" + CODE_SYSTEM_VERSION_0);
		assertThat(result.getUnknownSystems()).containsExactly(CODE_SYSTEM_URL_0 + "|" + CODE_SYSTEM_VERSION_0);
		// the existence probe asks for the URL with no version
		verify(myValidationSupport0, times(1)).fetchCodeSystem(eq(CODE_SYSTEM_URL_0), isNull());
	}

	/**
	 * A code system known only at another version than the one requested is reported as unknown at that version,
	 * so {@code x-caused-by-unknown-system} names the version that was not found.
	 */
	// Created by Claude Opus 5.5
	@Test
	public void validateCode_codeSystemKnownOnlyAtAnotherVersion_reportsTheVersionAsUnknown() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport0.fetchCodeSystem(eq(CODE_SYSTEM_URL_0), isNull()))
			.thenReturn(new CodeSystem().setUrl(CODE_SYSTEM_URL_0).setVersion(CODE_SYSTEM_VERSION_1));
		when(myValidationSupport0.fetchCodeSystem(eq(CODE_SYSTEM_URL_0), eq(CODE_SYSTEM_VERSION_0))).thenReturn(null);

		// Test
		IValidationSupport.CodeValidationResult result = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_0);

		// Verify
		assertNotNull(result);
		assertFalse(result.isOk());
		assertThat(result.getMessage()).contains("version '" + CODE_SYSTEM_VERSION_0 + "' could not be found");
		assertThat(result.getUnknownSystems()).containsExactly(CODE_SYSTEM_URL_0 + "|" + CODE_SYSTEM_VERSION_0);
	}

	/**
	 * The cache key has to carry the code system version, or a code validated against one version answers for
	 * every other version of the same system - which would defeat the version being passed at all.
	 */
	// Created by Claude Opus 5
	@Test
	public void validateCode_differentCodeSystemVersions_areNotAnsweredFromOneCacheEntry() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test
		IValidationSupport.CodeValidationResult version0 = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_0);
		IValidationSupport.CodeValidationResult version1 = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_1);
		IValidationSupport.CodeValidationResult version0Again = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_0);

		// Verify
		assertNotSame(version0, version1);
		assertSame(version0, version0Again);
		verify(myValidationSupport0, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, CODE_SYSTEM_VERSION_0, CODE_0, DISPLAY_0, null)));
		verify(myValidationSupport0, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, CODE_SYSTEM_VERSION_1, CODE_0, DISPLAY_0, null)));
	}

	/**
	 * Two validation support modules hold the same code system at different versions - a PrePopulated module
	 * with one version and a remote terminology module with another, say. The chain picks which module
	 * answers by asking each whether it supports the system, so while that question named no version, the
	 * first module holding the system answered every request whatever version was asked for, and re-ordering
	 * the chain silently changed validation outcomes.
	 */
	// Created by Claude Opus 5
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void validateCode_twoModulesHoldDifferentVersionsOfOneCodeSystem_answersFromTheModuleHoldingTheRequestedVersion(
			boolean theModuleHoldingTheRequestedVersionComesFirst) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1);
		IValidationSupport.CodeValidationResult resultFromRequestedVersion = new IValidationSupport.CodeValidationResult();

		// support0 holds only version 0, support1 only version 1
		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), eq(CODE_SYSTEM_VERSION_0))).thenReturn(true);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), eq(CODE_SYSTEM_VERSION_1))).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any(ValidateCodeRequest.class)))
			.thenReturn(resultFromRequestedVersion);

		ValidationSupportChain chain = theModuleHoldingTheRequestedVersionComesFirst
			? new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport1, myValidationSupport0)
			: new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0, myValidationSupport1);

		// Test
		IValidationSupport.CodeValidationResult outcome = validateCodeWithVersion(chain, CODE_SYSTEM_VERSION_1);

		// Verify
		assertSame(resultFromRequestedVersion, outcome);
		verify(myValidationSupport0, never()).validateCode(any(), any(), any(ValidateCodeRequest.class));
		verify(myValidationSupport1, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, CODE_SYSTEM_VERSION_1, CODE_0, DISPLAY_0, null)));
	}

	/**
	 * validateCodeInValueSet keys on ValueSet.url, which is the same string for every version of a value set.
	 * Two versions can include different code system versions, so their answers legitimately differ and the
	 * version has to be part of the key as well.
	 */
	// Created by Claude Opus 5
	@Test
	public void validateCodeInValueSet_differentValueSetVersions_areNotAnsweredFromOneCacheEntry() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.validateCodeInValueSet(any(), any(), any(), any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test
		IValidationSupport.CodeValidationResult version0 = validateCodeInValueSetVersion(chain, VALUE_SET_VERSION_0);
		IValidationSupport.CodeValidationResult version1 = validateCodeInValueSetVersion(chain, VALUE_SET_VERSION_1);
		IValidationSupport.CodeValidationResult version0Again = validateCodeInValueSetVersion(chain, VALUE_SET_VERSION_0);

		// Verify
		assertNotSame(version0, version1);
		assertSame(version0, version0Again);
		verify(myValidationSupport0, times(2)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
	}

	/**
	 * validateCode names no value set version of its own - the key is built with null - because any version
	 * lives inside theValueSetUrl, which JpaResourceDaoValueSet and TermReadSvcImpl both pass as
	 * "url|version". The two forms therefore have to remain distinct entries.
	 */
	// Created by Claude Opus 5
	@Test
	public void validateCode_valueSetUrlWithAndWithoutVersion_areNotAnsweredFromOneCacheEntry() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);

		when(myValidationSupport0.isValueSetSupported(any(), any(), any())).thenReturn(true);
		when(myValidationSupport0.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		String versionedValueSetUrl = VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_0;

		// Test
		IValidationSupport.CodeValidationResult unversioned = validateCodeInValueSetUrl(chain, VALUE_SET_URL_0);
		IValidationSupport.CodeValidationResult versioned = validateCodeInValueSetUrl(chain, versionedValueSetUrl);
		IValidationSupport.CodeValidationResult unversionedAgain = validateCodeInValueSetUrl(chain, VALUE_SET_URL_0);

		// Verify
		assertNotSame(unversioned, versioned);
		assertSame(unversioned, unversionedAgain);
		verify(myValidationSupport0, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, null, CODE_0, DISPLAY_0, VALUE_SET_URL_0)));
		verify(myValidationSupport0, times(1))
			.validateCode(any(), any(), eq(new ValidateCodeRequest(CODE_SYSTEM_URL_0, null, CODE_0, DISPLAY_0, versionedValueSetUrl)));
	}

	/**
	 * A version packed into the canonical has to reach the module as its own argument, or a module which can
	 * resolve a specific version never gets told which one was asked for.
	 */
	// Created by Claude Opus 5
	@Test
	public void fetchValueSet_versionedCanonical_asksTheModuleForUrlAndVersion() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		ValueSet valueSet = new ValueSet();
		when(myValidationSupport0.fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0))).thenReturn(valueSet);

		// Test
		IBaseResource result = chain.fetchValueSet(VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_0);

		// Verify
		assertSame(valueSet, result);
		verify(myValidationSupport0, times(1)).fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0));
	}

	/**
	 * Two versions of one canonical are two different resources, so they cannot share a cache entry.
	 */
	// Created by Claude Opus 5
	@Test
	public void fetchValueSet_differentVersions_areNotAnsweredFromOneCacheEntry() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		when(myValidationSupport0.fetchValueSet(eq(VALUE_SET_URL_0), any())).thenAnswer(t -> new ValueSet());

		// Test
		IBaseResource version0 = chain.fetchValueSet(VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_0);
		IBaseResource version1 = chain.fetchValueSet(VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_1);
		IBaseResource unversioned = chain.fetchValueSet(VALUE_SET_URL_0);
		IBaseResource version0Again = chain.fetchValueSet(VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_0);

		// Verify
		assertNotSame(version0, version1);
		assertNotSame(version0, unversioned);
		assertSame(version0, version0Again);
		verify(myValidationSupport0, times(3)).fetchValueSet(eq(VALUE_SET_URL_0), any());
	}

	// Created by Claude Opus 5
	@Test
	public void fetchStructureDefinition_versionedCanonical_asksTheModuleForUrlAndVersion() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		StructureDefinition structureDefinition = new StructureDefinition();
		when(myValidationSupport0.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq(RESOURCE_VERSION_0)))
			.thenReturn(structureDefinition);

		// Test
		IBaseResource result = chain.fetchStructureDefinition(STRUCTURE_DEFINITION_URL_0 + "|" + RESOURCE_VERSION_0);

		// Verify
		assertSame(structureDefinition, result);
		verify(myValidationSupport0, times(1))
			.fetchStructureDefinition(eq(STRUCTURE_DEFINITION_URL_0), eq(RESOURCE_VERSION_0));
	}

	/**
	 * fetchResource routes the types with a dedicated fetch method to it, so that both entry points share one
	 * cache entry. The version has to survive that routing.
	 */
	// Created by Claude Opus 5
	@Test
	public void fetchResource_versionedCanonical_asksTheModuleForUrlAndVersion() {
		// Setup
		prepareMock(myValidationSupport0);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(true), myValidationSupport0);
		ValueSet valueSet = new ValueSet();
		ListResource list = new ListResource();
		when(myValidationSupport0.fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0))).thenReturn(valueSet);
		when(myValidationSupport0.fetchResource(eq(ListResource.class), eq("http://foo"), eq(RESOURCE_VERSION_0)))
			.thenReturn(list);

		// Test
		IBaseResource routedToValueSet = chain.fetchResource(ValueSet.class, VALUE_SET_URL_0 + "|" + VALUE_SET_VERSION_0);
		IBaseResource fetchedByType = chain.fetchResource(ListResource.class, "http://foo|" + RESOURCE_VERSION_0);

		// Verify
		assertSame(valueSet, routedToValueSet);
		assertSame(list, fetchedByType);
		verify(myValidationSupport0, times(1)).fetchValueSet(eq(VALUE_SET_URL_0), eq(VALUE_SET_VERSION_0));
		verify(myValidationSupport0, times(1))
			.fetchResource(eq(ListResource.class), eq("http://foo"), eq(RESOURCE_VERSION_0));
	}

	// Created by Claude Opus 5
	private IValidationSupport.CodeValidationResult validateCodeInValueSetUrl(
			ValidationSupportChain theChain, String theValueSetUrl) {
		return theChain.validateCode(
			newValidationCtx(theChain), new ConceptValidationOptions(),
			new ValidateCodeRequest(CODE_SYSTEM_URL_0, null, CODE_0, DISPLAY_0, theValueSetUrl));
	}

	// Created by Claude Opus 5
	private IValidationSupport.CodeValidationResult validateCodeWithVersion(
			ValidationSupportChain theChain, String theCodeSystemVersion) {
		return theChain.validateCode(
			newValidationCtx(theChain), new ConceptValidationOptions(),
			new ValidateCodeRequest(CODE_SYSTEM_URL_0, theCodeSystemVersion, CODE_0, DISPLAY_0, null));
	}

	// Created by Claude Opus 5
	private IValidationSupport.CodeValidationResult validateCodeInValueSetVersion(
			ValidationSupportChain theChain, String theValueSetVersion) {
		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(VALUE_SET_URL_0);
		valueSet.setVersion(theValueSetVersion);
		return theChain.validateCodeInValueSet(
			newValidationCtx(theChain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, valueSet);
	}

	@ParameterizedTest
	@CsvSource({
		"true,  true",
		"true,  false",
		"false, true",
		"false, false",
	})
	public void testValidateCodeInValueSet(boolean theUseCache, boolean theValueSetHasUrl) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCodeInValueSet(any(), any(), any(), any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		ValueSet inputValueSet = new ValueSet();
		if (theValueSetHasUrl) {
			inputValueSet.setUrl(VALUE_SET_URL_0);
		}

		// Test
		IValidationSupport.CodeValidationResult result = chain.validateCodeInValueSet(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, inputValueSet);

		// Verify
		if (theValueSetHasUrl) {
			verify(myValidationSupport0, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport1, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport0, never()).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			verify(myValidationSupport1, times(1)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			verify(myValidationSupport2, never()).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
		} else {
			verify(myValidationSupport0, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport1, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
			verify(myValidationSupport0, times(1)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			verify(myValidationSupport1, times(1)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			verify(myValidationSupport2, never()).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
		}

		// Setup for second execution (should use cache this time)
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCodeInValueSet(any(), any(), any(), any(), any(), any())).thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Test again (should use cache)
		IValidationSupport.CodeValidationResult result2 = chain.validateCodeInValueSet(newValidationCtx(chain), new ConceptValidationOptions(), CODE_SYSTEM_URL_0, CODE_0, DISPLAY_0, inputValueSet);

		// Verify
		if (theUseCache && theValueSetHasUrl) {
			assertSame(result, result2);
			if (theValueSetHasUrl) {
				verify(myValidationSupport0, times(1)).getFhirContext();
			}
			verifyNoMoreInteractions(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		} else {
			assertNotSame(result, result2);
			if (theValueSetHasUrl) {
				verify(myValidationSupport0, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport1, times(1)).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport0, never()).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			} else {
				verify(myValidationSupport0, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport1, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport2, never()).isValueSetSupported(any(), eq(VALUE_SET_URL_0), any());
				verify(myValidationSupport0, times(1)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			}

			verify(myValidationSupport1, times(1)).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
			verify(myValidationSupport2, never()).validateCodeInValueSet(any(), any(), any(), any(), any(), any());
		}
	}

	@ParameterizedTest
	@CsvSource({
		"true,  true",
		"true,  false",
		"false, true",
		"false, false",
	})
	public void testExpandValueSet_ValueSetParam(boolean theUseCache, boolean theValueSetHasUrl) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.expandValueSet(any(), any(), any(IBaseResource.class))).thenReturn(null);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.expandValueSet(any(), any(), any(IBaseResource.class))).thenAnswer(t -> new IValidationSupport.ValueSetExpansionOutcome(new ValueSet()));

		ValueSet valueSetToExpand = new ValueSet();
		if (theValueSetHasUrl) {
			valueSetToExpand.setId("123");
			valueSetToExpand.setUrl("http://foo");
		}

		// Test
		IValidationSupport.ValueSetExpansionOutcome result = chain.expandValueSet(newValidationCtx(chain), new ValueSetExpansionOptions(), valueSetToExpand);

		// Verify
		verify(myValidationSupport0, times(1)).expandValueSet(any(), any(), any(IBaseResource.class));
		verify(myValidationSupport1, times(1)).expandValueSet(any(), any(), any(IBaseResource.class));
		verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(IBaseResource.class));

		// Test again (should use cache)
		IValidationSupport.ValueSetExpansionOutcome result2 = chain.expandValueSet(newValidationCtx(chain), new ValueSetExpansionOptions(), valueSetToExpand);

		// Verify
		if (theUseCache && theValueSetHasUrl) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).expandValueSet(any(), any(), any(IBaseResource.class));
			verify(myValidationSupport1, times(1)).expandValueSet(any(), any(), any(IBaseResource.class));
			verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(IBaseResource.class));
		} else {
			verify(myValidationSupport0, times(2)).expandValueSet(any(), any(), any(IBaseResource.class));
			verify(myValidationSupport1, times(2)).expandValueSet(any(), any(), any(IBaseResource.class));
			verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(IBaseResource.class));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testExpandValueSet_StringParam(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.expandValueSet(any(), any(), any(String.class))).thenReturn(null);
		when(myValidationSupport1.isValueSetSupported(any(), eq(VALUE_SET_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.expandValueSet(any(), any(), any(String.class))).thenAnswer(t -> new IValidationSupport.ValueSetExpansionOutcome(new ValueSet()));

		// Test
		IValidationSupport.ValueSetExpansionOutcome result = chain.expandValueSet(newValidationCtx(chain), new ValueSetExpansionOptions(), VALUE_SET_URL_0);

		// Verify
		verify(myValidationSupport0, times(1)).expandValueSet(any(), any(), any(String.class));
		verify(myValidationSupport1, times(1)).expandValueSet(any(), any(), any(String.class));
		verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(String.class));

		// Test again (should use cache)
		IValidationSupport.ValueSetExpansionOutcome result2 = chain.expandValueSet(newValidationCtx(chain), new ValueSetExpansionOptions(), VALUE_SET_URL_0);

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).expandValueSet(any(), any(), any(String.class));
			verify(myValidationSupport1, times(1)).expandValueSet(any(), any(), any(String.class));
			verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(String.class));
		} else {
			verify(myValidationSupport0, times(2)).expandValueSet(any(), any(), any(String.class));
			verify(myValidationSupport1, times(2)).expandValueSet(any(), any(), any(String.class));
			verify(myValidationSupport2, times(0)).expandValueSet(any(), any(), any(String.class));
		}
	}

	@Test
	public void testFetchAllNonBaseStructureDefinitions() {
		// Setup
		prepareMock(myValidationSupport0);

		StructureDefinition sd0 = (StructureDefinition) new StructureDefinition().setId("SD0");
		StructureDefinition sd1 = (StructureDefinition) new StructureDefinition().setId("SD1");
		StructureDefinition sd2 = (StructureDefinition) new StructureDefinition().setId("SD2");
		List<IBaseResource> responses = Collections.synchronizedList(Lists.newArrayList(
			sd0, sd1, sd2
		));

		// Each time this is called it will return a slightly shorter list
		when(myValidationSupport0.fetchAllNonBaseStructureDefinitions()).thenAnswer(t -> {
			Thread.sleep(1000);
			return new ArrayList<>(responses);
		});

		final ValidationSupportChain.CacheConfiguration cacheTimeouts = ValidationSupportChain.CacheConfiguration
			.defaultValues()
			.setCacheTimeout(Duration.ofMillis(500));
		ValidationSupportChain chain = new ValidationSupportChain(cacheTimeouts, myValidationSupport0);

		// First call should return the full list
		assertEquals(3, chain.fetchAllNonBaseStructureDefinitions().size());
		assertEquals(3, chain.fetchAllNonBaseStructureDefinitions().size());

		// Remove one from the backing list and wait for the cache to expire
		responses.remove(0);
		TestUtil.sleepAtLeast(750);

		// The cache is expired, but we should still return the old list and
		// start a background job to update the backing list
		assertEquals(3, chain.fetchAllNonBaseStructureDefinitions().size());

		// Eventually we should refresh
		await().until(() -> chain.fetchAllNonBaseStructureDefinitions().size(), t -> t == 2);
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testFetchAllSearchParameters(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.fetchAllSearchParameters()).thenReturn(List.of(
			new SearchParameter().setId("01"),
			new SearchParameter().setId("02")
		));
		when(myValidationSupport1.fetchAllSearchParameters()).thenReturn(List.of(
			new SearchParameter().setId("11"),
			new SearchParameter().setId("12")
		));
		when(myValidationSupport2.fetchAllSearchParameters()).thenReturn(null);
		ValidationSupportChain.CacheConfiguration cache = theUseCache ? ValidationSupportChain.CacheConfiguration.defaultValues() : ValidationSupportChain.CacheConfiguration.disabled();
		ValidationSupportChain chain = new ValidationSupportChain(cache, myValidationSupport0, myValidationSupport1, myValidationSupport2);

		// Test
		List<IBaseResource> actual = chain.fetchAllSearchParameters();

		// Verify
		assert actual != null;
		assertThat(actual.stream().map(t -> t.getIdElement().getIdPart()).toList()).asList().containsExactly(
			"01", "02", "11", "12"
		);
		verify(myValidationSupport0, times(1)).fetchAllSearchParameters();
		verify(myValidationSupport1, times(1)).fetchAllSearchParameters();
		verify(myValidationSupport2, times(1)).fetchAllSearchParameters();

		// Test a second time
		actual = chain.fetchAllSearchParameters();

		// Verify
		assert actual != null;
		assertThat(actual.stream().map(t -> t.getIdElement().getIdPart()).toList()).asList().containsExactly(
			"01", "02", "11", "12"
		);
		if (theUseCache) {
			verify(myValidationSupport0, times(1)).fetchAllSearchParameters();
			verify(myValidationSupport1, times(1)).fetchAllSearchParameters();
			verify(myValidationSupport2, times(1)).fetchAllSearchParameters();
		} else {
			verify(myValidationSupport0, times(2)).fetchAllSearchParameters();
			verify(myValidationSupport1, times(2)).fetchAllSearchParameters();
			verify(myValidationSupport2, times(2)).fetchAllSearchParameters();
		}

	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testLookupCode(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.lookupCode(any(), any(LookupCodeRequest.class))).thenReturn(null);
		when(myValidationSupport1.lookupCode(any(), any(LookupCodeRequest.class))).thenAnswer(t -> new IValidationSupport.LookupCodeResult());

		// Test
		IValidationSupport.LookupCodeResult result = chain.lookupCode(newValidationCtx(chain), new LookupCodeRequest(CODE_SYSTEM_URL_0, CODE_0));

		// Verify
		verify(myValidationSupport0, times(1)).lookupCode(any(), any(LookupCodeRequest.class));
		verify(myValidationSupport1, times(1)).lookupCode(any(), any(LookupCodeRequest.class));
		verify(myValidationSupport2, times(0)).lookupCode(any(), any(LookupCodeRequest.class));

		// Test again (should use cache)
		IValidationSupport.LookupCodeResult result2 = chain.lookupCode(newValidationCtx(chain), new LookupCodeRequest(CODE_SYSTEM_URL_0, CODE_0));

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).lookupCode(any(), any(LookupCodeRequest.class));
			verify(myValidationSupport1, times(1)).lookupCode(any(), any(LookupCodeRequest.class));
			verify(myValidationSupport2, times(0)).lookupCode(any(), any(LookupCodeRequest.class));
		} else {
			verify(myValidationSupport0, times(2)).lookupCode(any(), any(LookupCodeRequest.class));
			verify(myValidationSupport1, times(2)).lookupCode(any(), any(LookupCodeRequest.class));
			verify(myValidationSupport2, times(0)).lookupCode(any(), any(LookupCodeRequest.class));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testFetchValueSet(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.fetchValueSet(any(), any())).thenReturn(null);
		when(myValidationSupport1.fetchValueSet(any(), any())).thenAnswer(t -> new ValueSet());

		// Test
		IBaseResource result = chain.fetchValueSet(VALUE_SET_URL_0);

		// Verify
		verify(myValidationSupport0, times(1)).fetchValueSet(any(), any());
		verify(myValidationSupport1, times(1)).fetchValueSet(any(), any());
		verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());

		// Test again (should use cache)
		IBaseResource result2 = chain.fetchValueSet(VALUE_SET_URL_0);

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).fetchValueSet(any(), any());
			verify(myValidationSupport1, times(1)).fetchValueSet(any(), any());
			verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());
		} else {
			verify(myValidationSupport0, times(2)).fetchValueSet(any(), any());
			verify(myValidationSupport1, times(2)).fetchValueSet(any(), any());
			verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testResource_ValueSet(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.fetchValueSet(any(), any())).thenReturn(null);
		when(myValidationSupport1.fetchValueSet(any(), any())).thenAnswer(t -> new ValueSet());

		// Test
		IBaseResource result = chain.fetchResource(ValueSet.class, VALUE_SET_URL_0);

		// Verify
		verify(myValidationSupport0, times(1)).fetchValueSet(any(), any());
		verify(myValidationSupport1, times(1)).fetchValueSet(any(), any());
		verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());

		// Test again (should use cache)
		IBaseResource result2 = chain.fetchResource(ValueSet.class, VALUE_SET_URL_0);

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).fetchValueSet(any(), any());
			verify(myValidationSupport1, times(1)).fetchValueSet(any(), any());
			verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());
		} else {
			verify(myValidationSupport0, times(2)).fetchValueSet(any(), any());
			verify(myValidationSupport1, times(2)).fetchValueSet(any(), any());
			verify(myValidationSupport2, times(0)).fetchValueSet(any(), any());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testResource_Arbitrary(boolean theUseCache) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.fetchResource(any(), any(), any())).thenReturn(null);
		when(myValidationSupport1.fetchResource(any(), any(), any())).thenAnswer(t -> new ListResource());

		// Test
		IBaseResource result = chain.fetchResource(ListResource.class, "http://foo");

		// Verify
		verify(myValidationSupport0, times(1)).fetchResource(any(), any(), any());
		verify(myValidationSupport1, times(1)).fetchResource(any(), any(), any());
		verify(myValidationSupport2, times(0)).fetchResource(any(), any(), any());

		// Test again (should use cache)
		IBaseResource result2 = chain.fetchResource(ListResource.class, "http://foo");

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).fetchResource(any(), any(), any());
			verify(myValidationSupport1, times(1)).fetchResource(any(), any(), any());
			verify(myValidationSupport2, times(0)).fetchResource(any(), any(), any());
		} else {
			verify(myValidationSupport0, times(2)).fetchResource(any(), any(), any());
			verify(myValidationSupport1, times(2)).fetchResource(any(), any(), any());
			verify(myValidationSupport2, times(0)).fetchResource(any(), any(), any());
		}
	}

	@ParameterizedTest
	@CsvSource({
		"false, false",
		"false, true",
		"true, true",
		"true, false"})
	public void testTranslateCode(boolean theUseCache, boolean theWithCodingInInput) {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);

		when(myValidationSupport0.translateConcept(any())).thenReturn(null);
		TranslateConceptResults backingResult1 = new TranslateConceptResults();
		backingResult1.setMessage("Message 1");
		backingResult1.setResult(true);
		backingResult1.getResults().add(new TranslateConceptResult().setCode("A"));
		when(myValidationSupport1.translateConcept(any())).thenReturn(backingResult1);
		TranslateConceptResults backingResult2 = new TranslateConceptResults();
		backingResult2.setMessage("Message 2");
		backingResult2.setResult(true);
		backingResult2.getResults().add(new TranslateConceptResult().setCode("B"));
		when(myValidationSupport2.translateConcept(any())).thenReturn(backingResult2);

		// Test

		TranslateConceptResults result = chain.translateConcept(createTranslateCodeRequest(theWithCodingInInput));

		// Verify
		assertEquals("Message 1", result.getMessage());
		assertTrue(result.getResult());
		assertEquals(2, result.getResults().size());
		verify(myValidationSupport0, times(1)).translateConcept(any());
		verify(myValidationSupport1, times(1)).translateConcept(any());
		verify(myValidationSupport2, times(1)).translateConcept(any());

		// Test again
		TranslateConceptResults result2 = chain.translateConcept(createTranslateCodeRequest(theWithCodingInInput));

		// Verify
		if (theUseCache) {
			assertSame(result, result2);
			verify(myValidationSupport0, times(1)).translateConcept(any());
			verify(myValidationSupport1, times(1)).translateConcept(any());
			verify(myValidationSupport2, times(1)).translateConcept(any());
		} else {
			assertNotSame(result, result2);
			verify(myValidationSupport0, times(2)).translateConcept(any());
			verify(myValidationSupport1, times(2)).translateConcept(any());
			verify(myValidationSupport2, times(2)).translateConcept(any());
		}
	}

	private  IValidationSupport.TranslateCodeRequest createTranslateCodeRequest(boolean theWithCodingInInput) {
		IValidationSupport.TranslateCodeRequest request;
		if (theWithCodingInInput) {
			Coding coding = new Coding()
				.setSystem("coding_system")
				.setCode("coding_code");

			request = new IValidationSupport.TranslateCodeRequest(List.of(coding), CODE_SYSTEM_URL_0);
		}
		else {
			request = new IValidationSupport.TranslateCodeRequest(List.of(), CODE_SYSTEM_URL_0);
		}
		return request;
	}

	/**
	 * Verify that OpenTelemetry metrics are generated correctly
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	public void testMetrics(boolean theUseCache) {
		LibraryTestRunner libraryTestRunner = LibraryTestRunner.instance();

		/*
		 * As of version 2.10.0 of the opentelemetry-testing-common library,
		 * the following doesn't actually clear the stored metrics. Hopefully
		 * this will be fixed in a future release.
		 */
		libraryTestRunner.clearAllExportedData();

		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.fetchStructureDefinition(eq("http://foo"), isNull())).thenReturn(new StructureDefinition().setUrl("http://foo"));
		ValidationSupportChain chain = new ValidationSupportChain(newCacheConfiguration(theUseCache), myValidationSupport0, myValidationSupport1, myValidationSupport2);
		chain.setName("FOO_NAME");

		chain.start();
		try {
			if (theUseCache) {
				assertEquals(5000L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.EXPIRING_CACHE_MAXIMUM_SIZE));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.EXPIRING_CACHE_CURRENT_ENTRIES));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.NON_EXPIRING_CACHE_CURRENT_ENTRIES));
			} else {
				assertEquals(0L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.EXPIRING_CACHE_MAXIMUM_SIZE));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.EXPIRING_CACHE_CURRENT_ENTRIES));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, ValidationSupportChainMetrics.NON_EXPIRING_CACHE_CURRENT_ENTRIES));
			}

			// Test
			assertNotNull(chain.fetchStructureDefinition("http://foo"));

			// Verify
			if (theUseCache) {
				assertEquals(5000L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.expiring_cache.maximum_size"));
				assertEquals(1L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.expiring_cache.current_entries"));
				assertEquals(1L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.non_expiring_cache.current_entries"));
			} else {
				assertEquals(0L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.expiring_cache.maximum_size"));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.expiring_cache.current_entries"));
				assertEquals(0L, getLastMetricValue(libraryTestRunner, "io.hapifhir.validation_support_chain.non_expiring_cache.current_entries"));
			}
		} finally {
			chain.stop();
		}
	}


	@Test
	public void testModifyingServiceInvalidatesCache() {
		// Setup
		prepareMock(myValidationSupport0, myValidationSupport1, myValidationSupport2);
		when(myValidationSupport0.isCodeSystemSupported(any(), eq("http://foo"), any())).thenReturn(true);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq("http://foo"), any())).thenReturn(true);

		ValidationSupportChain svc = new ValidationSupportChain(myValidationSupport0, myValidationSupport1);
		assertTrue(svc.isCodeSystemSupported(newValidationCtx(svc), "http://foo"));

		// Test
		svc.addValidationSupport(myValidationSupport2);
		when(myValidationSupport0.isCodeSystemSupported(any(), eq("http://foo"), any())).thenReturn(false);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq("http://foo"), any())).thenReturn(false);
		when(myValidationSupport2.isCodeSystemSupported(any(), eq("http://foo"), any())).thenReturn(false);
		boolean actual = svc.isCodeSystemSupported(newValidationCtx(svc), "http://foo");

		// Verify
		assertFalse(actual);
	}

	@Test
	void testRemoveValidationSupport_removesValidatorAndInvalidatesCache() {
		// Setup with caching enabled
		prepareMock(myValidationSupport0, myValidationSupport1);
		ValidationSupportChain chain = new ValidationSupportChain(
			ValidationSupportChain.CacheConfiguration.defaultValues(),
			myValidationSupport0,
			myValidationSupport1
		);

		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// First validation call - should use support1 and cache result
		IValidationSupport.CodeValidationResult result1 = chain.validateCode(
			newValidationCtx(chain),
			new ConceptValidationOptions(),
			CODE_SYSTEM_URL_0,
			CODE_0,
			DISPLAY_0,
			null
		);
		assertNotNull(result1);
		verify(myValidationSupport1, times(1)).validateCode(any(), any(), any());

		// Second validation call - should hit cache
		prepareMock(myValidationSupport0, myValidationSupport1);
		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(false);
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);

		IValidationSupport.CodeValidationResult result2 = chain.validateCode(
			newValidationCtx(chain),
			new ConceptValidationOptions(),
			CODE_SYSTEM_URL_0,
			CODE_0,
			DISPLAY_0,
			null
		);

		// Should be same instance from cache
		assertSame(result1, result2);
		verifyNoInteractions(myValidationSupport0, myValidationSupport1);

		// Remove myValidationSupport1 - this should invalidate caches AND remove from chain
		chain.removeValidationSupport(myValidationSupport1);

		// Setup BOTH validators to support the code system - only support0 should be called
		// since support1 was removed from the chain
		prepareMock(myValidationSupport0, myValidationSupport1);
		when(myValidationSupport0.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport0.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());
		when(myValidationSupport1.isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any())).thenReturn(true);
		when(myValidationSupport1.validateCode(any(), any(), any()))
			.thenAnswer(t -> new IValidationSupport.CodeValidationResult());

		// Third validation call - cache invalidated, should only call support0
		IValidationSupport.CodeValidationResult result3 = chain.validateCode(
			newValidationCtx(chain),
			new ConceptValidationOptions(),
			CODE_SYSTEM_URL_0,
			CODE_0,
			DISPLAY_0,
			null
		);

		// Verify cache was invalidated (different instance)
		assertNotSame(result1, result3);

		// Verify support0 was called (it's still in the chain)
		verify(myValidationSupport0, times(1)).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
		verify(myValidationSupport0, times(1)).validateCode(any(), any(), any());

		// Verify support1 was NOT called (it was removed from the chain)
		verify(myValidationSupport1, never()).isCodeSystemSupported(any(), eq(CODE_SYSTEM_URL_0), any());
		verify(myValidationSupport1, never()).validateCode(any(), any(), any());
	}


	private static long getLastMetricValue(LibraryTestRunner libraryTestRunner, String metricName) {
		List<MetricData> metrics = libraryTestRunner.getExportedMetrics();
		List<MetricData> metricsList = metrics.stream().filter(t -> t.getName().equals(metricName)).toList();
		ourLog.info("Have metrics {}\n * {}", metricName, metricsList.stream().map(t -> t.getData().getPoints().toString()).collect(Collectors.joining("\n * ")));
		MetricData metric = metricsList.get(metricsList.size() - 1);
		assertEquals("io.hapifhir.validation_support_chain", metric.getInstrumentationScopeInfo().getName());
		Data<?> data = metric.getData();
		ArrayList<?> dataPoints = new ArrayList<>(data.getPoints());
		assertEquals(1, dataPoints.size());
		LongPointData pointData = (LongPointData) dataPoints.get(0);
		return pointData.getValue();
	}


	private static ValidationSupportChain.CacheConfiguration newCacheConfiguration(boolean theUseCache) {
		return theUseCache ? ValidationSupportChain.CacheConfiguration.defaultValues() : ValidationSupportChain.CacheConfiguration.disabled();
	}

	@Nonnull
	private static ValidationSupportContext newValidationCtx(ValidationSupportChain validationSupportChain) {
		return new ValidationSupportContext(validationSupportChain);
	}


	private static void prepareMock(IValidationSupport... theMock) {
		reset(theMock);
		for (var mock : theMock) {
			when(mock.getFhirContext()).thenReturn(FhirContext.forR4Cached());
		}
	}

	private static void createMockValidationSupportWithSingleBinary(IValidationSupport theValidationSupport, String theExpectedBinaryKey, byte[] theExpectedBinaryContent) {
		when(theValidationSupport.fetchBinary(theExpectedBinaryKey)).thenReturn(theExpectedBinaryContent);
	}

}
