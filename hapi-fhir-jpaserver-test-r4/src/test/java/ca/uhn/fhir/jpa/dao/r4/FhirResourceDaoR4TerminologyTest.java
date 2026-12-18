package ca.uhn.fhir.jpa.dao.r4;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.LookupCodeRequest;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.context.support.ValueSetExpansionOptions;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.jpa.api.config.JpaStorageSettings;
import ca.uhn.fhir.jpa.entity.TermCodeSystemVersion;
import ca.uhn.fhir.jpa.entity.TermConcept;
import ca.uhn.fhir.jpa.entity.TermConceptDesignation;
import ca.uhn.fhir.jpa.entity.TermConceptParentChildLink.RelationshipTypeEnum;
import ca.uhn.fhir.jpa.entity.TermValueSet;
import ca.uhn.fhir.jpa.entity.TermValueSetConceptView;
import ca.uhn.fhir.jpa.entity.TermValueSetPreExpansionStatusEnum;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.jpa.searchparam.SearchParameterMap;
import ca.uhn.fhir.jpa.term.TermReindexingSvcImpl;
import ca.uhn.fhir.jpa.term.TermTestUtil;
import ca.uhn.fhir.jpa.term.ex.ExpansionTooCostlyException;
import ca.uhn.fhir.jpa.test.BaseJpaR4Test;
import ca.uhn.fhir.jpa.validation.JpaValidationSupportChain;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.param.TokenParamModifier;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.NotImplementedOperationException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ValidationResult;
import org.hibernate.Session;
import org.hibernate.engine.spi.EntityKey;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.PrePopulatedValidationSupport;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.AllergyIntolerance;
import org.hl7.fhir.r4.model.AllergyIntolerance.AllergyIntoleranceCategory;
import org.hl7.fhir.r4.model.AuditEvent;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeSystem;
import org.hl7.fhir.r4.model.CodeSystem.CodeSystemContentMode;
import org.hl7.fhir.r4.model.CodeSystem.ConceptDefinitionComponent;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ConceptReferenceComponent;
import org.hl7.fhir.r4.model.ValueSet.ConceptSetComponent;
import org.hl7.fhir.r4.model.ValueSet.FilterOperator;
import org.hl7.fhir.r4.model.ValueSet.ValueSetComposeComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SuppressWarnings("Duplicates")
public class FhirResourceDaoR4TerminologyTest extends BaseJpaR4Test {

	private static final org.slf4j.Logger ourLog = org.slf4j.LoggerFactory.getLogger(FhirResourceDaoR4TerminologyTest.class);
	private static final String LARGE_VALUE_SET_CODE_SYSTEM_URL = "http://example.com/CodeSystem/larger-than-limit";
	private static final int LARGE_VALUE_SET_CODE_COUNT = 5;
	private static final int LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE = 3;

	@Autowired
	private JpaValidationSupportChain myJpaValidationSupportChain;

	private IValidationSupport myAddedValidationSupport;


	@AfterEach
	public void after() {
		if (myAddedValidationSupport != null) {
			myJpaValidationSupportChain.removeValidationSupport(myAddedValidationSupport);
			myAddedValidationSupport = null;
		}
		setUseCurrentVersionForUnknownCodeSystemVersion(new JpaStorageSettings().isUseCurrentVersionForUnknownCodeSystemVersion());
		myStorageSettings.setMaximumExpansionSize(new JpaStorageSettings().getMaximumExpansionSize());
		myStorageSettings.setPreExpandValueSets(new JpaStorageSettings().isPreExpandValueSets());

		TermReindexingSvcImpl.setForceSaveDeferredAlwaysForUnitTest(false);
	}

	@Override
	@BeforeEach
	public void before() throws Exception {
		super.before();
		myStorageSettings.setMaximumExpansionSize(5000);
		myValidationSupport.invalidateCaches();
	}

