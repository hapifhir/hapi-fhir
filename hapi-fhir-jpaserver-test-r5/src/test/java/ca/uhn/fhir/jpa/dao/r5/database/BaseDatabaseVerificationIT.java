package ca.uhn.fhir.jpa.dao.r5.database;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.api.dao.DaoRegistry;
import ca.uhn.fhir.jpa.api.dao.IFhirResourceDaoPatient;
import ca.uhn.fhir.jpa.api.dao.IFhirSystemDao;
import ca.uhn.fhir.jpa.api.model.ExpungeOptions;
import ca.uhn.fhir.jpa.api.model.ExpungeOutcome;
import ca.uhn.fhir.jpa.dao.TestDaoSearch;
import ca.uhn.fhir.jpa.dao.expunge.ExpungeEverythingService;
import ca.uhn.fhir.jpa.embedded.JpaEmbeddedDatabase;
import ca.uhn.fhir.jpa.migrate.HapiMigrationStorageSvc;
import ca.uhn.fhir.jpa.migrate.MigrationTaskList;
import ca.uhn.fhir.jpa.migrate.SchemaMigrator;
import ca.uhn.fhir.jpa.migrate.dao.HapiMigrationDao;
import ca.uhn.fhir.jpa.migrate.tasks.HapiFhirJpaMigrationTasks;
import ca.uhn.fhir.jpa.migrate.util.SqlUtil;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.search.DatabaseBackedPagingProvider;
import ca.uhn.fhir.jpa.test.BaseJpaTest;
import ca.uhn.fhir.jpa.test.QueryTestCases;
import ca.uhn.fhir.jpa.test.config.TestR5Config;
import ca.uhn.fhir.rest.api.EncodingEnum;
import ca.uhn.fhir.rest.api.server.SystemRequestDetails;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.provider.ResourceProviderFactory;
import ca.uhn.fhir.test.utilities.ITestDataBuilder;
import ca.uhn.fhir.test.utilities.server.RestfulServerConfigurerExtension;
import ca.uhn.fhir.test.utilities.server.RestfulServerExtension;
import ca.uhn.fhir.util.ClasspathUtil;
import ca.uhn.fhir.util.VersionEnum;
import org.apache.commons.lang3.StringUtils;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r5.model.Bundle;
import org.hl7.fhir.r5.model.IdType;
import org.hl7.fhir.r5.model.Location;
import org.hl7.fhir.r5.model.Meta;
import org.hl7.fhir.r5.model.Parameters;
import org.hl7.fhir.r5.model.Patient;
import org.hl7.fhir.r5.model.Practitioner;
import org.hl7.fhir.r5.model.PractitionerRole;
import org.hl7.fhir.r5.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.envers.repository.support.EnversRevisionRepositoryFactoryBean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static ca.uhn.fhir.jpa.model.util.JpaConstants.HAPI_DATABASE_PARTITION_MODE;
import static ca.uhn.fhir.jpa.model.util.JpaConstants.OPERATION_EVERYTHING;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith(SpringExtension.class)
@EnableJpaRepositories(repositoryFactoryBeanClass = EnversRevisionRepositoryFactoryBean.class)
@ContextConfiguration(classes = {BaseDatabaseVerificationIT.TestConfig.class, TestDaoSearch.Config.class})
public abstract class BaseDatabaseVerificationIT extends BaseJpaTest implements ITestDataBuilder, TuplePredicateSearchTest, BindIdListAsJsonSearchTest {
	private static final Logger ourLog = LoggerFactory.getLogger(BaseDatabaseVerificationIT.class);
	private static final String MIGRATION_TABLENAME = "MIGRATIONS";
	public static final String INIT_SCHEMA = "init_schema";

	@Autowired
	IFhirResourceDaoPatient<Patient> myPatientDao;

	@Autowired
	private IFhirSystemDao<Bundle, Meta> mySystemDao;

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

	@Autowired
	TestDaoSearch myTestDaoSearch;

	@Autowired
	private ExpungeEverythingService myExpungeEverythingService;

	@Autowired
	private JpaEmbeddedDatabase myJpaEmbeddedDatabase;

	SystemRequestDetails myRequestDetails = new SystemRequestDetails();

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

