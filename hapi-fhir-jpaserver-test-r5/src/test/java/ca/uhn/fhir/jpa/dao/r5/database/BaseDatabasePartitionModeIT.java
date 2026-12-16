package ca.uhn.fhir.jpa.dao.r5.database;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDaoPatient;
import ca.uhn.fhir.jpa.api.model.ExpungeOptions;
import ca.uhn.fhir.jpa.api.model.ExpungeOutcome;
import ca.uhn.fhir.jpa.dao.TestDaoSearch;
import ca.uhn.fhir.jpa.dao.expunge.ExpungeEverythingService;
import ca.uhn.fhir.jpa.embedded.JpaEmbeddedDatabase;
import ca.uhn.fhir.jpa.entity.PartitionEntity;
import ca.uhn.fhir.jpa.migrate.HapiMigrationStorageSvc;
import ca.uhn.fhir.jpa.migrate.MigrationTaskList;
import ca.uhn.fhir.jpa.migrate.SchemaMigrator;
import ca.uhn.fhir.jpa.migrate.dao.HapiMigrationDao;
import ca.uhn.fhir.jpa.migrate.tasks.HapiFhirJpaMigrationTasks;
import ca.uhn.fhir.jpa.partition.IPartitionLookupSvc;
import ca.uhn.fhir.jpa.search.DatabaseBackedPagingProvider;
import ca.uhn.fhir.jpa.test.BaseJpaTest;
import ca.uhn.fhir.jpa.test.config.TestR5Config;
import ca.uhn.fhir.jpa.util.TestPartitionSelectorInterceptor;
import ca.uhn.fhir.rest.api.EncodingEnum;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.provider.ResourceProviderFactory;
import ca.uhn.fhir.test.utilities.ITestDataBuilder;
import ca.uhn.fhir.test.utilities.SearchTestUtil;
import ca.uhn.fhir.test.utilities.server.RestfulServerConfigurerExtension;
import ca.uhn.fhir.test.utilities.server.RestfulServerExtension;
import ca.uhn.fhir.util.VersionEnum;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.Encounter;
import org.hl7.fhir.r5.model.Observation;
import org.hl7.fhir.r5.model.Patient;
import org.hl7.fhir.r5.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.envers.repository.support.EnversRevisionRepositoryFactoryBean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.Properties;
import java.util.Set;

import static ca.uhn.fhir.jpa.model.util.JpaConstants.HAPI_DATABASE_PARTITION_MODE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(SpringExtension.class)
@EnableJpaRepositories(repositoryFactoryBeanClass = EnversRevisionRepositoryFactoryBean.class)
@ContextConfiguration(classes = {BaseDatabasePartitionModeIT.TestConfig.class, TestDaoSearch.Config.class})
@TestPropertySource(properties = {
	HAPI_DATABASE_PARTITION_MODE + "=true"
})
public abstract class BaseDatabasePartitionModeIT extends BaseJpaTest implements ITestDataBuilder, TuplePredicateSearchTest, BindIdListAsJsonSearchTest {
	private static final Logger ourLog = LoggerFactory.getLogger(BaseDatabasePartitionModeIT.class);
	private static final String MIGRATION_TABLENAME = "MIGRATIONS";
	private static final int PARTITION_ID = 1;
	private static final int OTHER_PARTITION_ID = 2;

	@Autowired
	IFhirResourceDaoPatient<Patient> myPatientDao;

	@Autowired
	protected FhirContext myFhirContext;

	@Autowired
	protected DaoRegistry myDaoRegistry;

	@Autowired
	private PlatformTransactionManager myTxManager;

	@Autowired
	protected ResourceProviderFactory myResourceProviders;

	@Autowired
	private DatabaseBackedPagingProvider myPagingProvider;

	@RegisterExtension
	protected RestfulServerExtension myServer = new RestfulServerExtension(FhirContext.forR5Cached());

	@RegisterExtension
	protected RestfulServerConfigurerExtension myServerConfigurer = new RestfulServerConfigurerExtension(() -> myServer)
		.withServerBeforeAll(s -> {
			s.registerProviders(myResourceProviders.createProviders());
			s.setDefaultResponseEncoding(EncodingEnum.JSON);
			s.setDefaultPrettyPrint(false);
			s.setPagingProvider(myPagingProvider);
		});

