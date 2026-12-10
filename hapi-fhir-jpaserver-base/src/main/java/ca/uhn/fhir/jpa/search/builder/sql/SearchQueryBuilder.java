/*-
 * #%L
 * HAPI FHIR JPA Server
 * %%
 * Copyright (C) 2014 - 2026 Smile CDR, Inc.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package ca.uhn.fhir.jpa.search.builder.sql;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.RuntimeSearchParam;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.interceptor.model.RequestPartitionId;
import ca.uhn.fhir.jpa.config.HibernatePropertiesProvider;
import ca.uhn.fhir.jpa.model.config.PartitionSettings;
import ca.uhn.fhir.jpa.model.dao.JpaPid;
import ca.uhn.fhir.jpa.model.dialect.IHapiFhirDialect;
import ca.uhn.fhir.jpa.model.entity.StorageSettings;
import ca.uhn.fhir.jpa.search.builder.QueryStack;
import ca.uhn.fhir.jpa.search.builder.predicate.BaseJoiningPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.BaseSearchParamPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.BaseTokenPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ComboNonUniqueSearchParameterPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ComboUniqueSearchParameterPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.CoordsPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.DatePredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.NumberPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.QuantityNormalizedPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.QuantityPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceHistoryPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceHistoryProvenancePredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceIdPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceLinkForHasParameterPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceLinkPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.ResourceTablePredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.SearchParamPresentPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.StringPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.TagPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.TokenPredicateBuilder;
import ca.uhn.fhir.jpa.search.builder.predicate.UriPredicateBuilder;
import ca.uhn.fhir.jpa.util.QueryParameterUtils;
import ca.uhn.fhir.rest.api.RestSearchParameterTypeEnum;
import ca.uhn.fhir.rest.api.SearchIncludeDeletedEnum;
import ca.uhn.fhir.rest.param.DateParam;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.param.ParamPrefixEnum;
import com.healthmarketscience.sqlbuilder.BinaryCondition;
import com.healthmarketscience.sqlbuilder.ComboCondition;
import com.healthmarketscience.sqlbuilder.ComboExpression;
import com.healthmarketscience.sqlbuilder.Condition;
import com.healthmarketscience.sqlbuilder.CustomSql;
import com.healthmarketscience.sqlbuilder.FunctionCall;
import com.healthmarketscience.sqlbuilder.InCondition;
import com.healthmarketscience.sqlbuilder.NotCondition;
import com.healthmarketscience.sqlbuilder.OrderObject;
import com.healthmarketscience.sqlbuilder.SelectQuery;
import com.healthmarketscience.sqlbuilder.dbspec.Join;
import com.healthmarketscience.sqlbuilder.dbspec.basic.DbColumn;
import com.healthmarketscience.sqlbuilder.dbspec.basic.DbJoin;
import com.healthmarketscience.sqlbuilder.dbspec.basic.DbSchema;
import com.healthmarketscience.sqlbuilder.dbspec.basic.DbSpec;
import com.healthmarketscience.sqlbuilder.dbspec.basic.DbTable;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.dialect.SQLServerDialect;
import org.hibernate.dialect.pagination.AbstractLimitHandler;
import org.hibernate.query.TypedParameterValue;
import org.hibernate.query.internal.QueryOptionsImpl;
import org.hibernate.query.spi.Limit;
import org.hibernate.query.spi.QueryOptions;
import org.hibernate.type.StandardBasicTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static ca.uhn.fhir.rest.api.RestSearchParameterTypeEnum.TOKEN;
import static ca.uhn.fhir.rest.param.ParamPrefixEnum.GREATERTHAN;
import static ca.uhn.fhir.rest.param.ParamPrefixEnum.GREATERTHAN_OR_EQUALS;
import static ca.uhn.fhir.rest.param.ParamPrefixEnum.LESSTHAN;
import static ca.uhn.fhir.rest.param.ParamPrefixEnum.LESSTHAN_OR_EQUALS;
import static ca.uhn.fhir.rest.param.ParamPrefixEnum.NOT_EQUAL;
import static org.apache.commons.lang3.ObjectUtils.defaultIfNull;

public class SearchQueryBuilder {

	private static final String DEFAULT_ALIAS_PREFIX = DbSpec.DEFAULT_ALIAS_PREFIX;
	private static final String CHILD_ALIAS_PREFIX = "s";

	/**
	 * Renders as the SQL <code>IN</code> operator between a column and a subselect. The surrounding
	 * spaces matter: the SQL builder library appends the operator verbatim.
	 */
	private static final String SQL_IN_OPERATOR = " IN ";

	private static final Logger ourLog = LoggerFactory.getLogger(SearchQueryBuilder.class);
	private final String myBindVariableSubstitutionBase;
	private final ArrayList<Object> myBindVariableValues;
	private final DbSpec mySpec;
	private final DbSchema mySchema;
	private final SelectQuery mySelect;
	private final PartitionSettings myPartitionSettings;
	private final RequestPartitionId myRequestPartitionId;
	private final String myResourceType;
	private final StorageSettings myStorageSettings;
	private final FhirContext myFhirContext;
	private final SqlObjectFactory mySqlBuilderFactory;
	private final boolean myCountQuery;
	private final Dialect myDialect;
	private final HibernatePropertiesProvider myDialectProvider;
	private final boolean mySelectPartitionId;
	private boolean mySelectResourceType;
	private boolean myMatchNothing;
	private ResourceTablePredicateBuilder myResourceTableRoot;
	private boolean myHaveAtLeastOnePredicate;
	private BaseJoiningPredicateBuilder myFirstPredicateBuilder;
	private boolean myNeedResourceTableRoot;
	private int myNextNearnessColumnId = 0;
	private DbColumn mySelectedResourceIdColumn;
	private DbColumn mySelectedPartitionIdColumn;
	private final TuplePredicateBuilder myTuplePredicateBuilder;

	/**
	 * Constructor
	 */
	public SearchQueryBuilder(
			FhirContext theFhirContext,
			StorageSettings theStorageSettings,
			PartitionSettings thePartitionSettings,
			RequestPartitionId theRequestPartitionId,
			String theResourceType,
			SqlObjectFactory theSqlBuilderFactory,
			HibernatePropertiesProvider theDialectProvider,
			boolean theCountQuery,
			boolean theSelectResourceType) {
		this(
				theFhirContext,
				theStorageSettings,
				thePartitionSettings,
				theRequestPartitionId,
				theResourceType,
				theSqlBuilderFactory,
				UUID.randomUUID() + "-",
				theDialectProvider.getDialect(),
				theDialectProvider,
				theCountQuery,
				new ArrayList<>(),
				thePartitionSettings.isPartitioningEnabled(),
				theSelectResourceType,
				new DbSpec(DEFAULT_ALIAS_PREFIX));
	}

	/**
	 * Constructor for child SQL Builders
	 */
	private SearchQueryBuilder(
			FhirContext theFhirContext,
			StorageSettings theStorageSettings,
			PartitionSettings thePartitionSettings,
			RequestPartitionId theRequestPartitionId,
			String theResourceType,
			SqlObjectFactory theSqlBuilderFactory,
			String theBindVariableSubstitutionBase,
			Dialect theDialect,
			HibernatePropertiesProvider theDialectProvider,
			boolean theCountQuery,
			ArrayList<Object> theBindVariableValues,
			boolean theSelectPartitionId,
			boolean theSelectResourceType,
			DbSpec theSpec) {
		myFhirContext = theFhirContext;
		myStorageSettings = theStorageSettings;
		myPartitionSettings = thePartitionSettings;
		myRequestPartitionId = theRequestPartitionId;
		myResourceType = theResourceType;
		mySqlBuilderFactory = theSqlBuilderFactory;
		myCountQuery = theCountQuery;
		myDialect = theDialect;
		myDialectProvider = theDialectProvider;
		mySpec = theSpec;
		mySchema = mySpec.addDefaultSchema();
		mySelect = new SelectQuery();

		myBindVariableSubstitutionBase = theBindVariableSubstitutionBase;
		myBindVariableValues = theBindVariableValues;
		mySelectPartitionId = theSelectPartitionId;
		mySelectResourceType = theSelectResourceType;
		myTuplePredicateBuilder = new TuplePredicateBuilder(this);
	}

	public TuplePredicateBuilder getTuplePredicateBuilder() {
		return myTuplePredicateBuilder;
	}

	public FhirContext getFhirContext() {
		return myFhirContext;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a Composite Unique search parameter
	 */
	public ComboUniqueSearchParameterPredicateBuilder addComboUniquePredicateBuilder() {
		ComboUniqueSearchParameterPredicateBuilder retVal =
				mySqlBuilderFactory.newComboUniqueSearchParameterPredicateBuilder(this);
		addTable(retVal, null);
		return retVal;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a Composite Unique search parameter
	 */
	public ComboNonUniqueSearchParameterPredicateBuilder addComboNonUniquePredicateBuilder() {
		ComboNonUniqueSearchParameterPredicateBuilder retVal =
				mySqlBuilderFactory.newComboNonUniqueSearchParameterPredicateBuilder(this);
		addTable(retVal, null);
		return retVal;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a COORDS search parameter
	 */
	public CoordsPredicateBuilder addCoordsPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		CoordsPredicateBuilder retVal = mySqlBuilderFactory.coordsPredicateBuilder(this);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a DATE search parameter
	 */
	public DatePredicateBuilder addDatePredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		DatePredicateBuilder retVal = mySqlBuilderFactory.dateIndexTable(this);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a DATE search parameter
	 */
	public DatePredicateBuilder createDatePredicateBuilder() {
		return mySqlBuilderFactory.dateIndexTable(this);
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a NUMBER search parameter
	 */
	public NumberPredicateBuilder addNumberPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		NumberPredicateBuilder retVal = createNumberPredicateBuilder();
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a NUMBER search parameter
	 */
	public NumberPredicateBuilder createNumberPredicateBuilder() {
		return mySqlBuilderFactory.numberIndexTable(this);
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on the Resource table
	 */
	public ResourceTablePredicateBuilder addResourceTablePredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		ResourceTablePredicateBuilder retVal = mySqlBuilderFactory.resourceTable(this, SearchIncludeDeletedEnum.NEVER);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a QUANTITY search parameter
	 */
	public QuantityPredicateBuilder addQuantityPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		QuantityPredicateBuilder retVal = createQuantityPredicateBuilder();
		addTable(retVal, theSourceJoinColumn);

		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a QUANTITY search parameter
	 */
	public QuantityPredicateBuilder createQuantityPredicateBuilder() {
		return mySqlBuilderFactory.quantityIndexTable(this);
	}

	public QuantityNormalizedPredicateBuilder addQuantityNormalizedPredicateBuilder(
			@Nullable DbColumn[] theSourceJoinColumn) {

		QuantityNormalizedPredicateBuilder retVal = mySqlBuilderFactory.quantityNormalizedIndexTable(this);
		addTable(retVal, theSourceJoinColumn);

		return retVal;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a <code>_source</code> search parameter
	 */
	public ResourceHistoryProvenancePredicateBuilder addResourceHistoryProvenancePredicateBuilder(
			@Nullable DbColumn[] theSourceJoinColumn, SelectQuery.JoinType theJoinType) {
		ResourceHistoryProvenancePredicateBuilder retVal =
				mySqlBuilderFactory.newResourceHistoryProvenancePredicateBuilder(this);
		addTable(retVal, theSourceJoinColumn, theJoinType);
		return retVal;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a <code>_source</code> search parameter
	 */
	public ResourceHistoryPredicateBuilder addResourceHistoryPredicateBuilder(
			@Nullable DbColumn[] theSourceJoinColumn, SelectQuery.JoinType theJoinType) {
		ResourceHistoryPredicateBuilder retVal = mySqlBuilderFactory.newResourceHistoryPredicateBuilder(this);
		addTable(retVal, theSourceJoinColumn, theJoinType);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a REFERENCE search parameter
	 */
	public ResourceLinkPredicateBuilder addReferencePredicateBuilder(
			QueryStack theQueryStack, @Nullable DbColumn[] theSourceJoinColumn) {
		ResourceLinkPredicateBuilder retVal = createReferencePredicateBuilder(theQueryStack);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a REFERENCE search parameter
	 */
	public ResourceLinkPredicateBuilder createReferencePredicateBuilder(QueryStack theQueryStack) {
		return mySqlBuilderFactory.resourceLinkIndexTable(theQueryStack, this);
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a resource link where the
	 * source and target are reversed. This is used for _has queries.
	 */
	public ResourceLinkPredicateBuilder addResourceLinkForHasParameterPredicateBuilderReversed(
			QueryStack theQueryStack, DbColumn[] theSourceJoinColumn) {
		ResourceLinkForHasParameterPredicateBuilder retVal =
				mySqlBuilderFactory.resourceLinkForHasParameterIndexTable(theQueryStack, this);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a STRING search parameter
	 */
	public StringPredicateBuilder addStringPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		StringPredicateBuilder retVal = createStringPredicateBuilder();
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a STRING search parameter
	 */
	public StringPredicateBuilder createStringPredicateBuilder() {
		return mySqlBuilderFactory.stringIndexTable(this);
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a <code>_tag</code> search parameter
	 */
	public TagPredicateBuilder addTagPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		TagPredicateBuilder retVal = mySqlBuilderFactory.newTagPredicateBuilder(this);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a TOKEN search parameter
	 */
	public TokenPredicateBuilder addTokenPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		TokenPredicateBuilder retVal = createTokenPredicateBuilder();
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Adds a predicate builder for a TOKEN search parameter.
	 * If a custom-index provider is configured, it builds the predicate; otherwise it falls back to the built-in token table.
	 */
	public BaseTokenPredicateBuilder addTokenPredicateBuilder(
			@Nullable DbColumn[] theSourceJoinColumn, RuntimeSearchParam theSearchParam) {
		Optional<BaseSearchParamPredicateBuilder> custom = getCustomPredicateBuilder(TOKEN, theSearchParam.getName());
		if (custom.isPresent()) {
			BaseTokenPredicateBuilder retVal = (BaseTokenPredicateBuilder) custom.get();
			addTable(retVal, theSourceJoinColumn);
			return retVal;
		}
		return addTokenPredicateBuilder(theSourceJoinColumn);
	}

	/**
	 * Returns a custom-index predicate builder for the given search parameter, or empty if none handles it.
	 */
	public Optional<BaseSearchParamPredicateBuilder> getCustomPredicateBuilder(
			RestSearchParameterTypeEnum theParamType, String theParamName) {
		return mySqlBuilderFactory.provideCustomPredicateBuilder(this, theParamType, theParamName);
	}

	/**
	 * Create a predicate builder for selecting on a TOKEN search parameter
	 */
	public TokenPredicateBuilder createTokenPredicateBuilder() {
		return mySqlBuilderFactory.tokenIndexTable(this);
	}

	public void addCustomJoin(
			SelectQuery.JoinType theJoinType, DbTable theFromTable, DbTable theToTable, Condition theCondition) {
		mySelect.addCustomJoin(theJoinType, theFromTable, theToTable, theCondition);
	}

	public ComboCondition createOnCondition(DbColumn[] theSourceColumn, DbColumn[] theTargetColumn) {
		ComboCondition onCondition = ComboCondition.and();
		for (int i = 0; i < theSourceColumn.length; i += 1) {
			onCondition.addCondition(BinaryCondition.equalTo(theSourceColumn[i], theTargetColumn[i]));
		}
		return onCondition;
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for selecting on a <code>:missing</code> search parameter
	 */
	public SearchParamPresentPredicateBuilder addSearchParamPresentPredicateBuilder(
			@Nullable DbColumn[] theSourceJoinColumn) {
		SearchParamPresentPredicateBuilder retVal = mySqlBuilderFactory.searchParamPresentPredicateBuilder(this);
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create, add and return a predicate builder (or a root query if no root query exists yet) for selecting on a URI search parameter
	 */
	public UriPredicateBuilder addUriPredicateBuilder(@Nullable DbColumn[] theSourceJoinColumn) {
		UriPredicateBuilder retVal = createUriPredicateBuilder();
		addTable(retVal, theSourceJoinColumn);
		return retVal;
	}

	/**
	 * Create a predicate builder for selecting on a URI search parameter
	 */
	public UriPredicateBuilder createUriPredicateBuilder() {
		return mySqlBuilderFactory.uriIndexTable(this);
	}

	public SqlObjectFactory getSqlBuilderFactory() {
		return mySqlBuilderFactory;
	}

	public ResourceIdPredicateBuilder newResourceIdBuilder() {
		return mySqlBuilderFactory.resourceId(this);
	}

	/**
	 * Add and return a predicate builder (or a root query if no root query exists yet) for an arbitrary table
	 */
	private void addTable(BaseJoiningPredicateBuilder thePredicateBuilder, @Nullable DbColumn[] theSourceJoinColumn) {
		addTable(thePredicateBuilder, theSourceJoinColumn, SelectQuery.JoinType.INNER);
	}

	private void addTable(
			BaseJoiningPredicateBuilder thePredicateBuilder,
			@Nullable DbColumn[] theSourceJoinColumns,
			SelectQuery.JoinType theJoinType) {
		if (theSourceJoinColumns != null) {
			DbTable fromTable = theSourceJoinColumns[0].getTable();
			DbTable toTable = thePredicateBuilder.getTable();
			DbColumn[] toColumn = toJoinColumns(thePredicateBuilder);
			addJoin(fromTable, toTable, theSourceJoinColumns, toColumn, theJoinType);
		} else {
			if (myFirstPredicateBuilder == null) {

				BaseJoiningPredicateBuilder root;
				if (!myNeedResourceTableRoot) {
					root = thePredicateBuilder;
				} else {
					if (thePredicateBuilder instanceof ResourceTablePredicateBuilder) {
						root = thePredicateBuilder;
					} else {
						root = mySqlBuilderFactory.resourceTable(this, SearchIncludeDeletedEnum.NEVER);
					}
				}

				if (myCountQuery) {
					mySelect.addCustomColumns(
							FunctionCall.count().setIsDistinct(true).addColumnParams(root.getResourceIdColumn()));
				} else {
					if (mySelectPartitionId) {
						mySelectedResourceIdColumn = root.getResourceIdColumn();
						mySelectedPartitionIdColumn = root.getPartitionIdColumn();
						mySelect.addColumns(mySelectedPartitionIdColumn, mySelectedResourceIdColumn);
					} else {
						mySelectedResourceIdColumn = root.getResourceIdColumn();
						mySelect.addColumns(mySelectedResourceIdColumn);
					}

					if (mySelectResourceType) {
						mySelect.addColumns(root.getResourceTypeColumn());
					}
				}
				mySelect.addFromTable(root.getTable());
				myFirstPredicateBuilder = root;

				if (!myNeedResourceTableRoot || (thePredicateBuilder instanceof ResourceTablePredicateBuilder)) {
					return;
				}
			}

			DbTable fromTable = myFirstPredicateBuilder.getTable();
			DbTable toTable = thePredicateBuilder.getTable();
			DbColumn[] fromColumn = toJoinColumns(myFirstPredicateBuilder);
			DbColumn[] toColumn = toJoinColumns(thePredicateBuilder);
			addJoin(fromTable, toTable, fromColumn, toColumn, theJoinType);
		}
	}

	@Nonnull
	public DbColumn[] toJoinColumns(BaseJoiningPredicateBuilder theBuilder) {
		DbColumn partitionIdColumn = theBuilder.getPartitionIdColumn();
		DbColumn resourceIdColumn = theBuilder.getResourceIdColumn();
		return toJoinColumns(partitionIdColumn, resourceIdColumn);
	}

	/**
	 * Remove or keep partition_id columns depending on settings.
	 */
	@Nonnull
	public DbColumn[] toJoinColumns(DbColumn partitionIdColumn, DbColumn resourceIdColumn) {
		if (isIncludePartitionIdInJoins()) {
			return new DbColumn[] {partitionIdColumn, resourceIdColumn};
		} else {
			return new DbColumn[] {resourceIdColumn};
		}
	}

	/**
	 * Build a join {@link Condition} from two equal-length column arrays (as returned by {@link #toJoinColumns}).
	 */
	public static Condition toJoinCondition(DbColumn[] theFromColumns, DbColumn[] theToColumns) {
		assert theFromColumns.length == theToColumns.length;
		if (theFromColumns.length == 1) {
			return BinaryCondition.equalTo(theFromColumns[0], theToColumns[0]);
		}
		Condition[] conditions = new Condition[theFromColumns.length];
		for (int i = 0; i < theFromColumns.length; i++) {
			conditions[i] = BinaryCondition.equalTo(theFromColumns[i], theToColumns[i]);
		}
		return ComboCondition.and(conditions);
	}

	public boolean isIncludePartitionIdInJoins() {
		return mySelectPartitionId && myPartitionSettings.isDatabasePartitionMode();
	}

	/**
	 * Should a chained search reach each reference target through an uncorrelated subquery instead of
	 * a join?
	 * <p>
	 * This only applies when contained resource indexing is enabled. A chained search such as
	 * {@code ServiceRequest?subject:Patient.identifier=sys|MRN} must then match the identifier indexed
	 * on the ServiceRequest itself (a contained Patient) or on a referenced Patient. In database
	 * partition mode, the two cases are combined with an {@code OR}, each matching the outer query on
	 * {@code PARTITION_ID} and {@code RES_ID}.
	 * <p>
	 * Other databases match each case with an {@code EXISTS} correlated to the outer query, and reach
	 * the referenced Patient with a join:
	 * <pre>
	 * EXISTS (SELECT ... FROM HFJ_RES_LINK s0
	 *   INNER JOIN HFJ_SPIDX_TOKEN s1
	 *     ON s0.TARGET_RES_PARTITION_ID = s1.PARTITION_ID AND s0.TARGET_RESOURCE_ID = s1.RES_ID
	 *   WHERE ... AND s0.PARTITION_ID = t0.PARTITION_ID AND s0.SRC_RESOURCE_ID = t0.RES_ID)
	 * </pre>
	 * Citus distributes every table on {@code PARTITION_ID}. The join above uses
	 * {@code TARGET_RES_PARTITION_ID} instead, and the target row may sit on another worker. Citus can
	 * repartition such a join in a top-level query, but not inside a correlated subquery, and fails with
	 * "complex joins are only supported when all distributed tables are co-located and joined on their
	 * distribution columns". Enabling {@code citus.enable_repartition_joins} does not help.
	 * <p>
	 * With uncorrelated subqueries, the referenced-Patient case becomes:
	 * <pre>
	 * (t0.PARTITION_ID, t0.RES_ID) IN (SELECT s0.PARTITION_ID, s0.SRC_RESOURCE_ID FROM HFJ_RES_LINK s0
	 *   WHERE ... AND (s0.TARGET_RES_PARTITION_ID, s0.TARGET_RESOURCE_ID) IN
	 *     (SELECT s1.PARTITION_ID, s1.RES_ID FROM HFJ_SPIDX_TOKEN s1 WHERE s1.HASH_SYS_AND_VALUE = ?))
	 * </pre>
	 * The contained case uses the same outer tuple {@code IN}. No subquery depends on the outer row.
	 * Citus runs each subquery once on its own and then uses its rows in the enclosing query, which
	 * works with or without repartition joins. A correlated {@code EXISTS} around the link subquery
	 * would instead make each worker re-scan the target rows for every row of {@code t0}. A longer chain
	 * nests one subquery per link.
	 * <p>
	 * Only Postgres dialects use this form, in database partition mode only:
	 * <ul>
	 * <li>MSSQL rejects tuple {@code IN} syntax.</li>
	 * <li>Without database partition mode, the two cases are combined with a {@code UNION ALL} on
	 * {@code RES_ID} and no correlated subquery is generated.</li>
	 * <li>Other databases keep the join and their existing query plans.</li>
	 * </ul>
	 */
	public boolean isUseSubqueriesForChainedReferenceTargets() {
		return isPostgres() && isIncludePartitionIdInJoins();
	}

	/**
	 * Does a {@code :not} on the target of a reference, such as {@code Observation?encounter.class:not=AMB},
	 * use an uncorrelated tuple {@code NOT IN}? See {@link TuplePredicateBuilder#toNotInSubquery}.
	 * <p>
	 * In database partition mode, every database that supports tuple {@code IN} syntax does. The others, such as MSSQL
	 * and Derby, keep a correlated {@code NOT EXISTS}.
	 */
	public boolean isUseUncorrelatedNotInForReferenceTargets() {
		return isIncludePartitionIdInJoins() && myDialect.supportsRowValueConstructorSyntaxInInSubQuery();
	}

	private boolean isPostgres() {
		return myDialect instanceof PostgreSQLDialect;
	}

	/**
	 * MariaDB is included: its Hibernate dialect extends {@link MySQLDialect}.
	 */
	private boolean isMySql() {
		return myDialect instanceof MySQLDialect;
	}

	private boolean isMsSql() {
		return myDialect instanceof SQLServerDialect;
	}

	/**
	 * Can an {@code ORDER BY} use {@code NULLS FIRST} and {@code NULLS LAST}? MariaDB, MySQL and MSSQL
	 * reject that syntax.
	 */
	private boolean supportsNullsFirstSyntax() {
		return !isMySql() && !isMsSql();
	}

	public void addJoin(DbTable theFromTable, DbTable theToTable, DbColumn[] theFromColumn, DbColumn[] theToColumn) {
		addJoin(theFromTable, theToTable, theFromColumn, theToColumn, SelectQuery.JoinType.INNER);
	}

	public void addJoin(
			DbTable theFromTable,
			DbTable theToTable,
			DbColumn[] theFromColumn,
			DbColumn[] theToColumn,
			SelectQuery.JoinType theJoinType) {
		assert theFromColumn.length == theToColumn.length;
		Join join = new DbJoin(mySpec, theFromTable, theToTable, theFromColumn, theToColumn);
		mySelect.addJoins(theJoinType, join);
	}

	public boolean isSelectPartitionId() {
		return mySelectPartitionId;
	}

	/**
	 * Generate and return the SQL generated by this builder
	 */
	public GeneratedSql generate(@Nullable Integer theOffset, @Nullable Integer theMaxResultsToFetch) {
		getOrCreateFirstPredicateBuilder();

		mySelect.validate();
		String sql = mySelect.toString();

		List<Object> bindVariables = new ArrayList<>();
		while (true) {

			int idx = sql.indexOf(myBindVariableSubstitutionBase);
			if (idx == -1) {
				break;
			}

			int endIdx = sql.indexOf("'", idx + myBindVariableSubstitutionBase.length());
			String substitutionIndexString = sql.substring(idx + myBindVariableSubstitutionBase.length(), endIdx);
			int substitutionIndex = Integer.parseInt(substitutionIndexString);
			bindVariables.add(myBindVariableValues.get(substitutionIndex));

			sql = sql.substring(0, idx - 1) + "?" + sql.substring(endIdx + 1);
		}

		Integer maxResultsToFetch = theMaxResultsToFetch;
		Integer offset = theOffset;
		if (offset != null && offset == 0) {
			offset = null;
		}
		if (maxResultsToFetch != null || offset != null) {

			maxResultsToFetch = defaultIfNull(maxResultsToFetch, 10000);
			String selectedResourceIdColumn = mySelectedResourceIdColumn.getColumnNameSQL();

			sql = applyLimitToSql(myDialect, offset, maxResultsToFetch, sql, selectedResourceIdColumn, bindVariables);
		}

		return new GeneratedSql(myMatchNothing, sql, bindVariables);
	}

	/**
	 * This method applies the theDialect limiter (select first NNN offset MMM etc etc..) to
	 * a SQL string. It enhances the built-in Hibernate dialect version with some additional
	 * enhancements.
	 */
	public static String applyLimitToSql(
			Dialect theDialect,
			Integer theOffset,
			Integer theMaxResultsToFetch,
			String theInputSql,
			@Nullable String theSelectedColumnOrNull,
			List<Object> theBindVariables) {
		AbstractLimitHandler limitHandler = (AbstractLimitHandler) theDialect.getLimitHandler();
		Limit selection = new Limit();
		selection.setFirstRow(theOffset);
		selection.setMaxRows(theMaxResultsToFetch);
		QueryOptions queryOptions = new QueryOptionsImpl();
		theInputSql = limitHandler.processSql(theInputSql, selection, queryOptions);

		int startOfQueryParameterIndex = 0;

		boolean isSqlServer = (theDialect instanceof SQLServerDialect);
		if (isSqlServer) {

			/*
			 * SQL server requires an ORDER BY clause to be present in the SQL if there is
			 * an OFFSET/FETCH FIRST clause, so if there isn't already an ORDER BY clause,
			 * the theDialect will automatically add an order by with a pseudo-column name. This
			 * happens in SQLServer2012LimitHandler.
			 *
			 * But, SQL Server also pukes if you include an ORDER BY on a column that you
			 * aren't also SELECTing, if the select statement contains a UNION, INTERSECT or EXCEPT operator.
			 * Who knows why SQL Server is so picky.. but anyhow, this causes an issue, so we manually replace
			 * the pseudo-column with an actual selected column.
			 */
			if (theInputSql.contains("order by @@version")) {
				if (theSelectedColumnOrNull != null) {
					theInputSql = theInputSql.replace("order by @@version", "order by " + theSelectedColumnOrNull);
				} else {
					// not certain if this case can happen, but ordering by the ordinal first column should always
					// be syntactically valid and seems like a better option than ordering by a static value
					// regardless
					theInputSql = theInputSql.replace("order by @@version", "order by 1");
				}
			}

			// The SQLServerDialect has a bunch of one-off processing to deal with rules on when
			// a limit can be used, so we can't rely on the flags that the limithandler exposes since
			// the exact structure of the query depends on the parameters
			if (theInputSql.contains("top(?)")) {
				theBindVariables.add(0, theMaxResultsToFetch);
			}
			if (theInputSql.contains("offset 0 rows fetch first ? rows only")) {
				theBindVariables.add(theMaxResultsToFetch);
			}
			if (theInputSql.contains("offset ? rows fetch next ? rows only")) {
				theBindVariables.add(theOffset);
				theBindVariables.add(theMaxResultsToFetch);
			}
			if (theOffset != null && theInputSql.contains("rownumber_")) {
				theBindVariables.add(theOffset + 1);
				theBindVariables.add(theOffset + theMaxResultsToFetch + 1);
			}

		} else if (limitHandler.supportsVariableLimit()) {

			boolean bindLimitParametersFirst = limitHandler.bindLimitParametersFirst();
			if (limitHandler.useMaxForLimit() && theOffset != null) {
				theMaxResultsToFetch = theMaxResultsToFetch + theOffset;
			}

			if (limitHandler.bindLimitParametersInReverseOrder()) {
				startOfQueryParameterIndex = bindCountParameter(
						theBindVariables,
						theMaxResultsToFetch,
						limitHandler,
						startOfQueryParameterIndex,
						bindLimitParametersFirst);
				bindOffsetParameter(
						theBindVariables,
						theOffset,
						limitHandler,
						startOfQueryParameterIndex,
						bindLimitParametersFirst);
			} else {
				startOfQueryParameterIndex = bindOffsetParameter(
						theBindVariables,
						theOffset,
						limitHandler,
						startOfQueryParameterIndex,
						bindLimitParametersFirst);
				bindCountParameter(
						theBindVariables,
						theMaxResultsToFetch,
						limitHandler,
						startOfQueryParameterIndex,
						bindLimitParametersFirst);
			}
		}
		return theInputSql;
	}

	private static int bindCountParameter(
			List<Object> bindVariables,
			Integer maxResultsToFetch,
			AbstractLimitHandler limitHandler,
			int startOfQueryParameterIndex,
			boolean bindLimitParametersFirst) {
		if (limitHandler.supportsLimit()) {
			if (bindLimitParametersFirst) {
				bindVariables.add(startOfQueryParameterIndex++, maxResultsToFetch);
			} else {
				bindVariables.add(maxResultsToFetch);
			}
		}
		return startOfQueryParameterIndex;
	}

	public static int bindOffsetParameter(
			List<Object> theBindVariables,
			@Nullable Integer theOffset,
			AbstractLimitHandler theLimitHandler,
			int theStartOfQueryParameterIndex,
			boolean theBindLimitParametersFirst) {
		if (theLimitHandler.supportsLimitOffset() && theOffset != null) {
			if (theBindLimitParametersFirst) {
				theBindVariables.add(theStartOfQueryParameterIndex++, theOffset);
			} else {
				theBindVariables.add(theOffset);
			}
		}
		return theStartOfQueryParameterIndex;
	}

	/**
	 * If at least one predicate builder already exists, return the last one added to the chain. If none has been selected, create a builder on HFJ_RESOURCE, add it and return it.
	 */
	public BaseJoiningPredicateBuilder getOrCreateFirstPredicateBuilder() {
		return getOrCreateFirstPredicateBuilder(true, null);
	}

	/**
	 * Create a base joining predicate builder that optionally includes resource type and deleted predicates
	 * If at least one predicate builder already exists, return the last one added to the chain. If none has been selected, create a builder on HFJ_RESOURCE, add it and return it.
	 *
	 * @param theIncludeResourceTypeAndOrDeletedPredicate whether or not to include a resource type predicate, along with an optional deleted predicate based on the next parameter
	 * @param theIncludeDeletedFlag Four possible values:
	 *                       - null: only include non-deleted resources
	 *                       - NEVER: only include non-deleted resources
	 *                       - EXCLUSIVE: only include deleted resources
	 *                       - BOTH: include deleted AND non-deleted resources
	 *
	 * @return the base joining predicate builder
	 */
	public BaseJoiningPredicateBuilder getOrCreateFirstPredicateBuilder(
			boolean theIncludeResourceTypeAndOrDeletedPredicate, SearchIncludeDeletedEnum theIncludeDeletedFlag) {
		if (myFirstPredicateBuilder == null) {
			getOrCreateResourceTablePredicateBuilder(
					theIncludeResourceTypeAndOrDeletedPredicate, theIncludeDeletedFlag);
		} else if (myFirstPredicateBuilder instanceof ResourceTablePredicateBuilder resourceTablePredicateBuilder) {
			// We already have myFirstPredicateBuilder - ensure it has the same include deleted flag
			if (resourceTablePredicateBuilder.getSearchIncludeDeleted() != null && theIncludeDeletedFlag != null) {
				assert resourceTablePredicateBuilder.getSearchIncludeDeleted().equals(theIncludeDeletedFlag);
			}
		}
		return myFirstPredicateBuilder;
	}

	public ResourceTablePredicateBuilder getOrCreateResourceTablePredicateBuilder() {
		return getOrCreateResourceTablePredicateBuilder(true, null);
	}

	/**
	 * Create a resource table predicate builder that optionally includes resource type and deleted predicates.
	 * If the query root is already HFJ_RESOURCE, that root is reused instead of joining HFJ_RESOURCE to itself.
	 *
	 * @param theIncludeResourceTypeAndOrDeletedPredicate whether or not to include a resource type predicate, along with an optional deleted predicate based on the next parameter
	 * @param theIncludeDeletedFlag Four possible values:
	 *                       - null: only include non-deleted resources
	 *                       - NEVER: only include non-deleted resources
	 *                       - EXCLUSIVE: only include deleted resources
	 *                       - BOTH: include deleted AND non-deleted resources
	 *
	 * @return the resource table predicate builder
	 */
	public ResourceTablePredicateBuilder getOrCreateResourceTablePredicateBuilder(
			boolean theIncludeResourceTypeAndOrDeletedPredicate,
			@Nullable SearchIncludeDeletedEnum theIncludeDeletedFlag) {
		if (myResourceTableRoot == null) {
			ResourceTablePredicateBuilder resourceTable;
			if (myFirstPredicateBuilder instanceof ResourceTablePredicateBuilder existingRoot) {
				// A self-join on the primary key would match the same row, but predicates on the joined
				// alias can't be used to seek indexes on the root alias (e.g. a RES_UPDATED range when
				// sorting by _lastUpdated)
				resourceTable = existingRoot;
			} else {
				resourceTable = mySqlBuilderFactory.resourceTable(this, theIncludeDeletedFlag);
				addTable(resourceTable, null);
			}

			if (theIncludeResourceTypeAndOrDeletedPredicate) {
				addResourceTypeAndOrDeletedPredicate(theIncludeDeletedFlag, resourceTable);
			}

			myResourceTableRoot = resourceTable;
		}
		return myResourceTableRoot;
	}

	private void addResourceTypeAndOrDeletedPredicate(
			SearchIncludeDeletedEnum theDeletedFlag, ResourceTablePredicateBuilder theResourceTable) {
		if (theDeletedFlag == null) {
			addPredicate(theResourceTable.createResourceTypeAndNonDeletedPredicates());
		} else {
			switch (theDeletedFlag) {
				case EXCLUSIVE:
					addPredicate(theResourceTable.createResourceTypeAndDeletedPredicates());
					break;
				case NEVER:
					addPredicate(theResourceTable.createResourceTypeAndNonDeletedPredicates());
					break;
				case BOTH:
					Condition typePredicate = theResourceTable.createResourceTypePredicate();
					if (typePredicate != null) {
						addPredicate(typePredicate);
					}
					break;
			}
		}
	}

	/**
	 * The SQL Builder library has one annoying limitation, which is that it does not use/understand bind variables
	 * for its generated SQL. So we work around this by replacing our contents with a string in the SQL consisting
	 * of <code>[random UUID]-[value index]</code> and then
	 */
	public String generatePlaceholder(Object theValue) {
		String placeholder = myBindVariableSubstitutionBase + myBindVariableValues.size();
		myBindVariableValues.add(theValue);
		return placeholder;
	}

	public List<String> generatePlaceholders(Collection<?> theValues) {
		return theValues.stream().map(this::generatePlaceholder).collect(Collectors.toList());
	}

	/**
	 * Creates a predicate constraining the given column to the given list of resource IDs.
	 * <p>
	 * Lists holding more than {@link StorageSettings#getBindIdListAsJsonAboveSize()} IDs are bound as a
	 * single JSON array string which the database unpacks with its own JSON function, instead of one bind
	 * variable per ID. Useful for large ID lists (eg. the Search Narrowing Interceptor adds one ID per
	 * authorized compartment - and there could be tens of thousands). It applies to PostgreSQL, Oracle and SQL Server only; every other
	 * database, and every list at or under the threshold, keeps rendering
	 * <code>IN (?,?,...)</code>.
	 * </p>
	 *
	 * @param theColumn  the column to constrain
	 * @param theIds     the resource IDs
	 * @param theInverse <code>true</code> to negate the predicate
	 */
	@Nonnull
	public Condition createPredicateIdsInList(
			@Nonnull DbColumn theColumn, @Nonnull List<Long> theIds, boolean theInverse) {
		String jsonIdListSubselect = createJsonIdListSubselectQueryOrNull(theIds);
		if (jsonIdListSubselect == null) {
			return QueryParameterUtils.toEqualToOrInPredicate(theColumn, generatePlaceholders(theIds), theInverse);
		}

		Condition condition = new BinaryCondition(SQL_IN_OPERATOR, theColumn, new CustomSql(jsonIdListSubselect));

		return theInverse ? new NotCondition(condition) : condition;
	}

	/**
	 * Returns the subselect which unpacks the given IDs from a single JSON array bind variable, or
	 * null when {@link #getIdListJsonSubselectTemplateOrNull(List)} returns null.
	 */
	@Nullable
	private String createJsonIdListSubselectQueryOrNull(List<Long> theIds) {
		String template = getIdListJsonSubselectTemplateOrNull(theIds);
		if (template == null) {
			return null;
		}

		String json = toJsonArray(theIds);
		Object bindValue = ((IHapiFhirDialect) myDialect).bindsIdListJsonAsClob()
				? new TypedParameterValue<>(StandardBasicTypes.MATERIALIZED_CLOB, json)
				: json;
		return "(" + String.format(template, quotedPlaceholder(bindValue)) + ")";
	}

	/**
	 * Returns the dialect's JSON subselect template, or null if:
	 * - the number of IDs is at or below the configured threshold, or the threshold is
	 *   {@link StorageSettings#BIND_ID_LIST_AS_JSON_DISABLED}
	 * - the database type has no JSON unpacking function
	 */
	@Nullable
	private String getIdListJsonSubselectTemplateOrNull(List<Long> theIds) {
		int threshold = myStorageSettings.getBindIdListAsJsonAboveSize();
		if (threshold == StorageSettings.BIND_ID_LIST_AS_JSON_DISABLED || theIds.size() <= threshold) {
			return null;
		}

		if (!(myDialect instanceof IHapiFhirDialect hapiFhirDialect) || !myDialectProvider.isJsonUnpackingSupported()) {
			return null;
		}

		return hapiFhirDialect.getIdListJsonSubselectTemplate();
	}

	/**
	 * Returns a bind variable placeholder for the given value, wrapped in the single quotes
	 * {@link #generate(Integer, Integer)} expects around a placeholder it is to replace with a
	 * <code>?</code>. Custom SQL fragments have to add those quotes themselves, since the SQL builder
	 * library only adds them to values it renders itself.
	 */
	@Nonnull
	private String quotedPlaceholder(Object theValue) {
		return "'" + generatePlaceholder(theValue) + "'";
	}

	/**
	 * Renders the given IDs as a JSON array with no whitespace.
	 */
	@Nonnull
	private static String toJsonArray(List<Long> theIds) {
		return theIds.stream().map(String::valueOf).collect(Collectors.joining(",", "[", "]"));
	}

	public int countBindVariables() {
		return myBindVariableValues.size();
	}

	public void setMatchNothing() {
		myMatchNothing = true;
	}

	public DbTable addTable(String theTableName) {
		return mySchema.addTable(theTableName);
	}

	public PartitionSettings getPartitionSettings() {
		return myPartitionSettings;
	}

	public RequestPartitionId getRequestPartitionId() {
		return myRequestPartitionId;
	}

	public String getResourceType() {
		return myResourceType;
	}

	public StorageSettings getStorageSettings() {
		return myStorageSettings;
	}

	public void addPredicate(@Nonnull Condition theCondition) {
		assert theCondition != null;
		mySelect.addCondition(theCondition);
		myHaveAtLeastOnePredicate = true;
	}

	public ComboCondition addPredicateLastUpdated(DateRangeParam theDateRange) {
		ResourceTablePredicateBuilder resourceTableRoot = getOrCreateResourceTablePredicateBuilder(false, null);
		return addPredicateLastUpdated(theDateRange, resourceTableRoot);
	}

	public ComboCondition addPredicateLastUpdated(
			DateRangeParam theDateRange, ResourceTablePredicateBuilder theResourceTablePredicateBuilder) {
		List<Condition> conditions = new ArrayList<>(2);
		BinaryCondition condition;

		if (isNotEqualsComparator(theDateRange)) {
			condition = createConditionForValueWithComparator(
					LESSTHAN,
					theResourceTablePredicateBuilder.getLastUpdatedColumn(),
					theDateRange.getLowerBoundAsInstant());
			conditions.add(condition);
			condition = createConditionForValueWithComparator(
					GREATERTHAN,
					theResourceTablePredicateBuilder.getLastUpdatedColumn(),
					theDateRange.getUpperBoundAsInstant());
			conditions.add(condition);
			return ComboCondition.or(conditions.toArray(new Condition[0]));
		}

		if (theDateRange.getLowerBoundAsInstant() != null) {
			condition = createConditionForValueWithComparator(
					GREATERTHAN_OR_EQUALS,
					theResourceTablePredicateBuilder.getLastUpdatedColumn(),
					theDateRange.getLowerBoundAsInstant());
			conditions.add(condition);
		}

		if (theDateRange.getUpperBoundAsInstant() != null) {
			condition = createConditionForValueWithComparator(
					LESSTHAN_OR_EQUALS,
					theResourceTablePredicateBuilder.getLastUpdatedColumn(),
					theDateRange.getUpperBoundAsInstant());
			conditions.add(condition);
		}

		return ComboCondition.and(conditions.toArray(new Condition[0]));
	}

	/**
	 * Creates the predicate for a <code>_lastUpdated</code> expression made of AND groups of OR alternatives, where
	 * each alternative has already been converted to a range. The predicate is not added to the query.
	 *
	 * @return The predicate, or <code>null</code> if there are no alternatives
	 */
	@Nullable
	public Condition createPredicateLastUpdated(
			List<List<DateRangeParam>> theAndOrRanges, ResourceTablePredicateBuilder theResourceTablePredicateBuilder) {
		List<Condition> andPredicates = new ArrayList<>(theAndOrRanges.size());
		for (List<DateRangeParam> nextOrList : theAndOrRanges) {
			List<Condition> orPredicates = new ArrayList<>(nextOrList.size());
			for (DateRangeParam nextRange : nextOrList) {
				orPredicates.add(addPredicateLastUpdated(nextRange, theResourceTablePredicateBuilder));
			}
			andPredicates.add(QueryParameterUtils.toOrPredicate(orPredicates));
		}
		return QueryParameterUtils.toAndPredicate(andPredicates);
	}

	private boolean isNotEqualsComparator(DateRangeParam theDateRange) {
		if (theDateRange != null) {
			DateParam lb = theDateRange.getLowerBound();
			DateParam ub = theDateRange.getUpperBound();

			return lb != null && ub != null && NOT_EQUAL.equals(lb.getPrefix()) && NOT_EQUAL.equals(ub.getPrefix());
		}
		return false;
	}

	public void addResourceIdsPredicate(List<JpaPid> thePidList) {
		List<Long> pidList = thePidList.stream().map(JpaPid::getId).collect(Collectors.toList());

		DbColumn resourceIdColumn = getOrCreateFirstPredicateBuilder().getResourceIdColumn();
		InCondition predicate = new InCondition(resourceIdColumn, generatePlaceholders(pidList));
		addPredicate(predicate);
	}

	public void excludeResourceIdsPredicate(Set<JpaPid> theExistingPidSetToExclude) {

		// Do  nothing if it's empty
		if (theExistingPidSetToExclude == null || theExistingPidSetToExclude.isEmpty()) return;

		List<Long> excludePids = JpaPid.toLongList(theExistingPidSetToExclude);

		ourLog.trace("excludePids = {}", excludePids);

		DbColumn resourceIdColumn = getOrCreateFirstPredicateBuilder().getResourceIdColumn();
		InCondition predicate = new InCondition(resourceIdColumn, generatePlaceholders(excludePids));
		predicate.setNegate(true);
		addPredicate(predicate);
	}

	public void excludeResourceTypesPredicate(Collection<String> theResourceTypes) {
		DbColumn resourceTypeCol = getOrCreateResourceTablePredicateBuilder().getResourceTypeColumn();
		Condition c = new NotCondition(new InCondition(resourceTypeCol, generatePlaceholders(theResourceTypes)));
		addPredicate(c);
	}

	public BinaryCondition createConditionForValueWithComparator(
			ParamPrefixEnum theComparator, DbColumn theColumn, Object theValue) {
		switch (theComparator) {
			case LESSTHAN:
				return BinaryCondition.lessThan(theColumn, generatePlaceholder(theValue));
			case LESSTHAN_OR_EQUALS:
				return BinaryCondition.lessThanOrEq(theColumn, generatePlaceholder(theValue));
			case GREATERTHAN:
				return BinaryCondition.greaterThan(theColumn, generatePlaceholder(theValue));
			case GREATERTHAN_OR_EQUALS:
				return BinaryCondition.greaterThanOrEq(theColumn, generatePlaceholder(theValue));
			case NOT_EQUAL:
				return BinaryCondition.notEqualTo(theColumn, generatePlaceholder(theValue));
			case EQUAL:
				// NB: fhir searches are always range searches;
				// which is why we do not use "EQUAL"
			case STARTS_AFTER:
			case APPROXIMATE:
			case ENDS_BEFORE:
			default:
				throw new IllegalArgumentException(Msg.code(1263));
		}
	}

	public SearchQueryBuilder newChildSqlBuilder(boolean theSelectPartitionId) {
		return new SearchQueryBuilder(
				myFhirContext,
				myStorageSettings,
				myPartitionSettings,
				myRequestPartitionId,
				myResourceType,
				mySqlBuilderFactory,
				myBindVariableSubstitutionBase,
				myDialect,
				myDialectProvider,
				false,
				myBindVariableValues,
				theSelectPartitionId,
				false,
				new DbSpec(theSelectPartitionId ? CHILD_ALIAS_PREFIX : DEFAULT_ALIAS_PREFIX));
	}

	/**
	 * Creates a child builder for a subquery nested inside this builder's query. Its table aliases continue this
	 * builder's sequence (s0, then s1, ...) instead of restarting, so the nested subquery never reuses an alias of
	 * the query enclosing it.
	 */
	public SearchQueryBuilder newNestedChildSqlBuilder() {
		return new SearchQueryBuilder(
				myFhirContext,
				myStorageSettings,
				myPartitionSettings,
				myRequestPartitionId,
				myResourceType,
				mySqlBuilderFactory,
				myBindVariableSubstitutionBase,
				myDialect,
				myDialectProvider,
				false,
				myBindVariableValues,
				true,
				false,
				new SharedAliasDbSpec(mySpec));
	}

	/**
	 * A {@link DbSpec} that takes its table aliases from another spec's sequence.
	 */
	private static class SharedAliasDbSpec extends DbSpec {
		private final DbSpec myAliasSource;

		SharedAliasDbSpec(DbSpec theAliasSource) {
			myAliasSource = theAliasSource;
		}

		@Override
		public String getNextAlias() {
			return myAliasSource.getNextAlias();
		}
	}

	public SelectQuery getSelect() {
		return mySelect;
	}

	public boolean haveAtLeastOnePredicate() {
		return myHaveAtLeastOnePredicate;
	}

	public void addSortCoordsNear(
			CoordsPredicateBuilder theCoordsBuilder,
			double theLatitudeValue,
			double theLongitudeValue,
			boolean theAscending) {
		String latitudePlaceholder = generatePlaceholder(theLatitudeValue);
		String longitudePlaceholder = generatePlaceholder(theLongitudeValue);
		ComboExpression latitudeDiff = new ComboExpression(
				ComboExpression.Op.SUBTRACT, theCoordsBuilder.getColumnLatitude(), latitudePlaceholder);
		ComboExpression longitudeDiff = new ComboExpression(
				ComboExpression.Op.SUBTRACT, theCoordsBuilder.getColumnLongitude(), longitudePlaceholder);

		ComboExpression squaredLatitudeDiff =
				new ComboExpression(ComboExpression.Op.MULTIPLY, latitudeDiff, latitudeDiff);
		ComboExpression squaredLongitudeDiff =
				new ComboExpression(ComboExpression.Op.MULTIPLY, longitudeDiff, longitudeDiff);
		FunctionCall euclideanDistance = new FunctionCall("SQRT")
				.addCustomParams(
						new ComboExpression(ComboExpression.Op.ADD, squaredLatitudeDiff, squaredLongitudeDiff));

		Object distanceExpression = euclideanDistance;
		if (mySelect.toString().contains("GROUP BY")) {
			// GROUP BY requires the distance expression to be aggregated.
			// MIN(...) is semantically neutral here because each resource has only one distance.
			FunctionCall aggregateDistance = FunctionCall.min();
			aggregateDistance.addCustomParams(euclideanDistance);
			distanceExpression = aggregateDistance;
		}

		String columnName = "EUC_DIST" + (myNextNearnessColumnId++);
		mySelect.addAliasedColumn(distanceExpression, columnName);
		String ordering = theAscending ? "" : " DESC";
		mySelect.addCustomOrderings(columnName + ordering);
	}

	public void addSortString(DbColumn theColumnValueNormalized, boolean theAscending) {
		addSortString(theColumnValueNormalized, theAscending, false);
	}

	public void addSortString(DbColumn theColumnValueNormalized, boolean theAscending, boolean theUseAggregate) {
		OrderObject.NullOrder nullOrder = OrderObject.NullOrder.LAST;
		addSortString(theColumnValueNormalized, theAscending, nullOrder, theUseAggregate);
	}

	public void addSortNumeric(DbColumn theColumnValueNormalized, boolean theAscending) {
		addSortNumeric(theColumnValueNormalized, theAscending, false);
	}

	public void addSortNumeric(DbColumn theColumnValueNormalized, boolean theAscending, boolean theUseAggregate) {
		OrderObject.NullOrder nullOrder = OrderObject.NullOrder.LAST;
		addSortNumeric(theColumnValueNormalized, theAscending, nullOrder, theUseAggregate);
	}

	public void addSortDate(DbColumn theColumnValueNormalized, boolean theAscending) {
		addSortDate(theColumnValueNormalized, theAscending, false);
	}

	public void addSortDate(DbColumn theColumnValueNormalized, boolean theAscending, boolean theUseAggregate) {
		OrderObject.NullOrder nullOrder = OrderObject.NullOrder.LAST;
		addSortDate(theColumnValueNormalized, theAscending, nullOrder, theUseAggregate);
	}

	public void addSortString(
			DbColumn theTheColumnValueNormalized,
			boolean theTheAscending,
			OrderObject.NullOrder theNullOrder,
			boolean theUseAggregate) {
		if (!supportsNullsFirstSyntax()) {
			String direction = theTheAscending ? " ASC" : " DESC";
			String sortColumnName =
					theTheColumnValueNormalized.getTable().getAlias() + "." + theTheColumnValueNormalized.getName();
			final StringBuilder sortColumnNameBuilder = new StringBuilder();
			// The following block has been commented out for performance.
			// Uncomment if NullOrder is needed for MariaDB, MySQL or MSSQL
			/*
			// Null values are always treated as less than non-null values.
			if ((theTheAscending && theNullOrder == OrderObject.NullOrder.LAST)
				|| (!theTheAscending && theNullOrder == OrderObject.NullOrder.FIRST)) {
				// In this case, precede the "order by" column with a case statement that returns
				// 1 for null and 0 non-null so that nulls will be sorted as greater than non-nulls.
				sortColumnNameBuilder.append( "CASE WHEN " ).append( sortColumnName ).append( " IS NULL THEN 1 ELSE 0 END" ).append(direction).append(", ");
			}
			*/
			sortColumnName = formatColumnNameForAggregate(theTheAscending, theUseAggregate, sortColumnName);
			sortColumnNameBuilder.append(sortColumnName).append(direction);
			mySelect.addCustomOrderings(sortColumnNameBuilder.toString());
		} else {
			addSort(theTheColumnValueNormalized, theTheAscending, theNullOrder, theUseAggregate);
		}
	}

	private static String formatColumnNameForAggregate(
			boolean theTheAscending, boolean theUseAggregate, String sortColumnName) {
		if (theUseAggregate) {
			String aggregateFunction;
			if (theTheAscending) {
				aggregateFunction = "MIN";
			} else {
				aggregateFunction = "MAX";
			}
			sortColumnName = aggregateFunction + "(" + sortColumnName + ")";
		}
		return sortColumnName;
	}

	public void addSortNumeric(
			DbColumn theTheColumnValueNormalized,
			boolean theAscending,
			OrderObject.NullOrder theNullOrder,
			boolean theUseAggregate) {
		if (!supportsNullsFirstSyntax()) {
			// Null values are always treated as less than non-null values.
			// As such special handling is required here.
			String direction;
			String sortColumnName =
					theTheColumnValueNormalized.getTable().getAlias() + "." + theTheColumnValueNormalized.getName();
			if ((theAscending && theNullOrder == OrderObject.NullOrder.LAST)
					|| (!theAscending && theNullOrder == OrderObject.NullOrder.FIRST)) {
				// Negating the numeric column value and reversing the sort order will ensure that the rows appear
				// in the correct order with nulls appearing first or last as needed.
				direction = theAscending ? " DESC" : " ASC";
				sortColumnName = "-" + sortColumnName;
			} else {
				direction = theAscending ? " ASC" : " DESC";
			}
			sortColumnName = formatColumnNameForAggregate(theAscending, theUseAggregate, sortColumnName);
			mySelect.addCustomOrderings(sortColumnName + direction);
		} else {
			addSort(theTheColumnValueNormalized, theAscending, theNullOrder, theUseAggregate);
		}
	}

	public void addSortDate(
			DbColumn theTheColumnValueNormalized,
			boolean theTheAscending,
			OrderObject.NullOrder theNullOrder,
			boolean theUseAggregate) {
		if (!supportsNullsFirstSyntax()) {
			String direction = theTheAscending ? " ASC" : " DESC";
			String sortColumnName =
					theTheColumnValueNormalized.getTable().getAlias() + "." + theTheColumnValueNormalized.getName();
			final StringBuilder sortColumnNameBuilder = new StringBuilder();
			// The following block has been commented out for performance.
			// Uncomment if NullOrder is needed for MariaDB, MySQL or MSSQL
			/*
			// Null values are always treated as less than non-null values.
			if ((theTheAscending && theNullOrder == OrderObject.NullOrder.LAST)
				|| (!theTheAscending && theNullOrder == OrderObject.NullOrder.FIRST)) {
				// In this case, precede the "order by" column with a case statement that returns
				// 1 for null and 0 non-null so that nulls will be sorted as greater than non-nulls.
				sortColumnNameBuilder.append( "CASE WHEN " ).append( sortColumnName ).append( " IS NULL THEN 1 ELSE 0 END" ).append(direction).append(", ");
			}
			*/
			sortColumnName = formatColumnNameForAggregate(theTheAscending, theUseAggregate, sortColumnName);
			sortColumnNameBuilder.append(sortColumnName).append(direction);
			mySelect.addCustomOrderings(sortColumnNameBuilder.toString());
		} else {
			addSort(theTheColumnValueNormalized, theTheAscending, theNullOrder, theUseAggregate);
		}
	}

	private void addSort(
			DbColumn theTheColumnValueNormalized,
			boolean theTheAscending,
			OrderObject.NullOrder theNullOrder,
			boolean theUseAggregate) {
		OrderObject.Dir direction = theTheAscending ? OrderObject.Dir.ASCENDING : OrderObject.Dir.DESCENDING;
		Object columnToOrder = theTheColumnValueNormalized;
		if (theUseAggregate) {
			if (theTheAscending) {
				columnToOrder = FunctionCall.min().addColumnParams(theTheColumnValueNormalized);
			} else {
				columnToOrder = FunctionCall.max().addColumnParams(theTheColumnValueNormalized);
			}
		}
		OrderObject orderObject = new OrderObject(direction, columnToOrder);
		orderObject.setNullOrder(theNullOrder);
		mySelect.addCustomOrderings(orderObject);
	}

	/**
	 * If set to true (default is false), force the generated SQL to start
	 * with the {@link ca.uhn.fhir.jpa.model.entity.ResourceTable HFJ_RESOURCE}
	 * table at the root of the query.
	 * <p>
	 * This seems to perform better if there are multiple joins on the
	 * resource ID table.
	 */
	public void setNeedResourceTableRoot(boolean theNeedResourceTableRoot) {
		myNeedResourceTableRoot = theNeedResourceTableRoot;
	}
}
