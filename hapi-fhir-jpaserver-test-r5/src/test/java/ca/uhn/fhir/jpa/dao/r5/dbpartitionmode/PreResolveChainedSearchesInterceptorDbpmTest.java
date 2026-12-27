package ca.uhn.fhir.jpa.dao.r5.dbpartitionmode;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.dao.BaseHapiFhirResourceDao;
import ca.uhn.fhir.jpa.dao.tx.IHapiTransactionService;
import ca.uhn.fhir.jpa.interceptor.PreResolveChainedSearchesInterceptor;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.util.JpaHapiTransactionService;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.util.BundleBuilder;
import jakarta.annotation.Nullable;
import ca.uhn.fhir.rest.api.server.IBundleProvider;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.ClaimResponse;
import org.hl7.fhir.r5.model.Enumerations;
import org.hl7.fhir.r5.model.PractitionerRole;
import org.hl7.fhir.r5.model.Reference;
import org.hl7.fhir.r5.model.SearchParameter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PreResolveChainedSearchesInterceptor} in database partition mode, where a search with a single chained
 * identifier parameter is pre-resolved too. Database partition mode is how sharded databases (e.g. Citus) are
 * deployed, and there the chain's join of {@code HFJ_RES_LINK} and {@code HFJ_SPIDX_TOKEN} is cross-shard and takes
 * seconds, against milliseconds for the same search with a direct reference.
 *
 * @see ca.uhn.fhir.jpa.interceptor.PreResolveChainedSearchesInterceptorTest
 */
@TestPropertySource(properties = {
	JpaConstants.HAPI_DATABASE_PARTITION_MODE + "=true"
})
public class PreResolveChainedSearchesInterceptorDbpmTest extends BaseDbpmResourceProviderR5Test {

	private final AtomicReference<String> myLastSearch = new AtomicReference<>();

	@Autowired
	private PreResolveChainedSearchesInterceptor mySvc;

	@Override
	@BeforeEach
	public void before() throws Exception {
		super.before();
		myPartitionSettings.setDatabasePartitionMode(true);
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setDefaultPartitionId(0);

		registerPartitionInterceptorAndCreatePartitions();
		initResourceTypeCacheFromConfig();
		registerInterceptor(new SearchCaptureInterceptor());
	}