	@Autowired
	private IPartitionLookupSvc myPartitionLookupSvc;

	@Autowired
	private ExpungeEverythingService myExpungeEverythingService;

	@Autowired
	private JpaEmbeddedDatabase myJpaEmbeddedDatabase;

	private final TestPartitionSelectorInterceptor myPartitionInterceptor = new TestPartitionSelectorInterceptor();

	@BeforeEach
	void beforeEach() {
		myExpungeEverythingService.expungeEverything(new SystemRequestDetails());
		myPartitionSettings.setDatabasePartitionMode(true);
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setDefaultPartitionId(0);
		createPartitionIfAbsent(PARTITION_ID);
		myPartitionInterceptor.setNextPartitionId(PARTITION_ID);
		myInterceptorRegistry.registerInterceptor(myPartitionInterceptor);
	}

	private void createPartitionIfAbsent(int thePartitionId) {
		try {
			myPartitionLookupSvc.getPartitionById(thePartitionId);
		} catch (ResourceNotFoundException e) {
			myPartitionLookupSvc.createPartition(
				new PartitionEntity().setId(thePartitionId).setName("PARTITION_" + thePartitionId), null);
		}
	}

	protected SystemRequestDetails requestDetailsWithPartition() {
		SystemRequestDetails details = new SystemRequestDetails();
		details.setRequestPartitionId(RequestPartitionId.fromPartitionId(PARTITION_ID));
		return details;
	}

	@Test
	void testExpunge_typeLevelInOnePartition_doesNotExpungeOtherPartitions() {
		// setup
		boolean expungeEnabled = myStorageSettings.isExpungeEnabled();
		myStorageSettings.setExpungeEnabled(true);
		try {
			createPartitionIfAbsent(OTHER_PARTITION_ID);
			RequestPartitionId partition = RequestPartitionId.fromPartitionId(PARTITION_ID);
			RequestPartitionId otherPartition = RequestPartitionId.fromPartitionId(OTHER_PARTITION_ID);
			RequestPartitionId defaultPartition = RequestPartitionId.defaultPartition(myPartitionSettings);
			IIdType partitionPatientId = createUpdatedAndDeletedPatient(partition);
			IIdType otherPartitionPatientId = createUpdatedAndDeletedPatient(otherPartition);
			IIdType defaultPartitionPatientId = createUpdatedAndDeletedPatient(defaultPartition);
			ExpungeOptions expungeOptions = new ExpungeOptions().setExpungeOldVersions(true).setExpungeDeletedResources(true);

			// execute
			ExpungeOutcome outcome = myPatientDao.expunge(expungeOptions, SystemRequestDetails.forRequestPartitionId(partition));

			// verify
			// the 3 versions of the Patient in the requested partition only
			assertThat(outcome.getDeletedCount()).isEqualTo(3);
			assertExpunged(partitionPatientId, partition);
			assertNotExpunged(otherPartitionPatientId, otherPartition);
			assertNotExpunged(defaultPartitionPatientId, defaultPartition);
		} finally {
			myStorageSettings.setExpungeEnabled(expungeEnabled);
		}
	}

	/**
	 * Only expungeOldVersions, on Patients that are not deleted, so the previous-versions query selects the rows.
	 */
	@Test
	void testExpunge_oldVersionsAtTypeLevelInOnePartition_doesNotExpungeOtherPartitions() {
		// setup
		boolean expungeEnabled = myStorageSettings.isExpungeEnabled();
		myStorageSettings.setExpungeEnabled(true);
		try {
			createPartitionIfAbsent(OTHER_PARTITION_ID);
			RequestPartitionId partition = RequestPartitionId.fromPartitionId(PARTITION_ID);
			RequestPartitionId otherPartition = RequestPartitionId.fromPartitionId(OTHER_PARTITION_ID);
			RequestPartitionId defaultPartition = RequestPartitionId.defaultPartition(myPartitionSettings);
			IIdType partitionPatientId = createUpdatedPatient(partition);
			IIdType otherPartitionPatientId = createUpdatedPatient(otherPartition);
			IIdType defaultPartitionPatientId = createUpdatedPatient(defaultPartition);
			ExpungeOptions expungeOptions = new ExpungeOptions().setExpungeOldVersions(true);

			// execute
			ExpungeOutcome outcome = myPatientDao.expunge(expungeOptions, SystemRequestDetails.forRequestPartitionId(partition));

			// verify
			// version 1 of the Patient in the requested partition only
			assertThat(outcome.getDeletedCount()).isEqualTo(1);
			assertOldVersionExpunged(partitionPatientId, partition);
			assertOldVersionNotExpunged(otherPartitionPatientId, otherPartition);
			assertOldVersionNotExpunged(defaultPartitionPatientId, defaultPartition);
		} finally {
			myStorageSettings.setExpungeEnabled(expungeEnabled);
		}
	}

