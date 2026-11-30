/*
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
package ca.uhn.fhir.jpa.entity;

import ca.uhn.fhir.jpa.model.entity.BasePartitionable;
import ca.uhn.fhir.jpa.model.entity.IdAndPartitionId;
import ca.uhn.fhir.jpa.model.entity.ResourceTable;
import ca.uhn.fhir.util.ValidateUtil;
import jakarta.annotation.Nonnull;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import org.apache.commons.lang3.builder.EqualsBuilder;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import org.hibernate.Length;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.apache.commons.lang3.StringUtils.left;
import static org.apache.commons.lang3.StringUtils.length;

@Table(
		name = "TRM_VALUESET",
		uniqueConstraints = {
			@UniqueConstraint(
					name = "IDX_VALUESET_URL",
					columnNames = {"PARTITION_ID", "URL", "VER"})
		},
		indexes = {
			// must have same name that indexed FK or SchemaMigrationTest complains because H2 sets this index
			// automatically
			@Index(name = "FK_TRMVALUESET_RES", columnList = "RES_ID")
		})
@Entity()
@IdClass(IdAndPartitionId.class)
public class TermValueSet extends BasePartitionable implements Serializable {
	public static final int MAX_EXPANSION_STATUS_LENGTH = 50;
	public static final int MAX_NAME_LENGTH = 200;
	public static final int MAX_URL_LENGTH = 200;
	public static final int MAX_VER_LENGTH = 200;

	@Serial
	private static final long serialVersionUID = 1L;

	@Id
	@SequenceGenerator(name = "SEQ_VALUESET_PID", sequenceName = "SEQ_VALUESET_PID")
	@GeneratedValue(strategy = GenerationType.AUTO, generator = "SEQ_VALUESET_PID")
	@Column(name = "PID")
	private Long myId;

	@Column(name = "URL", nullable = false, length = MAX_URL_LENGTH)
	private String myUrl;

	@Column(name = "VER", nullable = true, length = MAX_VER_LENGTH)
	private String myVersion;

	/**
	 * If this version is a temporary staging version which is intended to replace
	 * another version when the staging is complete, this element will hold the
	 * version ID which this entity will take when the staging is complete.
	 */
	@Column(name = "VS_INTENDED_VERSION_ID", nullable = true, length = MAX_VER_LENGTH)
	private String myIntendedVersionId;

	@ManyToOne()
	@JoinColumns(
			value = {
				@JoinColumn(
						name = "RES_ID",
						referencedColumnName = "RES_ID",
						nullable = false,
						insertable = false,
						updatable = false),
				@JoinColumn(
						name = "PARTITION_ID",
						referencedColumnName = "PARTITION_ID",
						nullable = false,
						insertable = false,
						updatable = false)
			},
			foreignKey = @ForeignKey(name = "FK_TRMVALUESET_RES"))
	private ResourceTable myResource;

	@Column(name = "RES_ID", nullable = false)
	private Long myResourcePid;

	@Column(name = "VSNAME", nullable = true, length = MAX_NAME_LENGTH)
	private String myName;

	@OneToMany(mappedBy = "myValueSet", fetch = FetchType.LAZY)
	private List<TermValueSetConcept> myConcepts;

	@Column(name = "TOTAL_CONCEPTS", nullable = false)
	@ColumnDefault("0")
	private Long myTotalConcepts;

	@Column(name = "TOTAL_CONCEPT_DESIGNATIONS", nullable = false)
	@ColumnDefault("0")
	private Long myTotalConceptDesignations;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	@Column(name = "EXPANSION_STATUS", nullable = false, length = MAX_EXPANSION_STATUS_LENGTH)
	private TermValueSetPreExpansionStatusEnum myExpansionStatus;

	@Column(name = "EXPANDED_AT", nullable = true)
	private Date myExpansionTimestamp;

	@Column(name = "EXPANSION_ERROR", length = Length.LONG32, nullable = true)
	private String myExpansionError;

	@Transient
	private transient Integer myHashCode;

	public TermValueSet() {
		super();
		myExpansionStatus = TermValueSetPreExpansionStatusEnum.NOT_EXPANDED;
		myTotalConcepts = 0L;
		myTotalConceptDesignations = 0L;
	}

	public Date getExpansionTimestamp() {
		return myExpansionTimestamp;
	}

	public TermValueSet setExpansionTimestamp(Date theExpansionTimestamp) {
		myExpansionTimestamp = theExpansionTimestamp;
		return this;
	}

	public Long getId() {
		return myId;
	}

	public IdAndPartitionId getPartitionedId() {
		return IdAndPartitionId.forId(myId, this);
	}

	/**
	 * If this version is a temporary staging version which is intended to replace
	 * another version when the staging is complete, this element will hold the
	 * version ID which this entity will take when the staging is complete.
	 *
	 * @since 8.12.0
	 */
	public String getIntendedVersionId() {
		return myIntendedVersionId;
	}

	/**
	 * If this version is a temporary staging version which is intended to replace
	 * another version when the staging is complete, this element will hold the
	 * version ID which this entity will take when the staging is complete.
	 *
	 * @since 8.12.0
	 */
	public void setIntendedVersionId(String theIntendedVersionId) {
		myIntendedVersionId = theIntendedVersionId;
	}

	/**
	 * Returns whether this row is the staging version of a running pre-expansion: it has an intended version and a
	 * version of its own that differs from it. The intended version alone does not identify one, because
	 * {@link ca.uhn.fhir.jpa.term.api.ITermValueSetStorageSvc#activateStagingVersion(String, String)} renames the
	 * staging version to its intended version and keeps the intended version, so the live row of a pre-expanded
	 * ValueSet has one too.
	 *
	 * @since 9.2.0
	 */
	public boolean isStagingVersion() {
		return myIntendedVersionId != null && myVersion != null && !myVersion.equals(myIntendedVersionId);
	}

	public String getUrl() {
		return myUrl;
	}

	public TermValueSet setUrl(@Nonnull String theUrl) {
		ValidateUtil.isNotBlankOrThrowIllegalArgument(theUrl, "theUrl must not be null or empty");
		ValidateUtil.isNotTooLongOrThrowIllegalArgument(
				theUrl, MAX_URL_LENGTH, "URL exceeds maximum length (" + MAX_URL_LENGTH + "): " + length(theUrl));
		myUrl = theUrl;
		return this;
	}

	public ResourceTable getResource() {
		return myResource;
	}

	public TermValueSet setResource(ResourceTable theResource) {
		myResource = theResource;
		myResourcePid = theResource.getId().getId();
		setPartitionId(theResource.getPartitionId());
		return this;
	}

	public String getName() {
		return myName;
	}

	public TermValueSet setName(String theName) {
		myName = left(theName, MAX_NAME_LENGTH);
		return this;
	}

	public List<TermValueSetConcept> getConcepts() {
		if (myConcepts == null) {
			myConcepts = new ArrayList<>();
		}

		return myConcepts;
	}

	public Long getTotalConcepts() {
		return myTotalConcepts;
	}

	public TermValueSet setTotalConcepts(Long theTotalConcepts) {
		myTotalConcepts = theTotalConcepts;
		return this;
	}

	public TermValueSet decrementTotalConcepts() {
		if (myTotalConcepts > 0) {
			myTotalConcepts--;
		}
		return this;
	}

	public TermValueSet incrementTotalConcepts() {
		myTotalConcepts++;
		return this;
	}

	public Long getTotalConceptDesignations() {
		return myTotalConceptDesignations;
	}

	public TermValueSet setTotalConceptDesignations(Long theTotalConceptDesignations) {
		myTotalConceptDesignations = theTotalConceptDesignations;
		return this;
	}

	public TermValueSet decrementTotalConceptDesignations() {
		if (myTotalConceptDesignations > 0) {
			myTotalConceptDesignations--;
		}
		return this;
	}

	public TermValueSet incrementTotalConceptDesignations() {
		myTotalConceptDesignations++;
		return this;
	}

	public TermValueSetPreExpansionStatusEnum getExpansionStatus() {
		return myExpansionStatus;
	}

	public TermValueSet setExpansionStatus(TermValueSetPreExpansionStatusEnum theExpansionStatus) {
		myExpansionStatus = theExpansionStatus;
		return this;
	}

	public String getExpansionError() {
		return myExpansionError;
	}

	public TermValueSet setExpansionError(String theExpansionError) {
		myExpansionError = theExpansionError;
		return this;
	}

	public String getVersion() {
		return myVersion;
	}

	public TermValueSet setVersion(String theVersion) {
		ValidateUtil.isNotTooLongOrThrowIllegalArgument(
				theVersion,
				MAX_VER_LENGTH,
				"Version exceeds maximum length (" + MAX_VER_LENGTH + "): " + length(theVersion));
		myVersion = theVersion;
		return this;
	}

	@Override
	public boolean equals(Object theO) {
		if (this == theO) return true;

		if (!(theO instanceof TermValueSet)) return false;

		TermValueSet that = (TermValueSet) theO;

		return new EqualsBuilder().append(getUrl(), that.getUrl()).isEquals();
	}

	@Override
	public int hashCode() {
		if (myHashCode == null) {
			myHashCode = getUrl().hashCode();
		}
		return myHashCode;
	}

	@Override
	public String toString() {
		return new ToStringBuilder(this, ToStringStyle.SHORT_PREFIX_STYLE)
				.append("id", myId)
				.append("url", myUrl)
				.append("version", myVersion)
				.append("resourcePid", myResourcePid)
				.append("name", myName)
				.append(myConcepts != null ? ("conceptCount=" + myConcepts.size()) : ("concepts=(null)"))
				.append("totalConcepts", myTotalConcepts)
				.append("totalConceptDesignations", myTotalConceptDesignations)
				.append("expansionStatus", myExpansionStatus)
				.append(myResource != null ? ("resId=" + myResource) : ("resource=(null)"))
				.toString();
	}
}