	@BeforeEach
	void beforeEach() {
		myExpungeEverythingService.expungeEverything(new SystemRequestDetails());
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
			false
		);
	}


	@ParameterizedTest
	@ValueSource(ints = {10, 100000})
	public void testCreateRead(int theSize) {
		String name = StringUtils.leftPad("", theSize, "a");

		Patient patient = new Patient();
		patient.setActive(true);
		patient.addName().setFamily(name);
		IIdType id = myPatientDao.create(patient, myRequestDetails).getId();

		Patient actual = myPatientDao.read(id, myRequestDetails);
		assertEquals(name, actual.getName().get(0).getFamily());
	}


	@Test
	public void testDelete() {
		Patient patient = new Patient();
		patient.setActive(true);
		IIdType id = myPatientDao.create(patient, myRequestDetails).getId().toUnqualifiedVersionless();

		myPatientDao.delete(id, new SystemRequestDetails());

		assertThatExceptionOfType(ResourceGoneException.class).isThrownBy(() -> myPatientDao.read(id, new SystemRequestDetails()));
	}

	/**
	 * With no default partition ID, the default partition is stored as a null partition ID. A partition-scoped
	 * $expunge then selects its rows with {@code IS NULL OR IN (:partition_id)} and an empty list, and any other
	 * partition with a plain {@code IN}. Every supported database must accept both forms, typed and untyped.
	 */
	@ParameterizedTest
	@CsvSource({
		"true,  true",
		"true,  false",
		"false, true",
		"false, false"
	})
	void testExpunge_inOnePartition_expungesOnlyThatPartition(boolean theTypeLevel, boolean theDefaultPartition) {
		// setup
		PartitionSettings defaultPartitionSettings = new PartitionSettings();
		boolean expungeEnabled = myStorageSettings.isExpungeEnabled();
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setUnnamedPartitionMode(true);
		myStorageSettings.setExpungeEnabled(true);
		try {
			RequestPartitionId defaultPartition = RequestPartitionId.defaultPartition(myPartitionSettings);
			RequestPartitionId partition1 = RequestPartitionId.fromPartitionId(1);
			IIdType defaultPartitionId = createUpdatedAndDeletedPatient(defaultPartition);
			IIdType partition1Id = createUpdatedAndDeletedPatient(partition1);
			ExpungeOptions expungeOptions = new ExpungeOptions().setExpungeOldVersions(true).setExpungeDeletedResources(true);
			SystemRequestDetails request = SystemRequestDetails.forRequestPartitionId(theDefaultPartition ? defaultPartition : partition1);

			// execute
			ExpungeOutcome outcome = theTypeLevel
				? myPatientDao.expunge(expungeOptions, request)
				: mySystemDao.expunge(expungeOptions, request);

			// verify
			// the 3 versions of the Patient in the requested partition only
			assertThat(outcome.getDeletedCount()).isEqualTo(3);
			assertExpunged(theDefaultPartition ? defaultPartitionId : partition1Id);
			assertNotExpunged(theDefaultPartition ? partition1Id : defaultPartitionId);
		} finally {
			myPartitionSettings.setPartitioningEnabled(defaultPartitionSettings.isPartitioningEnabled());
			myPartitionSettings.setUnnamedPartitionMode(defaultPartitionSettings.isUnnamedPartitionMode());
			myStorageSettings.setExpungeEnabled(expungeEnabled);
		}
	}

	/**
	 * Only expungeOldVersions, on Patients that are not deleted, so the previous-versions queries select the rows,
	 * in both the {@code IN} and the {@code IS NULL OR IN} form.
	 */
	@ParameterizedTest
	@CsvSource({
		"true,  true",
		"true,  false",
		"false, true",
		"false, false"
	})
	void testExpunge_oldVersionsInOnePartition_expungesOnlyThatPartition(boolean theTypeLevel, boolean theDefaultPartition) {
		// setup
		PartitionSettings defaultPartitionSettings = new PartitionSettings();
		boolean expungeEnabled = myStorageSettings.isExpungeEnabled();
		myPartitionSettings.setPartitioningEnabled(true);
		myPartitionSettings.setUnnamedPartitionMode(true);
		myStorageSettings.setExpungeEnabled(true);
		try {
			RequestPartitionId defaultPartition = RequestPartitionId.defaultPartition(myPartitionSettings);
			RequestPartitionId partition1 = RequestPartitionId.fromPartitionId(1);
			IIdType defaultPartitionId = createUpdatedPatient(defaultPartition);
			IIdType partition1Id = createUpdatedPatient(partition1);
			IIdType expungedId = partition1Id;
			IIdType keptId = defaultPartitionId;
			RequestPartitionId requestPartition = partition1;
			if (theDefaultPartition) {
				expungedId = defaultPartitionId;
				keptId = partition1Id;
				requestPartition = defaultPartition;
			}
			ExpungeOptions expungeOptions = new ExpungeOptions().setExpungeOldVersions(true);
			SystemRequestDetails request = SystemRequestDetails.forRequestPartitionId(requestPartition);

			// execute
			if (theTypeLevel) {
				myPatientDao.expunge(expungeOptions, request);
			} else {
				mySystemDao.expunge(expungeOptions, request);
			}

			// verify
			assertOldVersionExpunged(expungedId);
			assertOldVersionNotExpunged(keptId);
		} finally {
			myPartitionSettings.setPartitioningEnabled(defaultPartitionSettings.isPartitioningEnabled());
			myPartitionSettings.setUnnamedPartitionMode(defaultPartitionSettings.isUnnamedPartitionMode());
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

	private void assertOldVersionExpunged(IIdType theId) {
		SystemRequestDetails allPartitions = SystemRequestDetails.forAllPartitions();
		assertThatThrownBy(() -> myPatientDao.read(theId.withVersion("1"), allPartitions))
			.as("version 1 of %s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
		assertThat(myPatientDao.read(theId, allPartitions).getIdElement().getVersionIdPart())
			.as("the current version of %s must not be expunged", theId)
			.isEqualTo("2");
	}

	private void assertOldVersionNotExpunged(IIdType theId) {
		SystemRequestDetails allPartitions = SystemRequestDetails.forAllPartitions();
		assertThat(myPatientDao.read(theId.withVersion("1"), allPartitions).getIdElement().getVersionIdPart())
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

	private void assertExpunged(IIdType theId) {
		SystemRequestDetails allPartitions = SystemRequestDetails.forAllPartitions();
		assertThatThrownBy(() -> myPatientDao.read(theId, allPartitions))
			.as("%s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
		assertThatThrownBy(() -> myPatientDao.read(theId.withVersion("1"), allPartitions))
			.as("version 1 of %s should have been expunged", theId)
			.isInstanceOf(ResourceNotFoundException.class);
	}

	private void assertNotExpunged(IIdType theId) {
		SystemRequestDetails allPartitions = SystemRequestDetails.forAllPartitions();
		assertThatThrownBy(() -> myPatientDao.read(theId, allPartitions))
			.as("%s must still be deleted, not expunged", theId)
			.isInstanceOf(ResourceGoneException.class);
		assertThat(myPatientDao.read(theId.withVersion("1"), allPartitions).getIdElement().getVersionIdPart())
			.as("version 1 of %s must not be expunged", theId)
			.isEqualTo("1");
	}


	@Test
	public void testEverything() {
        Set<String> expectedIds = new HashSet<>();
        expectedIds.add(createPatient(withId("A"), withActiveTrue()).toUnqualifiedVersionless().getValue());
        for (int i = 0; i < 25; i++) {
            expectedIds.add(createObservation(withSubject("Patient/A")).toUnqualifiedVersionless().getValue());
        }

        IGenericClient client = myServer.getFhirClient();
		Bundle outcome = client
			.operation()
			.onInstanceVersion(new IdType("Patient/A"))
			.named(OPERATION_EVERYTHING)
			.withNoParameters(Parameters.class)
			.returnResourceType(Bundle.class)
			.execute();
        List<String> values = toUnqualifiedVersionlessIdValues(outcome);

		while (outcome.getLink("next") != null) {
			outcome = client.loadPage().next(outcome).execute();
			values.addAll(toUnqualifiedVersionlessIdValues(outcome));
		}

		assertThat(values).as(values.toString()).containsExactlyInAnyOrder(expectedIds.toArray(new String[0]));
    }

	/**
	 * See #6199
	 */
	@Test
	public void testSearchWithInclude() {
		// Setup
		IGenericClient client = myServer.getFhirClient();

		Practitioner p = new Practitioner();
		p.setActive(true);
		IIdType pId = client.create().resource(p).execute().getId().toUnqualifiedVersionless();

		PractitionerRole practitionerRole = new PractitionerRole();
		practitionerRole.setPractitioner(new Reference(pId));
		IIdType prId = client.create().resource(practitionerRole).execute().getId().toUnqualifiedVersionless();

		// Test
		Bundle results = client
			.search()
			.forResource(PractitionerRole.class)
			.include(PractitionerRole.INCLUDE_PRACTITIONER)
			.returnBundle(Bundle.class)
			.execute();

		// Verify
		List<String> actualIds = toUnqualifiedVersionlessIdValues(results);
		assertThat(actualIds).asList().containsExactly(prId.getValue(), pId.getValue());
	}

	@Test
	void testSortNear() {
		// Setup
		IGenericClient client = myServer.getFhirClient();

		// Mannheim
		double latitude = 49.49;
		double longitude = 8.46;

		// Create 3 real locations around Mannheim
		String heidelberg = createLocation(49.3988, 8.6724).toUnqualifiedVersionless().getValue(); // Heidelberg
		String ludwigshafen = createLocation(49.4774, 8.4452).toUnqualifiedVersionless().getValue(); // Ludwigshafen
		String mannheim = createLocation(latitude, longitude).toUnqualifiedVersionless().getValue();

		// Test
		myCaptureQueriesListener.clear();
		Bundle result = client
			.search()
			.byUrl("Location?near=49.49|8.46|5000|km&_sort=Location:near&_count=10&_offset=0")
			.returnBundle(Bundle.class)
			.execute();
		myCaptureQueriesListener.logSelectQueries();

		// Verify
		List<String> ids = toUnqualifiedVersionlessIdValues(result);
		assertThat(ids).as(ids.toString()).containsExactly(mannheim, ludwigshafen, heidelberg);
	}

	private IIdType createLocation(double lat, double lon) {
		Location loc = new Location();
		loc.setPosition(new Location.LocationPositionComponent().setLatitude(lat).setLongitude(lon));
		return myServer.getFhirClient().create().resource(loc).execute().getId();
	}
	@ParameterizedTest
	@MethodSource("ca.uhn.fhir.jpa.test.QueryTestCases#get")
	void testSyntaxForVariousQueries(QueryTestCases theQueryTestCase) {
		assertDoesNotThrow(() -> myTestDaoSearch.searchForBundleProvider(theQueryTestCase.getQuery()), theQueryTestCase.getName());
	}

	@Configuration
	public static class TestConfig extends TestR5Config {

		@Value("${" + HAPI_DATABASE_PARTITION_MODE + ":false}")
		private boolean myDatabasePartitionMode;

		@Value("${" + INIT_SCHEMA + ":}")
		private String myInitSchemaClasspath;

		@Autowired
		private JpaDatabaseContextConfigParamObject myJpaDatabaseContextConfigParamObject;

		@Override
		@Bean
		public DataSource dataSource() {
			DataSource dataSource = myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDataSource();

			HapiMigrationDao hapiMigrationDao = new HapiMigrationDao(dataSource, myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDriverType(), MIGRATION_TABLENAME);
			HapiMigrationStorageSvc hapiMigrationStorageSvc = new HapiMigrationStorageSvc(hapiMigrationDao);

			if (isNotBlank(myInitSchemaClasspath)) {
				JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
				ourLog.info("Using database DDL file: {}", myInitSchemaClasspath);
				String statementsFile = ClasspathUtil.loadResource(myInitSchemaClasspath);
				List<String> statements = SqlUtil.splitSqlFileIntoStatements(statementsFile);
				for (String sql : statements) {
					jdbcTemplate.execute(sql);
				}
			}

			Set<String> flags= new HashSet<>();
			if (myDatabasePartitionMode) {
				flags.add(HapiFhirJpaMigrationTasks.FlagEnum.DB_PARTITION_MODE.getCommandLineValue());
			}

			MigrationTaskList tasks = new HapiFhirJpaMigrationTasks(flags).getAllTasks(VersionEnum.values());

			SchemaMigrator schemaMigrator = new SchemaMigrator(
				"HAPI FHIR", MIGRATION_TABLENAME, dataSource, new Properties(), tasks, hapiMigrationStorageSvc);
			schemaMigrator.setDriverType(myJpaDatabaseContextConfigParamObject.getJpaEmbeddedDatabase().getDriverType());
			if (isNotBlank(myInitSchemaClasspath)) {
				// The schema was created from the DDL file above, without migration history
				schemaMigrator.setExistingSchemaFromCurrentDdl(true);
			}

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
		public JpaEmbeddedDatabase jpaEmbeddedDatabase(JpaDatabaseContextConfigParamObject theJpaDatabaseContextConfigParamObject) {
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

	@SuppressWarnings("unchecked")
	@Override
	public IIdType doCreateResource(IBaseResource theResource) {
		return myDaoRegistry.getResourceDao(myFhirContext.getResourceType(theResource)).create(theResource, new SystemRequestDetails()).getId();
	}

	@SuppressWarnings("unchecked")
	@Override
	public IIdType doUpdateResource(IBaseResource theResource) {
		return myDaoRegistry.getResourceDao(myFhirContext.getResourceType(theResource)).update(theResource, new SystemRequestDetails()).getId();
	}

	@Override
	public FhirContext getFhirContext() {
		return myFhirContext;
	}

	@Override
	protected PlatformTransactionManager getTxManager() {
		return myTxManager;
	}

}