	/**
	 * Creates and updates a Patient, so it has one previous version and a current version that isn't deleted.
	 *
	 * @return the versionless ID of the Patient
	 */
	private IIdType createUpdatedPatient(RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		Patient patient = new Patient();
		patient.setActive(true);
		IIdType id = myPatientDao.create(patient, requestDetails).getId().toUnqualifiedVersionless();
		patient.setId(id);
		patient.setActive(false);
		myPatientDao.update(patient, requestDetails);
		return id;
	}

	private void assertOldVersionExpunged(IIdType theId, RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		assertThatThrownBy(() -> myPatientDao.read(theId.withVersion("1"), requestDetails))
			.as("version 1 of %s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
		assertThat(myPatientDao.read(theId, requestDetails).getIdElement().getVersionIdPart())
			.as("the current version of %s must not be expunged", theId)
			.isEqualTo("2");
	}

	private void assertOldVersionNotExpunged(IIdType theId, RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		assertThat(myPatientDao.read(theId.withVersion("1"), requestDetails).getIdElement().getVersionIdPart())
			.as("version 1 of %s must not be expunged", theId)
			.isEqualTo("1");
	}

	/**
	 * Creates, updates and deletes a Patient, so both expungeOldVersions and expungeDeletedResources select it.
	 *
	 * @return the versionless ID of the Patient
	 */
	private IIdType createUpdatedAndDeletedPatient(RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		Patient patient = new Patient();
		patient.setActive(true);
		IIdType id = myPatientDao.create(patient, requestDetails).getId().toUnqualifiedVersionless();
		patient.setId(id);
		patient.setActive(false);
		myPatientDao.update(patient, requestDetails);
		myPatientDao.delete(id, requestDetails);
		return id;
	}

	private void assertExpunged(IIdType theId, RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		assertThatThrownBy(() -> myPatientDao.read(theId, requestDetails))
			.as("%s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
		assertThatThrownBy(() -> myPatientDao.read(theId.withVersion("1"), requestDetails))
			.as("version 1 of %s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
	}

	private void assertNotExpunged(IIdType theId, RequestPartitionId thePartitionId) {
		SystemRequestDetails requestDetails = SystemRequestDetails.forRequestPartitionId(thePartitionId);
		assertThatThrownBy(() -> myPatientDao.read(theId, requestDetails))
			.as("%s must still be deleted, not expunged", theId)
			.isInstanceOf(ResourceGoneException.class);
		assertThat(myPatientDao.read(theId.withVersion("1"), requestDetails).getIdElement().getVersionIdPart())
			.as("version 1 of %s must not be expunged", theId)
			.isEqualTo("1");
	}

	/**
	 * An Observation whose encounter is an external reference has a link with no target resource. A chained
	 * {@code :not} keeps it, because the server can't show its Encounter has the excluded class. Another
	 * Encounter has that class, so the subquery returns rows: a plain {@code NOT IN} would drop the external one.
	 */
	@Test
	void testChainedTokenNot_returnsObservationsWhoseEncounterHasAnotherClassOrIsExternal() {
		boolean previousAllowExternalReferences = myStorageSettings.isAllowExternalReferences();
		myStorageSettings.setAllowExternalReferences(true);
		try {
			IIdType ambulatoryId = doCreateResource(encounterWithClass("AMB"));
			IIdType emergencyId = doCreateResource(encounterWithClass("EMER"));
			IIdType ambulatoryObservationId = doCreateResource(observationWithEncounter(ambulatoryId.toUnqualifiedVersionless().getValue()));
			doCreateResource(observationWithEncounter(emergencyId.toUnqualifiedVersionless().getValue()));
			IIdType externalObservationId = doCreateResource(observationWithEncounter("http://example.org/fhir/Encounter/9"));

			Bundle results = myServer.getFhirClient()
				.search()
				.byUrl("Observation?encounter.class:not=EMER")
				.returnBundle(Bundle.class)
				.execute();

			assertThat(SearchTestUtil.toUnqualifiedVersionlessIdValues(results)).containsExactlyInAnyOrder(
				ambulatoryObservationId.toUnqualifiedVersionless().getValue(),
				externalObservationId.toUnqualifiedVersionless().getValue());
		} finally {
			myStorageSettings.setAllowExternalReferences(previousAllowExternalReferences);
		}
	}

	private static Encounter encounterWithClass(String theCode) {
		Encounter retVal = new Encounter();
		retVal.addClass_().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/v3-ActCode").setCode(theCode);
		return retVal;
	}

	private static Observation observationWithEncounter(String theEncounterReference) {
		Observation retVal = new Observation();
		retVal.setEncounter(new Reference(theEncounterReference));
		return retVal;
	}

	@Override
	public TuplePredicateSearchTest.Context getTuplePredicateSearchTestContext() {
		return new TuplePredicateSearchTest.Context(
			myStorageSettings,
			myServer
		);
	}

	@Override
	public BindIdListAsJsonSearchTest.Context getBindIdListAsJsonSearchTestContext() {
		return new BindIdListAsJsonSearchTest.Context(
			myStorageSettings,
			myServer,
			myCaptureQueriesListener,
			myJpaEmbeddedDatabase.getDriverType(),
			true
		);
	}

	@SuppressWarnings("unchecked")
	@Override
	public IIdType doCreateResource(IBaseResource theResource) {
		return myDaoRegistry.getResourceDao(myFhirContext.getResourceType(theResource))
			.create(theResource, requestDetailsWithPartition()).getId();
	}

	@SuppressWarnings("unchecked")
	@Override
	public IIdType doUpdateResource(IBaseResource theResource) {
		return myDaoRegistry.getResourceDao(myFhirContext.getResourceType(theResource))
			.update(theResource, requestDetailsWithPartition()).getId();
	}

	@Override
	public FhirContext getFhirContext() {
		return myFhirContext;
	}

	@Override
	protected PlatformTransactionManager getTxManager() {
		return myTxManager;
	}

	@Configuration
	public static class TestConfig extends TestR5Config {

		@Autowired
		private JpaDatabaseContextConfigParamObject myJpaDatabaseContextConfigParamObject;

		@Override
		@Bean
		public DataSource dataSource() {
			DataSource dataSource = myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDataSource();

			HapiMigrationDao hapiMigrationDao = new HapiMigrationDao(
				dataSource,
				myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDriverType(),
				MIGRATION_TABLENAME);
			HapiMigrationStorageSvc hapiMigrationStorageSvc = new HapiMigrationStorageSvc(hapiMigrationDao);

			Set<String> flags = Set.of(HapiFhirJpaMigrationTasks.FlagEnum.DB_PARTITION_MODE.getCommandLineValue());

			MigrationTaskList tasks = new HapiFhirJpaMigrationTasks(flags).getAllTasks(VersionEnum.values());

			SchemaMigrator schemaMigrator = new SchemaMigrator(
				"HAPI FHIR", MIGRATION_TABLENAME, dataSource, new Properties(), tasks, hapiMigrationStorageSvc);
			schemaMigrator.setDriverType(
				myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDriverType());

			ourLog.info("About to run migration...");
			schemaMigrator.createMigrationTableIfRequired();
			schemaMigrator.migrate();
			ourLog.info("Migration complete");

			// Wrap so that myCaptureQueriesListener sees the queries these tests assert on. The parent
			// TestR5Config does this too, but this class overrides dataSource() wholesale.
			return ProxyDataSourceBuilder.create(dataSource)
				.afterQuery(captureQueriesListener())
				.afterMethod(captureQueriesListener())
				.build();
		}

		@Bean
		public JpaEmbeddedDatabase jpaEmbeddedDatabase(
				JpaDatabaseContextConfigParamObject theJpaDatabaseContextConfigParamObject) {
			return theJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase();
		}

		@Override
		protected Properties jpaProperties() {
			Properties retVal = super.jpaProperties();
			retVal.put("hibernate.hbm2ddl.auto", "none");
			retVal.put("hibernate.dialect", myJpaDatabaseContextConfigParamObject.getDialect());
			return retVal;
		}
	}
}
