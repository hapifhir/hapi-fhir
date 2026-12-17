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
package ca.uhn.fhir.jpa.entity;

import jakarta.annotation.Nonnull;
import org.hibernate.search.engine.backend.document.DocumentElement;
import org.hibernate.search.engine.backend.document.model.dsl.IndexSchemaElement;
import org.hibernate.search.engine.backend.types.dsl.IndexFieldTypeFactory;
import org.hibernate.search.mapper.pojo.bridge.PropertyBridge;
import org.hibernate.search.mapper.pojo.bridge.binding.PropertyBindingContext;
import org.hibernate.search.mapper.pojo.bridge.mapping.programmatic.PropertyBinder;
import org.hibernate.search.mapper.pojo.bridge.runtime.PropertyBridgeWriteContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;

import static org.apache.commons.lang3.StringUtils.isNotBlank;

/**
 * Allows hibernate search to index individual concepts' properties
 */
public class TermConceptPropertyBinder implements PropertyBinder {

	public static final String CONCEPT_PROPERTY_PREFIX_NAME = "P:";

	/**
	 * Hibernate Search reads a dot in a field name as a path separator, so a dot is written as this character followed
	 * by {@code _}, and this character itself is doubled. No two property codes then share a field name.
	 */
	private static final char ESCAPE = '\t';

	private static final Logger ourLog = LoggerFactory.getLogger(TermConceptPropertyBinder.class);

	/**
	 * Returns the name of the index field that holds the values of a concept property. Use this both to write and to
	 * query the field.
	 *
	 * @param thePropertyCode the concept property code, as it appears in the CodeSystem
	 * @return the index field name
	 */
	@Nonnull
	public static String toIndexFieldName(@Nonnull String thePropertyCode) {
		if (thePropertyCode.indexOf('.') < 0 && thePropertyCode.indexOf(ESCAPE) < 0) {
			return CONCEPT_PROPERTY_PREFIX_NAME + thePropertyCode;
		}
		StringBuilder retVal = new StringBuilder(CONCEPT_PROPERTY_PREFIX_NAME);
		for (char next : thePropertyCode.toCharArray()) {
			if (next == '.') {
				retVal.append(ESCAPE).append('_');
			} else if (next == ESCAPE) {
				retVal.append(ESCAPE).append(ESCAPE);
			} else {
				retVal.append(next);
			}
		}
		return retVal.toString();
	}

	@Override
	public void bind(PropertyBindingContext thePropertyBindingContext) {
		thePropertyBindingContext.dependencies().use("myKey").use("myValue");
		IndexSchemaElement indexSchemaElement = thePropertyBindingContext.indexSchemaElement();

		// In order to support dynamic fields, we have to use field templates. We _must_ define the template at
		// bootstrap time and cannot
		// create them adhoc.
		// https://docs.jboss.org/hibernate/search/6.0/reference/en-US/html_single/#mapper-orm-bridge-index-field-dsl-dynamic
		indexSchemaElement
				.fieldTemplate("propTemplate", IndexFieldTypeFactory::asString)
				.matchingPathGlob(CONCEPT_PROPERTY_PREFIX_NAME + "*")
				.multiValued();

		thePropertyBindingContext.bridge(Collection.class, new TermConceptPropertyBridge());
	}

	@SuppressWarnings("rawtypes")
	private static class TermConceptPropertyBridge implements PropertyBridge<Collection> {

		@Override
		public void write(
				DocumentElement theDocument,
				Collection theObject,
				PropertyBridgeWriteContext thePropertyBridgeWriteContext) {

			@SuppressWarnings("unchecked")
			Collection<TermConceptProperty> properties = (Collection<TermConceptProperty>) theObject;

			if (properties != null) {
				for (TermConceptProperty next : properties) {
					String fieldName = toIndexFieldName(next.getKey());
					theDocument.addValue(fieldName, next.getValue());
					ourLog.trace(
							"Adding Prop: {}{} -- {}", CONCEPT_PROPERTY_PREFIX_NAME, next.getKey(), next.getValue());
					if (next.getType() == org.hl7.fhir.common.hapi.validation.util.TermConceptPropertyTypeEnum.CODING
							&& isNotBlank(next.getDisplay())) {
						theDocument.addValue(fieldName, next.getDisplay());
						ourLog.trace(
								"Adding multivalue Prop: {}{} -- {}",
								CONCEPT_PROPERTY_PREFIX_NAME,
								next.getKey(),
								next.getDisplay());
					}
				}
			}
		}
	}
}