	/**
	 * A conditional write resolves its match URL through {@code MatchResourceUrlService} and
	 * {@code searchForIds()}, not through a search. Its single chained parameter is pre-resolved there, so the chain
	 * never runs as a join.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void testConditionalUpdate_withChainedIdentifierMatchUrl_preResolvesChain(boolean theInTransaction) {
		// Setup
		registerInterceptor(mySvc);
		myPartitionSelectorInterceptor.setNextPartitionId(PARTITION_1);
		createResource("Practitioner", withId("PR0"), withIdentifier("http://license", "0"));
		IIdType roleId = createResource("PractitionerRole", withId("ROLE0"), withReference("practitioner", "Practitioner/PR0"), withActiveFalse()).toUnqualifiedVersionless();

		PractitionerRole update = new PractitionerRole();
		update.setPractitioner(new Reference("Practitioner/PR0"));
		update.setActive(true);
		String matchUrl = "PractitionerRole?practitioner.identifier=http://license|0";

		// Test
		myCaptureQueriesListener.clear();
		if (theInTransaction) {
			BundleBuilder bb = new BundleBuilder(myFhirContext);
			bb.addTransactionUpdateEntry(update).conditional(matchUrl);
			mySystemDao.transaction(mySrd, bb.getBundleTyped());
		} else {
			myPractitionerRoleDao.update(update, matchUrl, mySrd);
		}
		List<String> chainJoinSql = myCaptureQueriesListener.getSelectQueries().stream()
			.map(t -> t.getSql(true, false))
			.filter(t -> t.contains("HFJ_RES_LINK") && t.contains("HFJ_SPIDX_TOKEN"))
			.toList();

		// Verify - the existing PractitionerRole is updated in place
		PractitionerRole updated = myPractitionerRoleDao.read(roleId, mySrd);
		assertThat(updated.getActive()).isTrue();
		assertThat(updated.getIdElement().getVersionIdPart()).isEqualTo("2");

		// Verify - the chain was pre-resolved
		assertThat(myLastSearch.get()).isEqualTo("?practitioner=Practitioner/PR0");
		assertThat(chainJoinSql).isEmpty();
	}

	/**
	 * {@code searchForIds()} pre-resolves a copy of the caller's SearchParameterMap, never the map itself. A transaction
	 * service may run the search once per partition (e.g. a sharded deployment), and each run must start from the
	 * caller's search, not one an earlier run rewrote. Covers both rewrites: the chain replaced by the resolved
	 * reference, and the search marked as matching nothing.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"0", "unknown"})
	void testSearchForIds_withChainedIdentifier_leavesCallersMapUnchanged(String theLicense) {
		// Setup
		registerInterceptor(mySvc);
		myPartitionSelectorInterceptor.setNextPartitionId(PARTITION_1);
		createResource("Practitioner", withId("PR0"), withIdentifier("http://license", "0"));
		createResource("PractitionerRole", withId("ROLE0"), withReference("practitioner", "Practitioner/PR0"));

		SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add(PractitionerRole.SP_PRACTITIONER, new ReferenceParam("identifier", "http://license|" + theLicense));
		String callersSearch = map.toNormalizedQueryString();

		// Test
		myPractitionerRoleDao.searchForIds(map, mySrd);

		// Verify - the hook saw a rewritten search, but the caller's map is as it was passed in
		assertThat(myLastSearch.get()).isNotEqualTo(callersSearch);
		assertThat(map.toNormalizedQueryString()).isEqualTo(callersSearch);
		assertThat(map.isReturnNothing()).isFalse();
	}

	/**
	 * A transaction service may run {@code searchForIds()}'s search once per partition, as a sharded deployment does.
	 * Each run pre-resolves the chain within its own partition, so a partition without the Practitioner must not stop
	 * the partition that holds it, and its PractitionerRole, from matching.
	 */
	@ParameterizedTest
	@ValueSource(ints = {PARTITION_1, PARTITION_2})
	void testSearchForIds_withSearchRunOncePerPartition_findsMatchInWhicheverPartitionHoldsIt(int thePartitionWithData) {
		// Setup - the Practitioner and its PractitionerRole share a partition
		registerInterceptor(mySvc);
		myPartitionSelectorInterceptor.setNextPartitionId(thePartitionWithData);
		createResource("Practitioner", withId("PR0"), withIdentifier("http://license", "0"));
		createResource("PractitionerRole", withId("ROLE0"), withReference("practitioner", "Practitioner/PR0"));
		myPartitionSelectorInterceptor.setNextPartitionId(PARTITION_1, PARTITION_2);

		PerPartitionTransactionService perPartitionTransactionService = new PerPartitionTransactionService();
		myApplicationContext.getAutowireCapableBeanFactory().autowireBean(perPartitionTransactionService);

		// The DAO bean is a proxy, so set the transaction service on the DAO behind it
		BaseHapiFhirResourceDao<?> dao = AopTestUtils.getTargetObject(myPractitionerRoleDao);
		dao.setTransactionService(perPartitionTransactionService);
		try {
			SearchParameterMap map = SearchParameterMap.newSynchronous();
			map.add(PractitionerRole.SP_PRACTITIONER, new ReferenceParam("identifier", "http://license|0"));

			// Test
			List<?> ids = myPractitionerRoleDao.searchForIds(map, mySrd);

			// Verify
			assertThat(ids).hasSize(1);
		} finally {
			dao.setTransactionService(myHapiTransactionService);
		}
	}