	private CodeSystem createExternalCs() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("SYSTEM VERSION");
		codeSystem.setContent(CodeSystemContentMode.NOTPRESENT);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		return runInTransaction(() -> {
			ResourceTable table = myResourceTableDao.findById(id.getIdPartAsLong()).orElseThrow(IllegalStateException::new);

			TermCodeSystemVersion cs = new TermCodeSystemVersion();
			cs.setResource(table);

			TermConcept parentA = new TermConcept(cs, "ParentA").setDisplay("Parent A");
			cs.getConcepts().add(parentA);

			TermConcept childAA = new TermConcept(cs, "childAA").setDisplay("Child AA");
			parentA.addChild(childAA, RelationshipTypeEnum.ISA);

			TermConcept childAAA = new TermConcept(cs, "childAAA").setDisplay("Child AAA");
			childAA.addChild(childAAA, RelationshipTypeEnum.ISA);

			TermConcept childAAB = new TermConcept(cs, "childAAB").setDisplay("Child AAB");
			childAA.addChild(childAAB, RelationshipTypeEnum.ISA);

			TermConcept childAB = new TermConcept(cs, "childAB").setDisplay("Child AB");
			parentA.addChild(childAB, RelationshipTypeEnum.ISA);

			TermConcept parentB = new TermConcept(cs, "ParentB").setDisplay("Parent B");
			cs.getConcepts().add(parentB);

			TermConcept childBA = new TermConcept(cs, "childBA").setDisplay("Child BA");
			childBA.addChild(childAAB, RelationshipTypeEnum.ISA);
			parentB.addChild(childBA, RelationshipTypeEnum.ISA);

			TermConcept parentC = new TermConcept(cs, "ParentC").setDisplay("Parent C");
			cs.getConcepts().add(parentC);

			TermConcept childCA = new TermConcept(cs, "childCA").setDisplay("Child CA");
			parentC.addChild(childCA, RelationshipTypeEnum.ISA);

			myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(TermTestUtil.URL_MY_CODE_SYSTEM, "SYSTEM NAME", "SYSTEM VERSION", cs, table);
			return codeSystem;
		});
	}

	private void createExternalCsAndLocalVs() {
		CodeSystem codeSystem = createExternalCs();

		createLocalVs(codeSystem);
	}

	private CodeSystem createExternalCsDogs() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("SYSTEM VERSION");
		codeSystem.setContent(CodeSystemContentMode.NOTPRESENT);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		return runInTransaction(() -> {
			ResourceTable table = myResourceTableDao.findById(id.getIdPartAsLong()).orElseThrow(IllegalStateException::new);

			TermCodeSystemVersion cs = new TermCodeSystemVersion();
			cs.setResource(table);

			TermConcept hello = new TermConcept(cs, "hello").setDisplay("Hello");
			cs.getConcepts().add(hello);

			TermConcept goodbye = new TermConcept(cs, "goodbye").setDisplay("Goodbye");
			cs.getConcepts().add(goodbye);

			TermConcept dogs = new TermConcept(cs, "dogs").setDisplay("Dogs");
			cs.getConcepts().add(dogs);

			TermConcept labrador = new TermConcept(cs, "labrador").setDisplay("Labrador");
			dogs.addChild(labrador, RelationshipTypeEnum.ISA);

			TermConcept beagle = new TermConcept(cs, "beagle").setDisplay("Beagle");
			dogs.addChild(beagle, RelationshipTypeEnum.ISA);

			myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(TermTestUtil.URL_MY_CODE_SYSTEM, "SYSTEM NAME", "SYSTEM VERSION", cs, table);
			return codeSystem;
		});
	}

	private void createExternalCsLarge() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("SYSTEM VERSION");
		codeSystem.setContent(CodeSystemContentMode.NOTPRESENT);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		ResourceTable table = runInTransaction(() -> myResourceTableDao.findById(id.getIdPartAsLong()).orElseThrow(IllegalStateException::new));

		TermCodeSystemVersion cs = new TermCodeSystemVersion();
		cs.setResource(table);

		TermConcept parentA = new TermConcept(cs, "codeA").setDisplay("CodeA");
		cs.getConcepts().add(parentA);

		for (int i = 0; i < 450; i++) {
			TermConcept childI = new TermConcept(cs, "subCodeA" + i).setDisplay("Sub-code A" + i);
			parentA.addChild(childI, RelationshipTypeEnum.ISA);
		}

		TermConcept parentB = new TermConcept(cs, "codeB").setDisplay("CodeB");
		cs.getConcepts().add(parentB);

		for (int i = 0; i < 450; i++) {
			TermConcept childI = new TermConcept(cs, "subCodeB" + i).setDisplay("Sub-code B" + i);
			parentB.addChild(childI, RelationshipTypeEnum.ISA);
		}

		myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(TermTestUtil.URL_MY_CODE_SYSTEM, "SYSTEM NAME", "SYSTEM VERSION", cs, table);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
	}

	private void logAndValidateValueSet(ValueSet theResult) {
		IParser parser = myFhirContext.newXmlParser().setPrettyPrint(true);
		String encoded = parser.encodeResourceToString(theResult);
		ourLog.info(encoded);

		FhirValidator validator = myFhirContext.newValidator();
		validator.setValidateAgainstStandardSchema(true);
		validator.setValidateAgainstStandardSchematron(true);
		ValidationResult result = validator.validateWithResult(theResult);

		assertThat(result.getMessages()).isEmpty();

	}

	@Test
	public void testCodeSystemCreateDuplicateFails() {
		// No version.
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setContent(CodeSystemContentMode.COMPLETE);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setContent(CodeSystemContentMode.COMPLETE);
		try {
			myCodeSystemDao.create(codeSystem, mySrd);
			fail();
		} catch (UnprocessableEntityException e) {
			assertEquals(Msg.code(848) + "Can not create multiple CodeSystem resources with CodeSystem.url \"http://example.com/my_code_system\", already have one with resource ID: CodeSystem/" + id.getIdPart(), e.getMessage());
		}

		// With version.
		codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("1");
		codeSystem.setContent(CodeSystemContentMode.COMPLETE);
		id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("1");
		codeSystem.setContent(CodeSystemContentMode.COMPLETE);
		try {
			myCodeSystemDao.create(codeSystem, mySrd);
			fail();
		} catch (UnprocessableEntityException e) {
			assertEquals(Msg.code(848) + "Can not create multiple CodeSystem resources with CodeSystem.url \"http://example.com/my_code_system\" and CodeSystem.version \"1\", already have one with resource ID: CodeSystem/" + id.getIdPart(), e.getMessage());
		}

	}

	@Test
	public void testCodeSystemWithDefinedCodes() {
		//@formatter:off
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setContent(CodeSystemContentMode.COMPLETE);
		codeSystem
			.addConcept().setCode("A").setDisplay("Code A")
			.addConcept(new ConceptDefinitionComponent().setCode("AA").setDisplay("Code AA"))
			.addConcept(new ConceptDefinitionComponent().setCode("AB").setDisplay("Code AB"));
		codeSystem
			.addConcept().setCode("B").setDisplay("Code A")
			.addConcept(new ConceptDefinitionComponent().setCode("BA").setDisplay("Code AA"))
			.addConcept(new ConceptDefinitionComponent().setCode("BB").setDisplay("Code AB"));
		//@formatter:on

		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		Set<TermConcept> codes = myTermSvc.findCodesBelow(id.getIdPartAsLong(), id.getVersionIdPartAsLong(), "A");
		assertThat(toCodes(codes)).containsExactlyInAnyOrder("A", "AA", "AB");

	}

	@Test
	public void testConceptTimestamps() {
		long start = System.currentTimeMillis() - 10;

		runInTransaction(() -> {
			List<TermConcept> concepts = myTermConceptDao.findAll();
			assertThat(concepts).isEmpty();
		});

		createExternalCsDogs();

		runInTransaction(() -> {
			List<TermConcept> concepts = myTermConceptDao.findAll();
			for (TermConcept next : concepts) {
				assertTrue(next.getUpdated().getTime() > start, new InstantType(new Date(next.getUpdated().getTime())) + " <= " + new InstantType(new Date(start)));
			}
		});
	}

	@Test
	public void testExpandInvalid() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter();
		include.addFilter().setOp(FilterOperator.ISA).setValue("childAA");

		try {
			myValueSetDao.expand(vs, null);
			fail();
		} catch (InvalidRequestException e) {
			assertEquals(Msg.code(891) + "Invalid filter, must have fields populated: property op value", e.getMessage());
		}
	}

	@Test
	public void testExpandWithIncludeConceptHaveCodeAndDisplay() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addConcept(new ConceptReferenceComponent().setCode("hello").setDisplay("Display-VS"))
			.addConcept(new ConceptReferenceComponent().setCode("goodbye").setDisplay("Goodbye-VS"));

		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		assertEquals(2, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("hello", "goodbye");
		for (ValueSetExpansionContainsComponent vsConcept : result.getExpansion().getContains()) {
			assertThat(vsConcept.getDisplay()).contains("VS");
		}


	}


	@Test
	public void testExpandWithCodesAndDisplayFilterBlank() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addConcept(new ConceptReferenceComponent().setCode("hello"))
			.addConcept(new ConceptReferenceComponent().setCode("goodbye"));
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.DESCENDENTOF)
			.setValue("dogs");

		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		assertEquals(4, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("hello", "goodbye", "labrador", "beagle");

	}

	@Test
	public void testExpandWithChildExistsFilter_SelectsLeafConcepts() {
		createExternalCs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("child")
			.setOp(FilterOperator.EXISTS)
			.setValue("false");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("childAAA", "childAAB", "childAB", "childCA");
	}

	@Test
	public void testExpandWithParentExistsFilter_SelectsRootConcepts() {
		createExternalCs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("parent")
			.setOp(FilterOperator.EXISTS)
			.setValue("false");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentA", "ParentB", "ParentC");
	}

	/**
	 * The complement of {@code parent exists=false}: {@code parent exists=true} selects every concept that
	 * HAS a parent (all non-root concepts), including concepts that sit several levels deep or under multiple
	 * parents (e.g. childAAB is reachable from both childAA and childBA).
	 */
	@Test
	public void testExpandWithParentExistsFilter_SelectsNonRootConcepts() {
		createExternalCs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("parent")
			.setOp(FilterOperator.EXISTS)
			.setValue("true");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder(
			"childAA", "childAAA", "childAAB", "childAB", "childBA", "childCA");
	}

	/**
	 * For {@code property=child|parent} + {@code op=exists} the value is semantically required and must be a
	 * real boolean literal. A blank or non-boolean value (e.g. "0", "no") must be rejected rather than being
	 * silently coerced to {@code false} (which would flip the filter to select leaves/roots).
	 */
	@Test
	public void testExpandWithChildExistsFilter_RejectsNonBooleanValue() {
		createExternalCs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("child")
			.setOp(FilterOperator.EXISTS)
			.setValue("no");
		myValueSetDao.create(valueSet, mySrd);

		assertThatThrownBy(() -> myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter("")))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("child");
	}

	/**
	 * The standard boolean concept-property {@code inactive} with {@code op=exists} selects the concepts
	 * that ARE inactive (property present with value true) for {@code value=true}, and their complement
	 * for {@code value=false}. A concept that declares {@code inactive=false} must count as active.
	 */
	@Test
	public void testExpandWithInactiveExistsFilter_SelectsInactiveConcepts() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("ACTIVE").setDisplay("Active concept");
		cs.addConcept().setCode("EXPLICIT_ACTIVE").setDisplay("Explicitly active")
			.addProperty().setCode("inactive").setValue(new BooleanType(false));
		cs.addConcept().setCode("RETIRED").setDisplay("Retired concept")
			.addProperty().setCode("inactive").setValue(new BooleanType(true));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		assertThat(expandWithFilter("inactive", FilterOperator.EXISTS, "true"))
			.containsExactlyInAnyOrder("RETIRED");
		assertThat(expandWithFilter("inactive", FilterOperator.EXISTS, "false"))
			.containsExactlyInAnyOrder("ACTIVE", "EXPLICIT_ACTIVE");
	}

	/**
	 * The standard boolean concept-property {@code notSelectable} behaves like {@code inactive}: {@code
	 * exists=true} selects the concepts flagged {@code notSelectable=true}.
	 */
	@Test
	public void testExpandWithNotSelectableExistsFilter_SelectsNotSelectableConcepts() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("LEAF").setDisplay("Selectable leaf");
		cs.addConcept().setCode("GROUPING").setDisplay("Grouping concept")
			.addProperty().setCode("notSelectable").setValue(new BooleanType(true));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		assertThat(expandWithFilter("notSelectable", FilterOperator.EXISTS, "true"))
			.containsExactlyInAnyOrder("GROUPING");
		assertThat(expandWithFilter("notSelectable", FilterOperator.EXISTS, "false"))
			.containsExactlyInAnyOrder("LEAF");
	}

	/**
	 * The standard date-valued concept-property {@code deprecated} with {@code op=exists} is a presence
	 * check: {@code exists=true} selects the concepts that carry a deprecation date, {@code exists=false}
	 * their complement. (No date-value comparison is performed.)
	 */
	@Test
	public void testExpandWithDeprecatedExistsFilter_SelectsDeprecatedConcepts() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("CURRENT").setDisplay("Current concept");
		cs.addConcept().setCode("OLD").setDisplay("Deprecated concept")
			.addProperty().setCode("deprecated").setValue(new DateTimeType("2020-01-01"));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		assertThat(expandWithFilter("deprecated", FilterOperator.EXISTS, "true"))
			.containsExactlyInAnyOrder("OLD");
		assertThat(expandWithFilter("deprecated", FilterOperator.EXISTS, "false"))
			.containsExactlyInAnyOrder("CURRENT");
	}

	/**
	 * Expand a ValueSet composed of a single include on {@link TermTestUtil#URL_MY_CODE_SYSTEM} with the
	 * given filter, returning the resulting codes.
	 */
	private ArrayList<String> expandWithFilter(String theProperty, FilterOperator theOp, String theValue) {
		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET + "-" + theProperty + "-" + theValue);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty(theProperty)
			.setOp(theOp)
			.setValue(theValue);
		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		return toCodesContains(result.getExpansion().getContains());
	}

	/**
	 * Codes may contain query-syntax characters. The child/parent-exists filter must treat them as exact
	 * terms, not parse them as a query string.
	 */
	@Test
	public void testExpandWithChildExistsFilter_CodesWithSpecialCharacters() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		ConceptDefinitionComponent parent = cs.addConcept().setCode("P|A").setDisplay("Parent with pipe");
		parent.addConcept().setCode("C+1").setDisplay("Child with plus");
		parent.addConcept().setCode("C-2:x").setDisplay("Child with dash and colon");
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("child")
			.setOp(FilterOperator.EXISTS)
			.setValue("false");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("C+1", "C-2:x");
	}

	/**
	 * Same {@code child exists=false} leaf filter as the flat-hierarchy test below, but here the CodeSystem
	 * resource expresses its hierarchy via NESTED {@code CodeSystem.concept} arrays (as in the nested KDL
	 * representation), exercising the nested resource-loading path ({@code toPersistedConcepts}).
	 */
	@Test
	public void testExpandWithChildExistsFilter_NestedConceptHierarchy() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		ConceptDefinitionComponent p = cs.addConcept().setCode("P").setDisplay("Parent");
		ConceptDefinitionComponent c1 = p.addConcept().setCode("C1").setDisplay("Child 1");
		c1.addConcept().setCode("C2").setDisplay("Child 2");
		p.addConcept().setCode("C3").setDisplay("Child 3");
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("child")
			.setOp(FilterOperator.EXISTS)
			.setValue("false");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("C2", "C3");
	}

	/**
	 * Structural filters such as {@code descendent-of} must also work when the hierarchy is expressed FLAT
	 * via a {@code parent} concept-property, because the flat properties are turned into the same
	 * parent/child links that back the transitive-closure index.
	 */
	@Test
	public void testExpandWithDescendentOfFilter_FlatParentPropertyHierarchy() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addProperty()
			.setCode("parent")
			.setUri("http://hl7.org/fhir/concept-properties#parent")
			.setType(CodeSystem.PropertyType.CODE);
		cs.addConcept().setCode("P").setDisplay("Parent");
		cs.addConcept().setCode("C1").setDisplay("Child 1").addProperty().setCode("parent").setValue(new CodeType("P"));
		cs.addConcept().setCode("C2").setDisplay("Child 2").addProperty().setCode("parent").setValue(new CodeType("C1"));
		cs.addConcept().setCode("C3").setDisplay("Child 3").addProperty().setCode("parent").setValue(new CodeType("P"));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.DESCENDENTOF)
			.setValue("P");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("C1", "C2", "C3");
	}

	/**
	 * A CodeSystem whose hierarchy is expressed FLAT via a {@code parent} concept-property (canonical
	 * concept-properties URI) rather than nested {@code CodeSystem.concept} arrays must still support the
	 * {@code child exists=false} leaf filter (as used by the German KDL terminology).
	 */
	@Test
	public void testExpandWithChildExistsFilter_FlatParentPropertyHierarchy() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addProperty()
			.setCode("parent")
			.setUri("http://hl7.org/fhir/concept-properties#parent")
			.setType(CodeSystem.PropertyType.CODE);
		cs.addConcept().setCode("P").setDisplay("Parent");
		cs.addConcept().setCode("C1").setDisplay("Child 1").addProperty().setCode("parent").setValue(new CodeType("P"));
		cs.addConcept().setCode("C2").setDisplay("Child 2").addProperty().setCode("parent").setValue(new CodeType("C1"));
		cs.addConcept().setCode("C3").setDisplay("Child 3").addProperty().setCode("parent").setValue(new CodeType("P"));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("child")
			.setOp(FilterOperator.EXISTS)
			.setValue("false");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("C2", "C3");
	}

	/**
	 * The flat {@code parent} hierarchy must also be recognised when the CodeSystem does NOT declare the
	 * {@code parent} concept-property — it is matched by its reserved code name (as the German KDL
	 * terminology uses the codes directly, without a property declaration).
	 */
	@Test
	public void testExpandWithDescendentOfFilter_FlatParentPropertyUndeclared() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("P").setDisplay("Parent");
		cs.addConcept().setCode("C1").setDisplay("Child 1").addProperty().setCode("parent").setValue(new CodeType("P"));
		cs.addConcept().setCode("C2").setDisplay("Child 2").addProperty().setCode("parent").setValue(new CodeType("C1"));
		cs.addConcept().setCode("C3").setDisplay("Child 3").addProperty().setCode("parent").setValue(new CodeType("P"));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.DESCENDENTOF)
			.setValue("P");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("C1", "C2", "C3");
	}

	/**
	 * A {@code parent} property declared with a NON-canonical URI has an unknown meaning, so it must NOT be
	 * treated as hierarchy: no parent/child links are built from it.
	 */
	@Test
	public void testExpandWithDescendentOfFilter_FlatParentPropertyNonCanonicalUriNotLinked() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addProperty()
			.setCode("parent")
			.setUri("http://example.org/custom#parent")
			.setType(CodeSystem.PropertyType.CODE);
		cs.addConcept().setCode("P").setDisplay("Parent");
		cs.addConcept().setCode("C1").setDisplay("Child 1").addProperty().setCode("parent").setValue(new CodeType("P"));
		myCodeSystemDao.create(cs, mySrd);

		myTerminologyDeferredStorageSvc.saveAllDeferred();
		myBatch2JobHelper.awaitNoJobsRunning();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM)
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.DESCENDENTOF)
			.setValue("P");
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).isEmpty();
	}

	@Test
	public void testExpandWithCodesAndDisplayFilterPartialOnCodes() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addConcept(new ConceptReferenceComponent().setCode("hello"))
			.addConcept(new ConceptReferenceComponent().setCode("goodbye"));
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.ISA)
			.setValue("dogs");

		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter("hel"));
		logAndValidateValueSet(result);

		assertEquals(1, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("hello");

	}

	@Test
	public void testExpandWithCodesAndDisplayFilterPartialOnExpansion() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose().addInclude().setSystem(codeSystem.getUrl());
		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter("lab"));
		logAndValidateValueSet(result);

		assertEquals(1, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("labrador");

	}

	@Test
	public void testExpandWithCodesAndDisplayFilterPartialOnFilter() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addConcept(new ConceptReferenceComponent().setCode("hello"))
			.addConcept(new ConceptReferenceComponent().setCode("goodbye"));
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.ISA)
			.setValue("dogs");

		myValueSetDao.create(valueSet, mySrd);

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter("lab"));
		logAndValidateValueSet(result);

		assertEquals(1, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("labrador");

	}

	@Test
	public void testExpandWithDisplayInExternalValueSetFuzzyMatching() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setProperty("display").setOp(FilterOperator.EQUAL).setValue("parent a");
		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentA");

		vs = new ValueSet();
		include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setProperty("display").setOp(FilterOperator.EQUAL).setValue("pare");
		result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);
		codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentA", "ParentB", "ParentC");

		vs = new ValueSet();
		include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setProperty("display:exact").setOp(FilterOperator.EQUAL).setValue("pare");
		result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);
		codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).isEmpty();

	}

	@Test
	public void testExpandWithExcludeInExternalValueSet() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);

		ConceptSetComponent exclude = vs.getCompose().addExclude();
		exclude.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		exclude.addConcept().setCode("childAA");
		exclude.addConcept().setCode("childAAA");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentA", "ParentB", "childAB", "childAAB", "ParentC", "childBA", "childCA");
	}

	@Test
	public void testExpandWithIncludeContainingDashesInInclude() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		codeSystem.setVersion("SYSTEM VERSION");
		codeSystem.setContent(CodeSystemContentMode.NOTPRESENT);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		ResourceTable table = runInTransaction(() -> myResourceTableDao.findById(id.getIdPartAsLong()).orElseThrow(IllegalStateException::new));

		TermCodeSystemVersion cs = new TermCodeSystemVersion();
		cs.setResource(table);

		TermConcept concept;
		concept = new TermConcept(cs, "LA1111-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA2222-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA3333-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA1122-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA1133-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA4444-2");
		cs.getConcepts().add(concept);
		concept = new TermConcept(cs, "LA9999-7");
		cs.getConcepts().add(concept);

		myTermCodeSystemStorageSvc.storeNewCodeSystemVersion(TermTestUtil.URL_MY_CODE_SYSTEM, "SYSTEM NAME", "SYSTEM VERSION", cs, table);

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl())
			.addConcept(new ConceptReferenceComponent().setCode("LA2222-2"))
			.addConcept(new ConceptReferenceComponent().setCode("LA1122-2"));
		IIdType vsId = myValueSetDao.create(valueSet, mySrd).getId().toUnqualifiedVersionless();

		ValueSet expansion = myValueSetDao.expand(vsId, null, null);
		Set<String> codes = expansion
			.getExpansion()
			.getContains()
			.stream()
			.map(t -> t.getCode())
			.collect(Collectors.toSet());
		ourLog.info("Codes: {}", codes);
		assertThat(codes).containsExactlyInAnyOrder("LA2222-2", "LA1122-2");
	}

	@Test
	public void testExpandWithInvalidExclude() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);

		/*
		 * No system set on exclude
		 */
		ConceptSetComponent exclude = vs.getCompose().addExclude();
		exclude.addConcept().setCode("childAA");
		exclude.addConcept().setCode("childAAA");
		try {
			myValueSetDao.expand(vs, null);
			fail();
		} catch (InvalidRequestException e) {
			assertEquals(Msg.code(890) + "ValueSet contains exclude criteria with no system defined", e.getMessage());
		}
	}

	@Test
	public void testExpandWithIsAInExternalValueSet() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setOp(FilterOperator.ISA).setValue("childAA").setProperty("concept");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("childAA", "childAAA", "childAAB");

	}

	@Test
	public void testExpandWithIsAInExternalValueSetReindex() {
		TermReindexingSvcImpl.setForceSaveDeferredAlwaysForUnitTest(true);

		createExternalCsAndLocalVs();

		myResourceReindexingSvc.markAllResourcesForReindexing();
		myResourceReindexingSvc.forceReindexingPass();
		myResourceReindexingSvc.forceReindexingPass();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setOp(FilterOperator.ISA).setValue("childAA").setProperty("concept");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertEquals(3, codes.size());
		assertThat(codes).contains("childAA", "childAAA", "childAAB");

	}

	@Test
	public void testExpandWithDescendentOfInExternalValueSetReindex() {
		TermReindexingSvcImpl.setForceSaveDeferredAlwaysForUnitTest(true);

		createExternalCsAndLocalVs();

		myResourceReindexingSvc.markAllResourcesForReindexing();
		myResourceReindexingSvc.forceReindexingPass();
		myResourceReindexingSvc.forceReindexingPass();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setOp(FilterOperator.DESCENDENTOF).setValue("childAA").setProperty("concept");

		ValueSet result = myValueSetDao.expand(vs, null); // breakpoint
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertEquals(2, codes.size());
		assertThat(codes).containsExactlyInAnyOrder("childAAA", "childAAB");

	}

	@Test
	@Disabled
	public void testExpandWithNoResultsInLocalValueSet1() {
		createLocalCsAndVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addConcept().setCode("ZZZZ");

		try {
			myValueSetDao.expand(vs, null);
			fail();
		} catch (InvalidRequestException e) {
			assertEquals("Unable to find code 'ZZZZ' in code system http://example.com/my_code_system", e.getMessage());
		}

	}

	// TODO: get this working
	@Disabled
	@Test
	public void testExpandWithOpEquals() {


		ValueSet result = myValueSetDao.expandByIdentifier("http://hl7.org/fhir/ValueSet/doc-typecodes", new ValueSetExpansionOptions().setFilter(""));
		ourLog.debug(myFhirContext.newXmlParser().setPrettyPrint(true).encodeResourceToString(result));
	}

	@Test
	public void testExpandWithSystemAndCodesAndFilterKeywordInLocalValueSet() {
		createLocalCsAndVs();

		{
			ValueSet vs = new ValueSet();
			ConceptSetComponent include = vs.getCompose().addInclude();
			include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
			include.addConcept().setCode("AAA");

			include.addFilter().setProperty("display").setOp(FilterOperator.EQUAL).setValue("AAA");

			ValueSet result = myValueSetDao.expand(vs, null);

			// Technically it's not valid to expand a ValueSet with both includes and filters so the
			// result fails validation because of the input.. we're being permissive by allowing both
			// though, so we won't validate the input
			result.setCompose(new ValueSetComposeComponent());

			logAndValidateValueSet(result);

			ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
			assertThat(codes).containsExactlyInAnyOrder("AAA");

			int idx = codes.indexOf("AAA");
			assertEquals("AAA", result.getExpansion().getContains().get(idx).getCode());
			assertEquals("Code AAA", result.getExpansion().getContains().get(idx).getDisplay());
			assertEquals(TermTestUtil.URL_MY_CODE_SYSTEM, result.getExpansion().getContains().get(idx).getSystem());
		}

		// Now with a disjunction
		{
			ValueSet vs = new ValueSet();
			ConceptSetComponent include = vs.getCompose().addInclude();
			include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
			include.addConcept().setCode("A");

			include.addFilter().setProperty("display").setOp(FilterOperator.EQUAL).setValue("AAA");

			ValueSet result = myValueSetDao.expand(vs, null);

			// Technically it's not valid to expand a ValueSet with both includes and filters so the
			// result fails validation because of the input.. we're being permissive by allowing both
			// though, so we won't validate the input
			result.setCompose(new ValueSetComposeComponent());

			logAndValidateValueSet(result);

			ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
			assertThat(codes).isEmpty();

		}
	}

	@Test
	public void testExpandWithSystemAndCodesInExternalValueSet() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addConcept().setCode("ParentA");
		include.addConcept().setCode("childAA");
		include.addConcept().setCode("childAAA");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentA", "childAA", "childAAA");

		int idx = codes.indexOf("childAA");
		assertEquals("childAA", result.getExpansion().getContains().get(idx).getCode());
		assertEquals("Child AA", result.getExpansion().getContains().get(idx).getDisplay());
		assertEquals(TermTestUtil.URL_MY_CODE_SYSTEM, result.getExpansion().getContains().get(idx).getSystem());
	}

	@Test
	public void testExpandWithSystemAndCodesInLocalValueSet() {
		createLocalCsAndVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addConcept().setCode("A");
		include.addConcept().setCode("AA");
		include.addConcept().setCode("AAA");
		include.addConcept().setCode("AB");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("A", "AA", "AAA", "AB");

		int idx = codes.indexOf("AAA");
		assertEquals("AAA", result.getExpansion().getContains().get(idx).getCode());
		assertEquals("Code AAA", result.getExpansion().getContains().get(idx).getDisplay());
		assertEquals(TermTestUtil.URL_MY_CODE_SYSTEM, result.getExpansion().getContains().get(idx).getSystem());
		// ValueSet expansion = myValueSetDao.expandByIdentifier(URL_MY_VALUE_SET, "cervical");
		// ValueSet expansion = myValueSetDao.expandByIdentifier(URL_MY_VALUE_SET, "cervical");
		//
	}

	@Test
	public void testExpandWithSystemAndDisplayFilterBlank() {
		CodeSystem codeSystem = createExternalCsDogs();

		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		valueSet.getCompose()
			.addInclude()
			.setSystem(codeSystem.getUrl());

		ValueSet result = myValueSetDao.expand(valueSet, new ValueSetExpansionOptions().setFilter(""));
		logAndValidateValueSet(result);

		assertEquals(5, result.getExpansion().getTotal());
		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("hello", "goodbye", "dogs", "labrador", "beagle");

	}

	@Test
	public void testExpandWithSystemAndFilterInExternalValueSet() {
		createExternalCsAndLocalVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);

		include.addFilter().setProperty("display").setOp(FilterOperator.EQUAL).setValue("Parent B");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		ArrayList<String> codes = toCodesContains(result.getExpansion().getContains());
		assertThat(codes).containsExactlyInAnyOrder("ParentB");

	}

	@Test
	void testLargeCodeSystemIsFullyStoredWithoutDeferredProcessing() {
		// paused, so that the saveAllDeferred() in createExternalCsLarge() stores nothing and only the
		// storing transaction can write the concepts
		myTerminologyDeferredStorageSvc.setProcessDeferred(false);

		createExternalCsLarge();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addFilter().setProperty("concept").setOp(FilterOperator.DESCENDENTOF).setValue("codeA");

		ValueSet result = myValueSetDao.expand(vs, null);
		logAndValidateValueSet(result);

		assertThat(result.getExpansion().getContains()).hasSize(450);
	}

	/**
	 * A large CodeSystem whose hierarchy is expressed FLAT via a {@code parent} concept-property. The
	 * parent/child links built from the properties are stored with the resource, as the concepts are.
	 */
	@Test
	void testCreateLargeCodeSystem_FlatParentPropertyHierarchy_StoresAllLinksWithTheResource() {
		int childCount = 149;

		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setVersion("1");
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addProperty()
			.setCode("parent")
			.setUri("http://hl7.org/fhir/concept-properties#parent")
			.setType(CodeSystem.PropertyType.CODE);
		// the parent is listed before its children
		cs.addConcept().setCode("P").setDisplay("Parent");
		for (int i = 0; i < childCount; i++) {
			cs.addConcept().setCode("C" + i).setDisplay("Child " + i).addProperty().setCode("parent").setValue(new CodeType("P"));
		}

		// paused, so that nothing but the storing transaction can write the links
		myTerminologyDeferredStorageSvc.setProcessDeferred(false);
		myCodeSystemDao.create(cs, mySrd);

		runInTransaction(() -> {
			assertThat(myTermConceptDao.count()).isEqualTo(childCount + 1);
			assertThat(myTermConceptParentChildLinkDao.count()).isEqualTo(childCount);

			TermCodeSystemVersion version = myTermCodeSystemVersionDao.findByCodeSystemUriAndVersion(TermTestUtil.URL_MY_CODE_SYSTEM, "1");
			TermConcept parent = myTermConceptDao.findByCodeSystemAndCode(version.getPid(), "P").orElseThrow();
			List<TermConcept> children = myTermConceptDao.findAll().stream()
				.filter(concept -> !concept.getCode().equals("P"))
				.toList();
			assertThat(children)
				.hasSize(childCount)
				.allSatisfy(child -> assertThat(child.getParentPidsAsString()).isEqualTo(parent.getId().toString()));
		});
	}

	/**
	 * A large CodeSystem stored in a transaction that then rolls back leaves nothing behind: no concepts
	 * in the database, and nothing queued in memory, where a rollback would not reach it.
	 */
	@Test
	void testCreateLargeCodeSystem_TransactionRolledBack_LeavesNothingStoredOrQueued() {
		CodeSystem cs = new CodeSystem();
		cs.setUrl(TermTestUtil.URL_MY_CODE_SYSTEM);
		cs.setContent(CodeSystemContentMode.COMPLETE);
		ConceptDefinitionComponent root = cs.addConcept().setCode("root").setDisplay("Root");
		for (int i = 0; i < 149; i++) {
			root.addConcept().setCode("child" + i).setDisplay("Child " + i);
		}

		newTxTemplate().executeWithoutResult(tx -> {
			myCodeSystemDao.create(cs, mySrd);
			tx.setRollbackOnly();
		});

		assertThat(runInTransaction(() -> myTermConceptDao.count())).isZero();
		assertThat(myTerminologyDeferredStorageSvc.isStorageQueueEmpty(false))
			.as("Nothing of the rolled back CodeSystem is left waiting to be stored")
			.isTrue();
	}

	@Test
	public void testLookupSnomed() {
		CodeSystem codeSystem = new CodeSystem();
		codeSystem.setUrl("http://snomed.info/sct");
		codeSystem.setVersion("SYSTEM VERSION");
		codeSystem.setContent(CodeSystemContentMode.NOTPRESENT);
		IIdType id = myCodeSystemDao.create(codeSystem, mySrd).getId().toUnqualified();

		ResourceTable table = runInTransaction(() -> myResourceTableDao.findById(id.getIdPartAsLong()).orElseThrow(IllegalStateException::new));

		TermCodeSystemVersion cs = new TermCodeSystemVersion();
		cs.setResource(table);
		TermConcept parentA = new TermConcept(cs, "ParentA").setDisplay("Parent A");
		cs.getConcepts().add(parentA);
		myTermCodeSystemStorageSvc.storeNewCodeSystemVersion("http://snomed.info/sct", "Snomed CT", "SYSTEM VERSION", cs, table);

		StringType code = new StringType("ParentA");
		StringType system = new StringType("http://snomed.info/sct");
		IValidationSupport.LookupCodeResult outcome = myCodeSystemDao.lookupCode(code, system, null, mySrd);
		assertEquals(true, outcome.isFound());
	}

	/**
	 * Can't currently abort costly
	 */
	@Test
	@Disabled
	public void testRefuseCostlyExpansionFhirCodesystem() {
		createLocalCsAndVs();
		myStorageSettings.setMaximumExpansionSize(1);

		SearchParameterMap params = new SearchParameterMap();
		params.add(AuditEvent.SP_TYPE, new TokenParam(null, "http://hl7.org/fhir/ValueSet/audit-event-type").setModifier(TokenParamModifier.IN));
		try {
			myAuditEventDao.search(params);
			fail();
		} catch (InvalidRequestException e) {
			assertEquals("", e.getMessage());
		}
	}

	@Test
	public void testRefuseCostlyExpansionLocalCodesystem() {
		createLocalCsAndVs();
		myStorageSettings.setMaximumExpansionSize(1);

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "AAA").setModifier(TokenParamModifier.ABOVE));
		try {
			myObservationDao.search(params).size();
			fail();
		} catch (InternalErrorException e) {
			assertThat(e.getMessage()).contains(Msg.code(885) + "Expansion of ValueSet produced too many codes (maximum 1) - Operation aborted!");
		}
	}

	@Test
	public void testReindex() {
		createLocalCsAndVs();

		ValueSet vs = new ValueSet();
		ConceptSetComponent include = vs.getCompose().addInclude();
		include.setSystem(TermTestUtil.URL_MY_CODE_SYSTEM);
		include.addConcept().setCode("ZZZZ");

		myResourceReindexingSvc.markAllResourcesForReindexing();
		myResourceReindexingSvc.forceReindexingPass();
		myResourceReindexingSvc.forceReindexingPass();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();

		// Again
		myResourceReindexingSvc.markAllResourcesForReindexing();
		myResourceReindexingSvc.forceReindexingPass();
		myResourceReindexingSvc.forceReindexingPass();
		myTerminologyDeferredStorageSvc.saveDeferred();
		myTerminologyDeferredStorageSvc.saveDeferred();

	}

	@Test
	public void testSearchCodeAboveLocalCodesystem() {
		createLocalCsAndVs();

		Observation obsAA = new Observation();
		obsAA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("AA");
		IIdType idAA = myObservationDao.create(obsAA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsBA = new Observation();
		obsBA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("BA");
		myObservationDao.create(obsBA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsCA = new Observation();
		obsCA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("CA");
		myObservationDao.create(obsCA, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "AAA").setModifier(TokenParamModifier.ABOVE));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idAA.getValue());

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "A").setModifier(TokenParamModifier.ABOVE));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeBelowAndAboveUnknownCodeSystem() {

		SearchParameterMap params = new SearchParameterMap();

		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "childAA").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "childAA").setModifier(TokenParamModifier.ABOVE));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeBelowBuiltInCodesystem() {
		AllergyIntolerance ai1 = new AllergyIntolerance();
		ai1.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("active");
		String id1 = myAllergyIntoleranceDao.create(ai1, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai2 = new AllergyIntolerance();
		ai2.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("resolved");
		String id2 = myAllergyIntoleranceDao.create(ai2, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai3 = new AllergyIntolerance();
		ai3.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("inactive");
		myAllergyIntoleranceDao.create(ai3, mySrd).getId().toUnqualifiedVersionless().getValue();

		SearchParameterMap params;
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", "active"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", "active").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", "resolved").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id2);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", "resolved"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id2);

		// Unknown code
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical", "fooooo"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).isEmpty();

		// Unknown system
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical222222", "fooooo"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeBelowBuiltInCodesystemUnqualified() {
		AllergyIntolerance ai1 = new AllergyIntolerance();
		ai1.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("active");
		ai1.addCategory(org.hl7.fhir.r4.model.AllergyIntolerance.AllergyIntoleranceCategory.MEDICATION);
		String id1 = myAllergyIntoleranceDao.create(ai1, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai2 = new AllergyIntolerance();
		ai2.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("resolved");
		ai2.addCategory(org.hl7.fhir.r4.model.AllergyIntolerance.AllergyIntoleranceCategory.BIOLOGIC);
		String id2 = myAllergyIntoleranceDao.create(ai2, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai3 = new AllergyIntolerance();
		ai3.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("inactive");
		ai3.addCategory(org.hl7.fhir.r4.model.AllergyIntolerance.AllergyIntoleranceCategory.FOOD);
		myAllergyIntoleranceDao.create(ai3, mySrd).getId().toUnqualifiedVersionless().getValue();

		SearchParameterMap params;

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "active"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "active").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CATEGORY, new TokenParam(null, AllergyIntoleranceCategory.MEDICATION.toCode()).setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "resolved").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id2);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "resolved"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id2);

		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "FOO"));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeBelowExternalCodesystemLarge() {
		createExternalCsLarge();

		Observation obs0 = new Observation();
		obs0.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("codeA");
		IIdType id0 = myObservationDao.create(obs0, mySrd).getId().toUnqualifiedVersionless();

		Observation obs1 = new Observation();
		obs1.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("subCodeA1");
		IIdType id1 = myObservationDao.create(obs1, mySrd).getId().toUnqualifiedVersionless();

		Observation obs2 = new Observation();
		obs2.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("subCodeA2");
		IIdType id2 = myObservationDao.create(obs2, mySrd).getId().toUnqualifiedVersionless();

		Observation obs3 = new Observation();
		obs3.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("subCodeB3");
		myObservationDao.create(obs3, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "codeA").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(id0.getValue(), id1.getValue(), id2.getValue());

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "subCodeB1").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeBelowLocalCodesystem() {
		createLocalCsAndVs();

		Observation obsAA = new Observation();
		obsAA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("AA");
		IIdType idAA = myObservationDao.create(obsAA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsBA = new Observation();
		obsBA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("BA");
		myObservationDao.create(obsBA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsCA = new Observation();
		obsCA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("CA");
		myObservationDao.create(obsCA, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "A").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idAA.getValue());

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "AAA").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

	}

	@Test
	public void testSearchCodeInBuiltInValueSet() {
		AllergyIntolerance ai1 = new AllergyIntolerance();
		ai1.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("active");
		String id1 = myAllergyIntoleranceDao.create(ai1, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai2 = new AllergyIntolerance();
		ai2.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("resolved");
		String id2 = myAllergyIntoleranceDao.create(ai2, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai3 = new AllergyIntolerance();
		ai3.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("inactive");
		String id3 = myAllergyIntoleranceDao.create(ai3, mySrd).getId().toUnqualifiedVersionless().getValue();

		SearchParameterMap params;
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/allergyintolerance-clinical").setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1, id2, id3);

		// No codes in this one
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/allergy-intolerance-category").setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).isEmpty();

		// Invalid VS
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/FOO").setModifier(TokenParamModifier.IN));
		try {
			myAllergyIntoleranceDao.search(params);
		} catch (InvalidRequestException e) {
			assertEquals("Unable to find imported value set http://hl7.org/fhir/ValueSet/FOO", e.getMessage());
		}

	}

	@Test
	public void testSearchCodeInEmptyValueSet() {
		ValueSet valueSet = new ValueSet();
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		myValueSetDao.create(valueSet, mySrd);

		SearchParameterMap params;

		ourLog.info("testSearchCodeInEmptyValueSet without status");

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

		ourLog.info("testSearchCodeInEmptyValueSet with status");

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
		params.add(Observation.SP_STATUS, new TokenParam(null, "final"));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();

		ourLog.info("testSearchCodeInEmptyValueSet done");
	}

	/**
	 * An exclude that cannot be applied fails a {@code :in} search: skipping it would return resources whose codes
	 * the ValueSet author removed on purpose.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_tokenInWithAnExcludeNamingAnUninstalledCodeSystemVersion_failsRatherThanOverIncluding() {
		// Setup
		String csUrl = "http://example.com/CodeSystem/d7";
		String vsUrl = "http://example.com/ValueSet/d7";
		CodeSystem cs = new CodeSystem();
		cs.setUrl(csUrl);
		cs.setVersion("1.0.0");
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("KEEP");
		cs.addConcept().setCode("REMOVE");
		myCodeSystemDao.create(cs, mySrd);
		myTerminologyDeferredStorageSvc.saveDeferred();

		ValueSet vs = new ValueSet();
		vs.setUrl(vsUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(csUrl);
		vs.getCompose()
			.addExclude()
			.setSystem(csUrl)
			.setVersion("2.0.0")
			.addFilter()
			.setProperty("concept")
			.setOp(FilterOperator.ISA)
			.setValue("REMOVE");
		myValueSetDao.create(vs, mySrd);

		Observation removed = new Observation();
		removed.getCode().addCoding().setSystem(csUrl).setCode("REMOVE");
		myObservationDao.create(removed, mySrd);

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params)))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageNotContaining("ExpansionCouldNotBeCompletedInternallyException")
			.hasMessageContaining(csUrl + "|2.0.0");
	}

	/**
	 * With {@code useCurrentVersionForUnknownCodeSystemVersion} on, a {@code :in} search over a ValueSet naming an
	 * unknown CodeSystem version matches the listed codes the current version has.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_tokenInWithUseCurrentVersionAndIncludeNamingAnUnknownVersion_matchesCodesOfTheCurrentVersion() {
		// Setup
		setUseCurrentVersionForUnknownCodeSystemVersion(true);
		String csUrl = "http://example.com/CodeSystem/unknown-version";
		String vsUrl = "http://example.com/ValueSet/unknown-version";
		CodeSystem cs = new CodeSystem();
		cs.setUrl(csUrl);
		cs.setVersion("1.0.0");
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.setContent(CodeSystemContentMode.COMPLETE);
		cs.addConcept().setCode("A");
		myCodeSystemDao.create(cs, mySrd);
		myTerminologyDeferredStorageSvc.saveDeferred();

		ValueSet vs = new ValueSet();
		vs.setUrl(vsUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		ValueSet.ConceptSetComponent include = vs.getCompose().addInclude().setSystem(csUrl).setVersion("0.0.1");
		include.addConcept().setCode("A");
		include.addConcept().setCode("B");
		myValueSetDao.create(vs, mySrd);

		Observation codedA = new Observation();
		codedA.getCode().addCoding().setSystem(csUrl).setCode("A");
		String idA = myObservationDao.create(codedA, mySrd).getId().toUnqualifiedVersionless().getValue();
		Observation codedB = new Observation();
		codedB.getCode().addCoding().setSystem(csUrl).setCode("B");
		myObservationDao.create(codedB, mySrd);

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));

		// Test
		List<String> found = toUnqualifiedVersionlessIdValues(myObservationDao.search(params));

		// Verify
		assertThat(found).containsExactly(idA);
	}

	private void setUseCurrentVersionForUnknownCodeSystemVersion(boolean theUseCurrentVersion) {
		myStorageSettings.setUseCurrentVersionForUnknownCodeSystemVersion(theUseCurrentVersion);
	}

	/**
	 * {@code :in} tests whether a coding is in the ValueSet (R5 search, {@code in} modifier), and membership is what
	 * the ValueSet's expansion establishes. A ValueSet that enumerates codes from a code system the server does not
	 * have cannot be expanded (R5 {@code ValueSet/$expand} SHALL return an error), so the search fails rather than
	 * returning resources as members on the strength of the enumeration alone.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_tokenInOverAnEnumeratedIncludeOfAnUnknownCodeSystem_fails() {
		// Setup
		String csUrl = "http://example.com/CodeSystem/not-loaded";
		String vsUrl = "http://example.com/ValueSet/not-loaded";
		ValueSet vs = new ValueSet();
		vs.setUrl(vsUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(csUrl).addConcept().setCode("LISTED");
		myValueSetDao.create(vs, mySrd);

		Observation listed = new Observation();
		listed.getCode().addCoding().setSystem(csUrl).setCode("LISTED");
		myObservationDao.create(listed, mySrd);

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params)))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageNotContaining("ExpansionCouldNotBeCompletedInternallyException")
			.hasMessageContaining(csUrl);
	}


	@Test
	public void testSearchCodeInExternalCodesystem() {
		createExternalCsAndLocalVs();

		Observation obsPA = new Observation();
		obsPA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("ParentA");
		IIdType idPA = myObservationDao.create(obsPA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsAAA = new Observation();
		obsAAA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("childAAA");
		IIdType idAAA = myObservationDao.create(obsAAA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsAAB = new Observation();
		obsAAB.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("childAAB");
		IIdType idAAB = myObservationDao.create(obsAAB, mySrd).getId().toUnqualifiedVersionless();

		Observation obsCA = new Observation();
		obsCA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("CA");
		myObservationDao.create(obsCA, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "childAA").setModifier(TokenParamModifier.BELOW));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idAAA.getValue(), idAAB.getValue());

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(TermTestUtil.URL_MY_CODE_SYSTEM, "childAA").setModifier(TokenParamModifier.ABOVE));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idPA.getValue());

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idPA.getValue(), idAAA.getValue(), idAAB.getValue());

	}

	@Test
	public void testSearchCodeInFhirCodesystem() {
		createLocalCsAndVs();

		AuditEvent aeIn1 = new AuditEvent();
		aeIn1.getType().setSystem("http://dicom.nema.org/resources/ontology/DCM").setCode("110102");
		IIdType idIn1 = myAuditEventDao.create(aeIn1, mySrd).getId().toUnqualifiedVersionless();

		AuditEvent aeIn2 = new AuditEvent();
		aeIn2.getType().setSystem("http://terminology.hl7.org/CodeSystem/audit-event-type").setCode("rest");
		IIdType idIn2 = myAuditEventDao.create(aeIn2, mySrd).getId().toUnqualifiedVersionless();

		AuditEvent aeOut1 = new AuditEvent();
		aeOut1.getType().setSystem("http://example.com").setCode("foo");
		myAuditEventDao.create(aeOut1, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = new SearchParameterMap();
		params.add(AuditEvent.SP_TYPE, new TokenParam(null, "http://hl7.org/fhir/ValueSet/audit-event-type").setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myAuditEventDao.search(params))).containsExactlyInAnyOrder(idIn1.getValue(), idIn2.getValue());

		try {
			params = new SearchParameterMap();
			params.add(AuditEvent.SP_TYPE, new TokenParam(null, "http://hl7.org/fhir/ValueSet/v3-PurposeOfUse").setModifier(TokenParamModifier.IN));
		} catch (ResourceNotFoundException e) {
			//noinspection SpellCheckingInspection
			assertEquals("Unknown ValueSet: http%3A%2F%2Fhl7.org%2Ffhir%2FValueSet%2Fv3-PurposeOfUse", e.getMessage());
		}
	}

	@Test
	public void testSearchCodeInLocalCodesystem() {
		createLocalCsAndVs();

		Observation obsAA = new Observation();
		obsAA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("AA");
		IIdType idAA = myObservationDao.create(obsAA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsBA = new Observation();
		obsBA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("BA");
		IIdType idBA = myObservationDao.create(obsBA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsCA = new Observation();
		obsCA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("CA");
		myObservationDao.create(obsCA, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idAA.getValue(), idBA.getValue());

		myCaptureQueriesListener.clear();
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idAA.getValue(), idBA.getValue());
		myCaptureQueriesListener.logSelectQueriesForCurrentThread();

	}

	@Test
	public void testSearchCodeNotInLocalCodesystem() {
		createLocalCsAndVs();

		Observation obsAA = new Observation();
		obsAA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("AA");
		IIdType idAA = myObservationDao.create(obsAA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsBA = new Observation();
		obsBA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("BA");
		IIdType idBA = myObservationDao.create(obsBA, mySrd).getId().toUnqualifiedVersionless();

		Observation obsCA = new Observation();
		obsCA.getCode().addCoding().setSystem(TermTestUtil.URL_MY_CODE_SYSTEM).setCode("CA");
		IIdType idCA = myObservationDao.create(obsCA, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.NOT_IN));
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idCA.getValue());

		myCaptureQueriesListener.clear();
		assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).containsExactlyInAnyOrder(idCA.getValue());
		myCaptureQueriesListener.logSelectQueriesForCurrentThread();

	}

	/**
	 * A {@code :in} or {@code :not-in} search over a ValueSet with more codes than the maximum expansion size fails,
	 * rather than searching with only the codes up to the limit: {@code :in} would miss resources whose code is past
	 * it, and {@code :not-in} would return resources whose code is in the ValueSet past it.
	 */
	// Created by Claude Opus 5.5
	@ParameterizedTest(name = "modifier={0}, preExpanded={1}")
	@CsvSource({"IN, true", "IN, false", "NOT_IN, true", "NOT_IN, false"})
	void search_tokenInOrNotInOverAValueSetLargerThanTheMaximumExpansionSize_fails(
			TokenParamModifier theModifier, boolean thePreExpanded) {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(thePreExpanded, LARGE_VALUE_SET_CODE_COUNT);

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(theModifier));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd)))
				.isInstanceOf(NotImplementedOperationException.class)
				.hasMessageContaining(fixture.valueSetUrl())
				.hasMessageContaining("maximum expansion size")
				.hasMessageContaining("Unable to perform");
	}

	/**
	 * With the maximum expansion size set to {@link Integer#MAX_VALUE}, {@code :in} and {@code :not-in} searches
	 * still run and match on every code of the ValueSet.
	 */
	// Created by Claude Opus 5.5
	@ParameterizedTest(name = "preExpanded={0}")
	@ValueSource(booleans = {true, false})
	void search_tokenInAndNotInWithTheLargestMaximumExpansionSize_matchOnEveryCodeOfTheValueSet(boolean thePreExpanded) {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(thePreExpanded, LARGE_VALUE_SET_CODE_COUNT);
		myStorageSettings.setMaximumExpansionSize(Integer.MAX_VALUE);
		myValidationSupport.invalidateCaches();

		SearchParameterMap inParams = SearchParameterMap.newSynchronous();
		inParams.add(Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(TokenParamModifier.IN));
		SearchParameterMap notInParams = SearchParameterMap.newSynchronous();
		notInParams.add(
				Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(TokenParamModifier.NOT_IN));

		// Test
		List<String> foundIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(inParams, mySrd));
		List<String> foundNotIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(notInParams, mySrd));

		// Verify
		assertThat(foundIn).containsExactlyInAnyOrderElementsOf(fixture.idsInValueSet());
		assertThat(foundNotIn).containsExactly(fixture.idOutsideValueSet());
	}

	/**
	 * A ValueSet with exactly as many codes as the maximum expansion size is not over the limit, so {@code :in} and
	 * {@code :not-in} searches over it still run and match on every code.
	 */
	// Created by Claude Opus 5.5
	@ParameterizedTest(name = "preExpanded={0}")
	@ValueSource(booleans = {true, false})
	void search_tokenInAndNotInOverAValueSetAtTheMaximumExpansionSize_matchOnEveryCodeOfTheValueSet(boolean thePreExpanded) {
		// Setup
		LargeValueSetFixture fixture =
				createValueSetWithAnObservationPerCode(thePreExpanded, LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE);

		SearchParameterMap inParams = SearchParameterMap.newSynchronous();
		inParams.add(Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(TokenParamModifier.IN));
		SearchParameterMap notInParams = SearchParameterMap.newSynchronous();
		notInParams.add(
				Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(TokenParamModifier.NOT_IN));

		// Test
		List<String> foundIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(inParams, mySrd));
		List<String> foundNotIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(notInParams, mySrd));

		// Verify
		assertThat(foundIn).containsExactlyInAnyOrderElementsOf(fixture.idsInValueSet());
		assertThat(foundNotIn).containsExactly(fixture.idOutsideValueSet());
	}

	/**
	 * A paged {@code :in} search runs in a background search task, which records the failure's HTTP status and
	 * rethrows it on the request thread. An over-limit ValueSet must still fail with the 501 the synchronous search
	 * gives, not a 500.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_pagedTokenInOverAValueSetLargerThanTheMaximumExpansionSize_failsWithNotImplemented() {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);

		SearchParameterMap params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, fixture.valueSetUrl()).setModifier(TokenParamModifier.IN));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd)))
				.isInstanceOf(NotImplementedOperationException.class)
				.hasMessageContaining(fixture.valueSetUrl());
	}

	/**
	 * When the ValueSet expansion comes back with an error and no ValueSet, the {@code :in} search fails with that
	 * error, not with a {@link NullPointerException} reported as an internal error.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_tokenInWhenTheExpansionReturnsAnErrorAndNoValueSet_failsWithTheExpansionError() {
		// Setup
		String vsUrl = "http://example.com/ValueSet/expansion-error";
		String expansionError = "Stubbed expansion failure for " + vsUrl;
		IValidationSupport failingExpansion = new IValidationSupport() {
			@Override
			public FhirContext getFhirContext() {
				return myFhirContext;
			}

			@Override
			public boolean isValueSetSupported(ValidationSupportContext theContext, String theValueSetUrl) {
				return vsUrl.equals(theValueSetUrl);
			}

			@Override
			public ValueSetExpansionOutcome expandValueSet(
					ValidationSupportContext theContext, ValueSetExpansionOptions theOptions, String theValueSetUrl) {
				return new ValueSetExpansionOutcome(expansionError, false);
			}
		};

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));

		myAddedValidationSupport = failingExpansion;
		myJpaValidationSupportChain.addValidationSupport(0, failingExpansion);

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd)))
				.isInstanceOf(InvalidRequestException.class)
				.hasMessageContaining("HAPI-3101")
				.hasMessageContaining(expansionError);
	}

	/**
	 * Codes past the limit are dropped before the excludes are applied, so the codes left can be fewer than the limit
	 * and still be incomplete. The search must fail then too.
	 */
	// Created by Claude Fable 5.2
	@ParameterizedTest(name = "modifier={0}")
	@CsvSource({"IN", "NOT_IN"})
	void search_tokenInOrNotInWhenExcludesBringATruncatedExpansionUnderTheLimit_fails(TokenParamModifier theModifier) {
		// Setup
		createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);
		String vsUrl = createValueSetExcludingCodes("code0", "code1");

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(theModifier));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd)))
				.isInstanceOf(NotImplementedOperationException.class)
				.hasMessageContaining("HAPI-3102")
				.hasMessageContaining(vsUrl)
				.hasCauseInstanceOf(ExpansionTooCostlyException.class);
	}

	/**
	 * Excludes alone don't fail the search: with no more included codes than the limit, nothing was dropped.
	 */
	// Created by Claude Fable 5.2
	@Test
	void search_tokenInOverAValueSetWithExcludesAtTheMaximumExpansionSize_matchesOnTheCodesLeft() {
		// Setup
		LargeValueSetFixture fixture =
				createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE);
		String vsUrl = createValueSetExcludingCodes("code0");

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));

		// Test
		List<String> found = toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd));

		// Verify
		List<String> expected = fixture.idsInValueSet().subList(1, LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE);
		assertThat(found).containsExactlyInAnyOrderElementsOf(expected);
	}

	/**
	 * A ValueSet that is not stored in the repository is expanded by {@link InMemoryTerminologyServerValidationSupport},
	 * which returns every code whatever the limit. The set is complete, so the searches run.
	 */
	// Created by Claude Fable 5.2
	@Test
	void search_tokenInAndNotInOverALargeValueSetExpandedInMemory_matchOnEveryCodeOfTheValueSet() {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = new ValueSet();
		vs.setUrl("http://example.com/ValueSet/not-in-repository");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(LARGE_VALUE_SET_CODE_SYSTEM_URL);
		PrePopulatedValidationSupport valueSetSource = new PrePopulatedValidationSupport(myFhirContext);
		valueSetSource.addValueSet(vs);
		myAddedValidationSupport = valueSetSource;
		myJpaValidationSupportChain.addValidationSupport(valueSetSource);
		myValidationSupport.invalidateCaches();

		SearchParameterMap inParams = SearchParameterMap.newSynchronous();
		inParams.add(Observation.SP_CODE, new TokenParam(null, vs.getUrl()).setModifier(TokenParamModifier.IN));
		SearchParameterMap notInParams = SearchParameterMap.newSynchronous();
		notInParams.add(Observation.SP_CODE, new TokenParam(null, vs.getUrl()).setModifier(TokenParamModifier.NOT_IN));

		// Test
		List<String> foundIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(inParams, mySrd));
		List<String> foundNotIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(notInParams, mySrd));

		// Verify
		assertThat(foundIn).containsExactlyInAnyOrderElementsOf(fixture.idsInValueSet());
		assertThat(foundNotIn).containsExactly(fixture.idOutsideValueSet());
	}

	/**
	 * A ValueSet lists {@code code0} and {@code code1} and also includes a pre-expanded ValueSet with more codes than the
	 * limit, {@code code0} and {@code code1} among them. The search fails: the two codes found twice must not stop it
	 * from reading the rest of the pre-expanded ValueSet.
	 */
	// Created by Claude Opus 5.5
	@ParameterizedTest(name = "modifier={0}")
	@CsvSource({"IN", "NOT_IN"})
	void search_tokenInOrNotInOverAValueSetListingCodesOfAnIncludedPreExpandedValueSet_fails(
			TokenParamModifier theModifier) {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(true, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = newValueSetIncludingCodes(
				"http://example.com/ValueSet/listing-codes-of-an-included-value-set", "code0", "code1");
		vs.getCompose().addInclude().addValueSet(fixture.valueSetUrl());
		String vsUrl = createValueSet(vs, false);

		SearchParameterMap params = SearchParameterMap.newSynchronous();
		params.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(theModifier));

		// Test & Verify
		assertThatThrownBy(() -> toUnqualifiedVersionlessIdValues(myObservationDao.search(params, mySrd)))
				.isInstanceOf(NotImplementedOperationException.class)
				.hasMessageContaining("HAPI-3102")
				.hasMessageContaining(vsUrl);
	}

	/**
	 * Excluding a pre-expanded ValueSet removes all of its codes, even when the expansion has room for only one more
	 * code.
	 */
	// Created by Claude Opus 5.5
	@Test
	void search_tokenInAndNotInOverAValueSetExcludingAPreExpandedValueSet_matchOnTheCodesLeft() {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = createValueSetExcludingAPreExpandedValueSet();
		String vsUrl = vs.getUrl();

		SearchParameterMap inParams = SearchParameterMap.newSynchronous();
		inParams.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.IN));
		SearchParameterMap notInParams = SearchParameterMap.newSynchronous();
		notInParams.add(Observation.SP_CODE, new TokenParam(null, vsUrl).setModifier(TokenParamModifier.NOT_IN));

		// Test
		List<String> foundIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(inParams, mySrd));
		List<String> foundNotIn = toUnqualifiedVersionlessIdValues(myObservationDao.search(notInParams, mySrd));

		// Verify
		List<String> ids = fixture.idsInValueSet();
		assertThat(foundIn).containsExactlyInAnyOrder(ids.get(2), ids.get(3));
		assertThat(foundNotIn)
				.containsExactlyInAnyOrder(ids.get(0), ids.get(1), ids.get(4), fixture.idOutsideValueSet());
	}

	/**
	 * {@code $expand} with a count removes all the codes of an excluded pre-expanded ValueSet, even when the count
	 * leaves room for only one more code.
	 */
	// Created by Claude Opus 5.5
	@Test
	void expand_withACountOverAValueSetExcludingAPreExpandedValueSet_removesEveryExcludedCode() {
		// Setup
		createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = createValueSetExcludingAPreExpandedValueSet();
		// Three included codes leave room for one more
		ValueSetExpansionOptions options = new ValueSetExpansionOptions().setCount(4);

		// Test
		ValueSet expanded = myValueSetDao.expand(vs, options);

		// Verify
		assertThat(toCodesContains(expanded.getExpansion().getContains())).containsExactlyInAnyOrder("code2", "code3");
	}

	/**
	 * {@code $expand} with a count, inside the caller's transaction, does not leave the rows of an excluded
	 * pre-expanded ValueSet in the caller's persistence context.
	 */
	// Created by Claude Opus 5.5
	@Test
	void expand_withACountOverAValueSetExcludingAPreExpandedValueSet_keepsNoExcludedRowsInThePersistenceContext() {
		// Setup
		createValueSetWithAnObservationPerCode(false, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = createValueSetExcludingAPreExpandedValueSet();
		ValueSetExpansionOptions options = new ValueSetExpansionOptions().setCount(4);

		// Test
		List<String> managedEntityNames = runInTransaction(() -> {
			myValueSetDao.expand(vs, options);
			return myEntityManager.unwrap(Session.class).getStatistics().getEntityKeys().stream()
					.map(key -> ((EntityKey) key).getEntityName())
					.toList();
		});

		// Verify
		assertThat(managedEntityNames).doesNotContain(TermValueSetConceptView.class.getName());
	}

	/**
	 * {@code $expand} with a count reads an included pre-expanded ValueSet in one query when the codes listed before it
	 * are its first codes and leave room for only one more code.
	 */
	// Created by Claude Opus 5.5
	@Test
	void expand_withACountLeavingRoomForOneCodeBeforeAnIncludedPreExpandedValueSet_readsItInOneQuery() {
		// Setup
		LargeValueSetFixture fixture = createValueSetWithAnObservationPerCode(true, LARGE_VALUE_SET_CODE_COUNT);
		ValueSet vs = newValueSetIncludingCodes(
				"http://example.com/ValueSet/listing-the-first-codes-of-an-included-value-set", "code0", "code1");
		vs.getCompose().addInclude().addValueSet(fixture.valueSetUrl());
		createValueSet(vs, false);
		ValueSetExpansionOptions options = new ValueSetExpansionOptions().setCount(LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE);

		// Test
		myCaptureQueriesListener.clear();
		ValueSet expanded = myValueSetDao.expand(vs, options);

		// Verify
		assertThat(toCodesContains(expanded.getExpansion().getContains()))
				.containsExactlyInAnyOrder("code0", "code1", "code2");
		List<String> preExpandedValueSetReads = myCaptureQueriesListener.getSelectQueriesForCurrentThread().stream()
				.map(query -> query.getSql(false, false))
				.filter(sql -> sql.contains("CONCEPT_VALUESET_ORDER"))
				.toList();
		assertThat(preExpandedValueSetReads).hasSize(1);
	}

	/**
	 * Stores a pre-expanded ValueSet with {@code code0}, {@code code1} and {@code code4} of the CodeSystem that
	 * {@link #createValueSetWithAnObservationPerCode} stored. Then stores and returns a ValueSet, not pre-expanded, that
	 * includes {@code code2}, {@code code3} and {@code code4} and excludes the first ValueSet.
	 */
	private ValueSet createValueSetExcludingAPreExpandedValueSet() {
		String excludedUrl =
				createValueSet(newValueSetIncludingCodes("http://example.com/ValueSet/excluded", "code0", "code1", "code4"), true);

		ValueSet vs = newValueSetIncludingCodes(
				"http://example.com/ValueSet/excluding-a-pre-expanded-value-set", "code2", "code3", "code4");
		vs.getCompose().addExclude().addValueSet(excludedUrl);
		createValueSet(vs, false);
		return vs;
	}

	/**
	 * Returns a ValueSet, not stored, that lists the given codes of the CodeSystem that
	 * {@link #createValueSetWithAnObservationPerCode} stored.
	 */
	private ValueSet newValueSetIncludingCodes(String theUrl, String... theCodes) {
		ValueSet vs = new ValueSet();
		vs.setUrl(theUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		ValueSet.ConceptSetComponent include =
				vs.getCompose().addInclude().setSystem(LARGE_VALUE_SET_CODE_SYSTEM_URL);
		for (String code : theCodes) {
			include.addConcept().setCode(code);
		}
		return vs;
	}

	/**
	 * Stores the ValueSet and, if {@code thePreExpanded}, waits for its pre-expansion.
	 */
	private String createValueSet(ValueSet theValueSet, boolean thePreExpanded) {
		myStorageSettings.setPreExpandValueSets(thePreExpanded);
		myValueSetDao.create(theValueSet, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();
		if (thePreExpanded) {
			runInTransaction(() -> assertThat(myTermValueSetDao
							.findTermValueSetByUrlAndNullVersion(theValueSet.getUrl())
							.map(TermValueSet::getExpansionStatus))
					.contains(TermValueSetPreExpansionStatusEnum.EXPANDED));
		}
		myValidationSupport.invalidateCaches();
		return theValueSet.getUrl();
	}

	/**
	 * Stores a ValueSet including the whole CodeSystem that {@link #createValueSetWithAnObservationPerCode} stored,
	 * except for the given codes.
	 */
	private String createValueSetExcludingCodes(String... theCodes) {
		ValueSet vs = new ValueSet();
		vs.setUrl("http://example.com/ValueSet/with-excludes");
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(LARGE_VALUE_SET_CODE_SYSTEM_URL);
		ValueSet.ConceptSetComponent exclude =
				vs.getCompose().addExclude().setSystem(LARGE_VALUE_SET_CODE_SYSTEM_URL);
		for (String code : theCodes) {
			exclude.addConcept().setCode(code);
		}
		myValueSetDao.create(vs, mySrd);
		myValidationSupport.invalidateCaches();
		return vs.getUrl();
	}

	/**
	 * Stores a ValueSet including a whole CodeSystem of {@code theCodeCount} codes, one Observation per code and one
	 * Observation with a code from another system, then lowers the maximum expansion size to
	 * {@link #LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE}. The limit is lowered last, so pre-expansion stores every code.
	 */
	private LargeValueSetFixture createValueSetWithAnObservationPerCode(boolean thePreExpanded, int theCodeCount) {
		myStorageSettings.setPreExpandValueSets(thePreExpanded);
		String csUrl = LARGE_VALUE_SET_CODE_SYSTEM_URL;
		String vsUrl = "http://example.com/ValueSet/larger-than-limit";

		CodeSystem cs = new CodeSystem();
		cs.setUrl(csUrl);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.setContent(CodeSystemContentMode.COMPLETE);
		for (int i = 0; i < theCodeCount; i++) {
			cs.addConcept().setCode("code" + i);
		}
		myCodeSystemDao.create(cs, mySrd);
		myTerminologyDeferredStorageSvc.saveDeferred();

		ValueSet vs = new ValueSet();
		vs.setUrl(vsUrl);
		vs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		vs.getCompose().addInclude().setSystem(csUrl);
		myValueSetDao.create(vs, mySrd);
		myBatch2JobHelper.awaitNoJobsRunning();

		runInTransaction(() -> {
			Optional<TermValueSet> termValueSet = myTermValueSetDao.findTermValueSetByUrlAndNullVersion(vsUrl);
			if (thePreExpanded) {
				assertThat(termValueSet).isPresent();
				assertThat(termValueSet.get().getExpansionStatus()).isEqualTo(TermValueSetPreExpansionStatusEnum.EXPANDED);
				assertThat(termValueSet.get().getTotalConcepts()).isEqualTo((long) theCodeCount);
			} else {
				// With pre-expansion off, no TermValueSet is stored
				assertThat(termValueSet).isEmpty();
			}
		});

		List<String> idsInValueSet = new ArrayList<>();
		for (int i = 0; i < theCodeCount; i++) {
			Observation obs = new Observation();
			obs.getCode().addCoding().setSystem(csUrl).setCode("code" + i);
			idsInValueSet.add(myObservationDao.create(obs, mySrd).getId().toUnqualifiedVersionless().getValue());
		}
		Observation outside = new Observation();
		outside.getCode().addCoding().setSystem("http://example.com/CodeSystem/other").setCode("code0");
		String idOutsideValueSet =
				myObservationDao.create(outside, mySrd).getId().toUnqualifiedVersionless().getValue();

		myStorageSettings.setMaximumExpansionSize(LARGE_VALUE_SET_MAXIMUM_EXPANSION_SIZE);
		myValidationSupport.invalidateCaches();

		return new LargeValueSetFixture(vsUrl, idsInValueSet, idOutsideValueSet);
	}

	@Test
	public void testSearchCodeInUnknownCodeSystem() {
		SearchParameterMap params = new SearchParameterMap();

		try {
			params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
			assertThat(toUnqualifiedVersionlessIdValues(myObservationDao.search(params))).isEmpty();
		} catch (ResourceNotFoundException e) {
			//noinspection SpellCheckingInspection
			assertEquals(Msg.code(2788) + "Unknown ValueSet: http%3A%2F%2Fexample.com%2Fmy_value_set", e.getMessage());
		}
	}

	@Test
	public void testSearchCodeInValueSetThatImportsInvalidCodeSystem() {
		ValueSet valueSet = new ValueSet();
		valueSet.getCompose().addInclude().addValueSet("http://non_existant_VS");
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		IIdType vsId = myValueSetDao.create(valueSet, mySrd).getId().toUnqualifiedVersionless();

		SearchParameterMap params;

		ourLog.info("testSearchCodeInEmptyValueSet without status");

		params = new SearchParameterMap();
		params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
		try {
			myObservationDao.search(params);
		} catch (InvalidRequestException e) {
			assertEquals("Unable to expand imported value set: Unable to find imported value set http://non_existant_VS", e.getMessage());
		}

		// Now let's update 
		valueSet = new ValueSet();
		valueSet.setId(vsId);
		valueSet.getCompose().addInclude().setSystem("http://terminology.hl7.org/CodeSystem/v3-MaritalStatus").addConcept().setCode("A");
		valueSet.setUrl(TermTestUtil.URL_MY_VALUE_SET);
		myValueSetDao.update(valueSet, mySrd).getId().toUnqualifiedVersionless();

		try {
			params = new SearchParameterMap();
			params.add(Observation.SP_CODE, new TokenParam(null, TermTestUtil.URL_MY_VALUE_SET).setModifier(TokenParamModifier.IN));
			params.add(Observation.SP_STATUS, new TokenParam(null, "final"));
		} catch (ResourceNotFoundException e) {
			//noinspection SpellCheckingInspection
			assertEquals("Unknown ValueSet: http%3A%2F%2Fnon_existant_VS", e.getMessage());
		}

	}

	/**
	 * Todo: not yet implemented
	 */
	@Test
	@Disabled
	public void testSearchCodeNotInBuiltInValueSet() {
		AllergyIntolerance ai1 = new AllergyIntolerance();
		ai1.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("active");
		String id1 = myAllergyIntoleranceDao.create(ai1, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai2 = new AllergyIntolerance();
		ai2.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("resolved");
		String id2 = myAllergyIntoleranceDao.create(ai2, mySrd).getId().toUnqualifiedVersionless().getValue();

		AllergyIntolerance ai3 = new AllergyIntolerance();
		ai3.getClinicalStatus().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/allergyintolerance-clinical").setCode("inactive");
		String id3 = myAllergyIntoleranceDao.create(ai3, mySrd).getId().toUnqualifiedVersionless().getValue();

		SearchParameterMap params;
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/allergy-intolerance-status").setModifier(TokenParamModifier.NOT_IN));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).isEmpty();

		// No codes in this one
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/allergy-intolerance-criticality").setModifier(TokenParamModifier.NOT_IN));
		assertThat(toUnqualifiedVersionlessIdValues(myAllergyIntoleranceDao.search(params))).containsExactlyInAnyOrder(id1, id2, id3);

		// Invalid VS
		params = new SearchParameterMap();
		params.add(AllergyIntolerance.SP_CLINICAL_STATUS, new TokenParam(null, "http://hl7.org/fhir/ValueSet/FOO").setModifier(TokenParamModifier.NOT_IN));
		try {
			myAllergyIntoleranceDao.search(params);
		} catch (InvalidRequestException e) {
			assertEquals("Unable to find imported value set http://hl7.org/fhir/ValueSet/FOO", e.getMessage());
		}

	}

	@Test
	void termConceptDesignationOver2000CharVal() {
		createExternalCsDogs();

		final String stringWith8000Chars = IntStream.range(0, 8000)
			.mapToObj(anInt -> "B")
			.collect(Collectors.joining());

		runInTransaction(()->{
			assertThat(myTermConceptDesignationDao.findAll()).asList().isEmpty();
			TermConcept concept = myTermConceptDao.findAll().iterator().next();
			final TermConceptDesignation termConceptDesignation8000Chars = new TermConceptDesignation();
			termConceptDesignation8000Chars.setConcept(concept);
			termConceptDesignation8000Chars.setCodeSystemVersion(concept.getCodeSystemVersion());
			termConceptDesignation8000Chars.setValue(stringWith8000Chars);
			myTermConceptDesignationDao.save(termConceptDesignation8000Chars);
		});

		final List<TermConceptDesignation> allTermConceptDesignations  = myTermConceptDesignationDao.findAll();

		assertThat(allTermConceptDesignations)
			.hasSize(1);

		final TermConceptDesignation termConceptDesignationFromDb = allTermConceptDesignations.get(0);

		assertThat(termConceptDesignationFromDb.getValue())
			.isEqualTo(stringWith8000Chars);
	}

	@Test
	void testLookupCode_withCodeSystemContainingBooleanProperty() {
		// Set up
		CodeSystem cs = new CodeSystem();
		cs.setUrl("http://example.com/test-cs");
		cs.setContent(CodeSystem.CodeSystemContentMode.COMPLETE);
		cs.setStatus(Enumerations.PublicationStatus.ACTIVE);
		cs.addProperty().setCode("conductible").setType(CodeSystem.PropertyType.BOOLEAN);

		CodeSystem.ConceptDefinitionComponent concept = cs.addConcept();
		concept.setCode("TEST");
		concept.setDisplay("Test Code");
		concept.addProperty().setCode("conductible").setValue(new BooleanType(true));

		myCodeSystemDao.create(cs, mySrd);

		// Execute
		IValidationSupport.LookupCodeResult result = myValidationSupport.lookupCode(
			new ValidationSupportContext(myValidationSupport),
			new LookupCodeRequest("http://example.com/test-cs", "TEST")
		);

		// Verify
		assertThat(result).isNotNull();
		assertThat(result.isFound()).isTrue();
		assertThat(result.getProperties()).hasSize(1);
	}

	private ArrayList<String> toCodesContains(List<ValueSetExpansionContainsComponent> theContains) {
		ArrayList<String> retVal = new ArrayList<>();
		for (ValueSetExpansionContainsComponent next : theContains) {
			retVal.add(next.getCode());
		}
		return retVal;
	}

	private record LargeValueSetFixture(String valueSetUrl, List<String> idsInValueSet, String idOutsideValueSet) {}
}
