package ca.uhn.fhir.jpa.dao.r5.dbpartitionmode;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.jpa.interceptor.PreResolveChainedSearchesInterceptor;
import ca.uhn.fhir.jpa.model.util.JpaConstants;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.rest.param.ReferenceParam;
import ca.uhn.fhir.util.BundleBuilder;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r5.model.PractitionerRole;
import org.hl7.fhir.r5.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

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

	public class SearchCaptureInterceptor {

		@Hook(value = Pointcut.STORAGE_PRESEARCH_EXECUTED, order = Integer.MAX_VALUE)
		void preSearchExecuted(SearchParameterMap theParamMap) {
			myLastSearch.set(theParamMap.toNormalizedQueryString());
		}

	}
}