	/**
	 * A Bundle can have a token search parameter whose code has a dot (`claimresponse.identifier`) next to a
	 * reference search parameter with the code before the dot (`claimresponse`). A search that uses the dotted code
	 * alone must use the token search parameter and not pre-resolve a chain.
	 */
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testSearch_withDottedTokenParamCodeAlone_findsBundle(boolean theRegisterInterceptor) {
		// Arrange
		myPartitionSelectorInterceptor.setNextPartitionId(PARTITION_1);
		createSearchParam_Bundle(
			"claimresponse",
			Enumerations.SearchParamType.REFERENCE,
			"Bundle.entry.select(resource as ClaimResponse)",
			"ClaimResponse");
		createSearchParam_Bundle(
			"claimresponse.identifier",
			Enumerations.SearchParamType.TOKEN,
			"Bundle.entry.select(resource as ClaimResponse).identifier",
			null);
		if (theRegisterInterceptor) {
			registerInterceptor(mySvc);
		}
		final ClaimResponse claimResponse = new ClaimResponse();
		claimResponse.setId("CR0");
		claimResponse.addIdentifier().setSystem("http://trace").setValue("0");
		final BundleBuilder bundleBuilder = new BundleBuilder(myFhirContext);
		bundleBuilder.setType("collection");
		bundleBuilder.addCollectionEntry(claimResponse);
		final Bundle bundle = bundleBuilder.getBundleTyped();
		bundle.setId("B0");
		myBundleDao.update(bundle, mySrd);

		// Act
		final SearchParameterMap map = SearchParameterMap.newSynchronous();
		map.add("claimresponse", new ReferenceParam("identifier", "http://trace|0"));
		final IBundleProvider result = myBundleDao.search(map, mySrd);

		// Assert
		assertThat(toUnqualifiedVersionlessIdValues(result)).containsExactly("Bundle/B0");
	}

	private void createSearchParam_Bundle(
		String theCode, Enumerations.SearchParamType theType, String theExpression, String theTarget) {
		final SearchParameter searchParameter = new SearchParameter();
		searchParameter.setId("Bundle-" + theCode.replace('.', '-'));
		searchParameter.setCode(theCode);
		searchParameter.setName(theCode);
		searchParameter.setUrl("http://example.org/SearchParameter/Bundle-" + theCode);
		searchParameter.setStatus(Enumerations.PublicationStatus.ACTIVE);
		searchParameter.setType(theType);
		searchParameter.setExpression(theExpression);
		searchParameter.addBase(Enumerations.VersionIndependentResourceTypesAll.BUNDLE);
		if (theTarget != null) {
			searchParameter.addTarget(Enumerations.VersionIndependentResourceTypesAll.fromCode(theTarget));
		}
		createOrUpdateSearchParameter(searchParameter);
	}

	/**
	 * Runs a search once per partition, partition 1 then partition 2, and concatenates the results, the way a sharded
	 * deployment's transaction service runs one search across its shards.
	 */
	private static class PerPartitionTransactionService extends JpaHapiTransactionService {

		@Override
		protected IHapiTransactionService.IExecutionBuilder buildExecutionBuilder(@Nullable RequestDetails theRequestDetails) {
			return new PerPartitionExecutionBuilder(theRequestDetails);
		}

		private class PerPartitionExecutionBuilder extends ExecutionBuilder {

			PerPartitionExecutionBuilder(RequestDetails theRequestDetails) {
				super(theRequestDetails);
			}

			@Override
			public <T> List<T> searchList(IHapiTransactionService.IExecutionCallable<List<T>> theCallback) {
				List<T> retVal = new ArrayList<>();
				for (int partitionId : List.of(PARTITION_1, PARTITION_2)) {
					RequestPartitionId partition = RequestPartitionId.fromPartitionId(partitionId);
					retVal.addAll(execute(() -> theCallback.call(partition)));
				}
				return retVal;
			}
		}
	}

	public class SearchCaptureInterceptor {

		@Hook(value = Pointcut.STORAGE_PRESEARCH_EXECUTED, order = Integer.MAX_VALUE)
		void preSearchExecuted(SearchParameterMap theParamMap) {
			myLastSearch.set(theParamMap.toNormalizedQueryString());
		}

	}
}
