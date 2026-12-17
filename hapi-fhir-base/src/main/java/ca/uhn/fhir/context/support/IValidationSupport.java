/*
 * #%L
 * HAPI FHIR - Core Library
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
package ca.uhn.fhir.context.support;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.FhirVersionEnum;
import ca.uhn.fhir.i18n.Msg;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.util.ParametersUtil;
import ca.uhn.fhir.util.UrlUtil;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.apache.commons.lang3.Validate;
import org.apache.commons.lang3.builder.EqualsBuilder;
import org.apache.commons.lang3.builder.HashCodeBuilder;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseCoding;
import org.hl7.fhir.instance.model.api.IBaseParameters;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.instance.model.api.IPrimitiveType;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.defaultString;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

/**
 * This interface is a version-independent representation of the
 * various functions that can be provided by validation and terminology
 * services.
 * <p>
 * This interface is invoked directly by internal parts of the HAPI FHIR API, including the
 * Validator and the FHIRPath evaluator. It is used to supply artifacts required for validation
 * (e.g. StructureDefinition resources, ValueSet resources, etc.) and also to provide
 * terminology functions such as code validation, ValueSet expansion, etc.
 * </p>
 * <p>
 * Implementations are not required to implement all of the functions
 * in this interface; in fact it is expected that most won't. Any
 * methods which are not implemented may simply return <code>null</code>
 * and calling code is expected to be able to handle this. Generally, a
 * series of implementations of this interface will be joined together using
 * the
 * <a href="https://hapifhir.io/hapi-fhir/apidocs/hapi-fhir-validation/org/hl7/fhir/common/hapi/validation/support/ValidationSupportChain.html">ValidationSupportChain</a>
 * class.
 * </p>
 * <p>
 * A module which cannot answer at all, for example because a remote server it relies on failed, throws
 * {@link ValidationSupportUnavailableException}: it could not answer, so the chain asks the next module and does
 * not cache the result.
 * </p>
 * <p>
 * See <a href="https://hapifhir.io/hapi-fhir/docs/validation/validation_support_modules.html">Validation Support Modules</a>
 * for information on how to assemble and configure implementations of this interface. See also
 * the <code>org.hl7.fhir.common.hapi.validation.support</code>
 * <a href="./package-summary.html">package summary</a>
 * in the <code>hapi-fhir-validation</code> module for many implementations of this interface.
 * </p>
 *
 * @since 5.0.0
 */
public interface IValidationSupport {
	String URL_PREFIX_VALUE_SET = "http://hl7.org/fhir/ValueSet/";
	String URL_PREFIX_STRUCTURE_DEFINITION = "http://hl7.org/fhir/StructureDefinition/";

	/**
	 * Expands the given portion of a ValueSet
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theExpansionOptions         If provided (can be <code>null</code>), contains options controlling the expansion
	 * @param theValueSetToExpand         The valueset that should be expanded
	 * @return The expansion, or null
	 */
	@Nullable
	default ValueSetExpansionOutcome expandValueSet(
			ValidationSupportContext theValidationSupportContext,
			@Nullable ValueSetExpansionOptions theExpansionOptions,
			@Nonnull IBaseResource theValueSetToExpand) {
		return null;
	}

	/**
	 * Expands the given portion of a ValueSet by canonical URL.
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theExpansionOptions         If provided (can be <code>null</code>), contains options controlling the expansion
	 * @param theValueSetUrlToExpand      The valueset that should be expanded
	 * @return The expansion, or null
	 * @throws ResourceNotFoundException If no ValueSet can be found with the given URL
	 * @since 6.0.0
	 */
	@Nullable
	default ValueSetExpansionOutcome expandValueSet(
			ValidationSupportContext theValidationSupportContext,
			@Nullable ValueSetExpansionOptions theExpansionOptions,
			@Nonnull String theValueSetUrlToExpand)
			throws ResourceNotFoundException {
		Validate.notBlank(theValueSetUrlToExpand, "theValueSetUrlToExpand must not be null or blank");
		IBaseResource valueSet =
				theValidationSupportContext.getRootValidationSupport().fetchValueSet(theValueSetUrlToExpand);
		if (valueSet == null) {
			throw new ResourceNotFoundException(
					Msg.code(2024) + "Unknown ValueSet: " + UrlUtil.escapeUrlParam(theValueSetUrlToExpand));
		}
		return expandValueSet(theValidationSupportContext, theExpansionOptions, valueSet);
	}

	/**
	 * Load and return all conformance resources associated with this
	 * validation support module. This method may return null if it doesn't
	 * make sense for a given module.
	 */
	@Nullable
	default List<IBaseResource> fetchAllConformanceResources() {
		return null;
	}

	/**
	 * Load and return all possible search parameters
	 *
	 * @since 6.6.0
	 */
	@Nullable
	default <T extends IBaseResource> List<T> fetchAllSearchParameters() {
		return null;
	}

	/**
	 * Load and return all possible structure definitions
	 */
	@Nullable
	default <T extends IBaseResource> List<T> fetchAllStructureDefinitions() {
		return null;
	}

	/**
	 * Load and return all possible structure definitions aside from resource definitions themselves
	 */
	@Nullable
	default <T extends IBaseResource> List<T> fetchAllNonBaseStructureDefinitions() {
		List<T> retVal = fetchAllStructureDefinitions();
		if (retVal != null) {
			List<T> newList = new ArrayList<>(retVal.size());
			for (T next : retVal) {
				String url = defaultString(getFhirContext().newTerser().getSinglePrimitiveValueOrNull(next, "url"));
				if (url.startsWith(URL_PREFIX_STRUCTURE_DEFINITION)) {
					String lastPart = url.substring(URL_PREFIX_STRUCTURE_DEFINITION.length());
					if (getFhirContext().getResourceTypes().contains(lastPart)) {
						continue;
					}
				}

				newList.add(next);
			}

			retVal = newList;
		}

		return retVal;
	}

	/**
	 * Fetch a code system by canonical URL
	 *
	 * @param theSystem The code system, as a canonical URL which may carry a version, e.g. "<code>http://loinc.org</code>" or "<code>http://loinc.org|2.78</code>"
	 * @return The valueset (must not be null, but can be an empty ValueSet)
	 */
	@Nullable
	default IBaseResource fetchCodeSystem(String theSystem) {
		return null;
	}

	/**
	 * Fetch a code system by URL and version.
	 * <p>
	 * This is the form callers should use: the version travels as its own parameter, so no layer has to
	 * remember to split a packed <code>url|version</code> canonical, and none can silently drop the
	 * version by forgetting to. The default implementation packs the version back into the URL and calls
	 * {@link #fetchCodeSystem(String)}, so an implementation which overrides only that method keeps
	 * working unchanged. An implementation which can resolve a specific version should override this
	 * method, and have {@link #fetchCodeSystem(String)} delegate to it.
	 * </p>
	 * <p>
	 * An implementation which keys its code systems by URL alone does not find the packed canonical, so the
	 * default then fetches by the URL, and returns that code system if it is of the version asked for.
	 * </p>
	 *
	 * @param theSystem  The code system URL, without a version, e.g. "<code>http://loinc.org</code>"
	 * @param theVersion The code system version, e.g. "<code>2.78</code>", or <code>null</code> for whichever version is current
	 * @return The CodeSystem, or <code>null</code> if this module cannot supply it
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	@Nullable
	default IBaseResource fetchCodeSystem(@Nonnull String theSystem, @Nullable String theVersion) {
		UrlUtil.CanonicalUrlParts requested = UrlUtil.parseCanonicalUrl(theSystem, theVersion);
		IBaseResource retVal = fetchCodeSystem(requested.toCanonicalUrl());
		if (retVal != null || !requested.hasVersion()) {
			return retVal;
		}

		IBaseResource unversioned = fetchCodeSystem(requested.url());
		if (unversioned == null) {
			return null;
		}
		FhirContext context = getFhirContext() != null
				? getFhirContext()
				: FhirContext.forCached(unversioned.getStructureFhirVersionEnum());
		boolean isRequestedVersion =
				UrlUtil.getCanonicalUrl(context, unversioned).versionId().equals(requested.versionId());
		return isRequestedVersion ? unversioned : null;
	}

	/**
	 * Loads a resource needed by the validation (a StructureDefinition, or a
	 * ValueSet)
	 *
	 * <p>
	 * Note: Since 5.3.0, {@literal theClass} can be {@literal null}
	 * </p>
	 *
	 * @param theClass The type of the resource to load, or <code>null</code> to return any resource with the given canonical URI
	 * @param theUri   The resource, as a canonical URL which may carry a version, e.g. "<code>http://example.org/ValueSet/foo|1.0.0</code>"
	 * @return Returns the resource, or <code>null</code> if no resource with the
	 * given URI can be found
	 */
	@SuppressWarnings("unchecked")
	@Nullable
	default <T extends IBaseResource> T fetchResource(@Nullable Class<T> theClass, String theUri) {
		Validate.notBlank(theUri, "theUri must not be null or blank");

		if (theClass == null) {
			Supplier<IBaseResource>[] sources = new Supplier[] {
				() -> fetchStructureDefinition(theUri), () -> fetchValueSet(theUri), () -> fetchCodeSystem(theUri)
			};
			return (T) Arrays.stream(sources)
					.map(Supplier::get)
					.filter(Objects::nonNull)
					.findFirst()
					.orElse(null);
		}

		switch (getFhirContext().getResourceType(theClass)) {
			case "StructureDefinition":
				return theClass.cast(fetchStructureDefinition(theUri));
			case "ValueSet":
				return theClass.cast(fetchValueSet(theUri));
			case "CodeSystem":
				return theClass.cast(fetchCodeSystem(theUri));
		}

		if (theUri.startsWith(URL_PREFIX_VALUE_SET)) {
			return theClass.cast(fetchValueSet(theUri));
		}

		return null;
	}

	/**
	 * Loads a resource needed by the validation, by URL and version.
	 * <p>
	 * This is the form callers should use: the version travels as its own parameter, so no layer has to
	 * remember to split a packed <code>url|version</code> canonical, and none can silently drop the version
	 * by forgetting to. The default implementation packs the version back into the URL and calls
	 * {@link #fetchResource(Class, String)}, so an implementation which overrides only that method keeps
	 * working unchanged.
	 * </p>
	 *
	 * @param theClass   The type of the resource to load, or <code>null</code> to return any resource with the given canonical URI
	 * @param theUri     The resource URL, without a version, e.g. "<code>http://example.org/ValueSet/foo</code>"
	 * @param theVersion The resource version, e.g. "<code>1.0.0</code>", or <code>null</code> for whichever version is current
	 * @return Returns the resource, or <code>null</code> if no resource with the given URI can be found
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	@Nullable
	default <T extends IBaseResource> T fetchResource(
			@Nullable Class<T> theClass, @Nonnull String theUri, @Nullable String theVersion) {
		return fetchResource(theClass, UrlUtil.toCanonicalUrl(theUri, theVersion));
	}

	/**
	 * Fetch the given StructureDefinition by URL, or returns null if one can't be found for the given URL
	 *
	 * @param theUrl The structure definition, as a canonical URL which may carry a version, e.g. "<code>http://example.org/StructureDefinition/foo|1.0.0</code>"
	 */
	@Nullable
	default IBaseResource fetchStructureDefinition(String theUrl) {
		return null;
	}

	/**
	 * Fetch the given StructureDefinition by URL and version, or returns null if one can't be found.
	 * <p>
	 * This is the form callers should use, for the reason given on {@link #fetchResource(Class, String, String)}.
	 * The default implementation packs the version back into the URL and calls
	 * {@link #fetchStructureDefinition(String)}.
	 * </p>
	 *
	 * @param theUrl     The structure definition URL, without a version, e.g. "<code>http://example.org/StructureDefinition/foo</code>"
	 * @param theVersion The structure definition version, e.g. "<code>1.0.0</code>", or <code>null</code> for whichever version is current
	 * @return The StructureDefinition, or <code>null</code> if this module cannot supply it
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	@Nullable
	default IBaseResource fetchStructureDefinition(@Nonnull String theUrl, @Nullable String theVersion) {
		return fetchStructureDefinition(UrlUtil.toCanonicalUrl(theUrl, theVersion));
	}

	/**
	 * Returns <code>true</code> if codes in the given code system can be expanded
	 * or validated
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theSystem                   The URI for the code system, as a canonical URL which may carry a version, e.g. <code>"http://loinc.org"</code> or <code>"http://loinc.org|2.78"</code>
	 * @return Returns <code>true</code> if codes in the given code system can be
	 * validated
	 */
	default boolean isCodeSystemSupported(ValidationSupportContext theValidationSupportContext, String theSystem) {
		return false;
	}

	/**
	 * Returns <code>true</code> if codes in the given code system version can be validated by this
	 * validation support module.
	 * <p>
	 * This is the form callers should use, and the one a validation support chain needs in order to
	 * pick the module holding the version that was asked for rather than the first module holding the
	 * system. The default implementation calls {@link #isCodeSystemSupported(ValidationSupportContext, String)}
	 * with the version packed into the URL, and if that answers <code>false</code>, again with the URL on its
	 * own, so an implementation which overrides only that method and recognises only the plain URL keeps
	 * working unchanged. An implementation which holds specific versions of a code system should override
	 * this method and answer <code>false</code> for a version it does not hold.
	 * </p>
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theSystem                   The code system URL, without a version, e.g. "<code>http://loinc.org</code>"
	 * @param theVersion                  The code system version, e.g. "<code>2.78</code>", or <code>null</code> for whichever version is current
	 * @return Returns <code>true</code> if codes in the given code system version can be validated, and
	 *         <code>false</code> if no system is given
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	default boolean isCodeSystemSupported(
			@Nonnull ValidationSupportContext theValidationSupportContext,
			@Nullable String theSystem,
			@Nullable String theVersion) {
		UrlUtil.CanonicalUrlParts codeSystem = UrlUtil.parseCanonicalUrl(theSystem, theVersion);
		if (codeSystem.url() == null) {
			return false;
		}
		if (isCodeSystemSupported(theValidationSupportContext, codeSystem.toCanonicalUrl())) {
			return true;
		}
		return codeSystem.versionId().isPresent()
				&& isCodeSystemSupported(theValidationSupportContext, codeSystem.url());
	}

	/**
	 * Returns <code>true</code> if a Remote Terminology Service is currently configured
	 *
	 * @return Returns <code>true</code> if a Remote Terminology Service is currently configured
	 */
	default boolean isRemoteTerminologyServiceConfigured() {
		return false;
	}

	/**
	 * Fetch the given ValueSet by URL, or returns null if one can't be found for the given URL
	 *
	 * @param theValueSetUrl The value set, as a canonical URL which may carry a version, e.g. "<code>http://example.org/ValueSet/foo|1.0.0</code>"
	 */
	@Nullable
	default IBaseResource fetchValueSet(String theValueSetUrl) {
		return null;
	}

	/**
	 * Fetch the given ValueSet by URL and version, or returns null if one can't be found.
	 * <p>
	 * This is the form callers should use, for the reason given on {@link #fetchResource(Class, String, String)}.
	 * The default implementation packs the version back into the URL and calls
	 * {@link #fetchValueSet(String)}.
	 * </p>
	 *
	 * @param theValueSetUrl The value set URL, without a version, e.g. "<code>http://example.org/ValueSet/foo</code>"
	 * @param theVersion     The value set version, e.g. "<code>1.0.0</code>", or <code>null</code> for whichever version is current
	 * @return The ValueSet, or <code>null</code> if this module cannot supply it
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	@Nullable
	default IBaseResource fetchValueSet(@Nonnull String theValueSetUrl, @Nullable String theVersion) {
		return fetchValueSet(UrlUtil.toCanonicalUrl(theValueSetUrl, theVersion));
	}

	/**
	 * Fetch the given binary data by key.
	 *
	 * @param binaryKey
	 * @return
	 */
	default byte[] fetchBinary(String binaryKey) {
		return null;
	}

	/**
	 * Validates that the given code exists and if possible returns a display
	 * name. This method is called to check codes which are found in "example"
	 * binding fields (e.g. <code>Observation.code</code>) in the default profile.
	 * <p>
	 * No code system version is given, so the code is checked against whichever version is current. To check
	 * against a specific version, use
	 * {@link #validateCode(ValidationSupportContext, ConceptValidationOptions, ValidateCodeRequest)}.
	 * </p>
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theOptions                  Provides options controlling the validation
	 * @param theCodeSystem               The code system, e.g. "<code>http://loinc.org</code>"
	 * @param theCode                     The code, e.g. "<code>1234-5</code>"
	 * @param theDisplay                  The display name, if it should also be validated
	 * @return Returns a validation result object
	 * @deprecated Use {@link #validateCode(ValidationSupportContext, ConceptValidationOptions, ValidateCodeRequest)},
	 * which names the code system version as its own parameter instead of leaving it packed into
	 * {@literal theCodeSystem}. Implementations may still override this form: the version-aware one
	 * delegates to it by default.
	 */
	@Deprecated(since = "8.14.0")
	@Nullable
	default CodeValidationResult validateCode(
			ValidationSupportContext theValidationSupportContext,
			ConceptValidationOptions theOptions,
			String theCodeSystem,
			String theCode,
			String theDisplay,
			String theValueSetUrl) {
		return null;
	}

	/**
	 * Validates that the given code exists in a specific version of the code system, and if possible
	 * returns a display name.
	 * <p>
	 * Implementations which can resolve a specific code system version should override this method. The
	 * default implementation discards the version and calls
	 * {@link #validateCode(ValidationSupportContext, ConceptValidationOptions, String, String, String, String)},
	 * so an implementation which overrides only that method keeps working unchanged.
	 * </p>
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theOptions                  Provides options controlling the validation
	 * @param theRequest                  The code to validate, the code system and version to validate it against, and the value set to validate it in
	 * @return Returns a validation result object
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	@Nullable
	default CodeValidationResult validateCode(
			@Nonnull ValidationSupportContext theValidationSupportContext,
			@Nonnull ConceptValidationOptions theOptions,
			@Nonnull ValidateCodeRequest theRequest) {
		return validateCode(
				theValidationSupportContext,
				theOptions,
				theRequest.getCodeSystem(),
				theRequest.getCode(),
				theRequest.getDisplay(),
				theRequest.getValueSetUrl());
	}

	/**
	 * Validates that the given code exists and if possible returns a display
	 * name. This method is called to check codes which are found in "example"
	 * binding fields (e.g. <code>Observation.code</code>) in the default profile.
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theCodeSystem               The code system, e.g. "<code>http://loinc.org</code>"
	 * @param theCode                     The code, e.g. "<code>1234-5</code>"
	 * @param theDisplay                  The display name, if it should also be validated
	 * @param theValueSet                 The ValueSet to validate against. Must not be null, and must be a ValueSet resource.
	 * @return Returns a validation result object, or <code>null</code> if this validation support module can not handle this kind of request
	 */
	@Nullable
	default CodeValidationResult validateCodeInValueSet(
			ValidationSupportContext theValidationSupportContext,
			ConceptValidationOptions theOptions,
			String theCodeSystem,
			String theCode,
			String theDisplay,
			@Nonnull IBaseResource theValueSet) {
		return null;
	}

	/**
	 * Look up a code using the system and code value.
	 * @deprecated This method has been deprecated in HAPI FHIR 7.0.0. Use {@link IValidationSupport#lookupCode(ValidationSupportContext, LookupCodeRequest)} instead.
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theSystem                   The CodeSystem URL
	 * @param theCode                     The code
	 * @param theDisplayLanguage          Used to filter out the designation by the display language. To return all designation, set this value to <code>null</code>.
	 */
	@Deprecated
	@Nullable
	default LookupCodeResult lookupCode(
			ValidationSupportContext theValidationSupportContext,
			String theSystem,
			String theCode,
			String theDisplayLanguage) {
		return null;
	}

	/**
	 * Look up a code using the system and code value
	 * @deprecated This method has been deprecated in HAPI FHIR 7.0.0. Use {@link IValidationSupport#lookupCode(ValidationSupportContext, LookupCodeRequest)} instead.
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theSystem                   The CodeSystem URL
	 * @param theCode                     The code
	 */
	@Deprecated
	@Nullable
	default LookupCodeResult lookupCode(
			ValidationSupportContext theValidationSupportContext, String theSystem, String theCode) {
		return lookupCode(theValidationSupportContext, theSystem, theCode, null);
	}

	/**
	 * Look up a code using the system, code and other parameters captured in {@link LookupCodeRequest}.
	 * <p>
	 * The system in {@link LookupCodeRequest#getSystem()} may carry a version, in the form
	 * <code>url|version</code>. <code>CodeSystem/$lookup</code> and <code>CodeSystem/$subsumes</code> take the
	 * version as a separate parameter, and the provider joins the two together before calling this method. An
	 * implementation which looks up a stored CodeSystem should therefore split the version back out. One which
	 * compares the system against a fixed URL, as the built-in code systems do, or sends it to a remote server
	 * unchanged, will not match a system given in that form.
	 * </p>
	 *
	 * @param theValidationSupportContext      The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                         other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theLookupCodeRequest             The parameters used to perform the lookup, including system and code.
	 * @since 7.0.0
	 */
	@Nullable
	default LookupCodeResult lookupCode(
			ValidationSupportContext theValidationSupportContext, @Nonnull LookupCodeRequest theLookupCodeRequest) {
		// TODO: can change to return null once the deprecated methods are removed
		return lookupCode(
				theValidationSupportContext,
				theLookupCodeRequest.getSystem(),
				theLookupCodeRequest.getCode(),
				theLookupCodeRequest.getDisplayLanguage());
	}

	/**
	 * Returns <code>true</code> if the given ValueSet can be validated by the given
	 * validation support module
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theValueSetUrl              The ValueSet canonical URL
	 */
	default boolean isValueSetSupported(ValidationSupportContext theValidationSupportContext, String theValueSetUrl) {
		return false;
	}

	/**
	 * Returns <code>true</code> if the given ValueSet version can be validated by this validation support
	 * module.
	 * <p>
	 * This is the form callers should use, and the one a validation support chain needs in order to
	 * pick the module holding the version that was asked for rather than the first module holding the
	 * ValueSet. The default implementation packs the version into the URL and calls
	 * {@link #isValueSetSupported(ValidationSupportContext, String)}, so an implementation which
	 * overrides only that method keeps working unchanged.
	 * </p>
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @param theValueSetUrl              The ValueSet URL, without a version
	 * @param theVersion                  The ValueSet version, or <code>null</code> for whichever version is current
	 * @return Returns <code>true</code> if the given ValueSet version can be validated
	 * @throws ca.uhn.fhir.rest.server.exceptions.InvalidRequestException If the URL already carries a version
	 *                                                                 which differs from the version given
	 * @since 8.14.0
	 */
	// Created by Claude Opus 5
	default boolean isValueSetSupported(
			@Nonnull ValidationSupportContext theValidationSupportContext,
			@Nullable String theValueSetUrl,
			@Nullable String theVersion) {
		return isValueSetSupported(theValidationSupportContext, UrlUtil.toCanonicalUrl(theValueSetUrl, theVersion));
	}

	/**
	 * Generate a snapshot from the given differential profile.
	 *
	 * @param theValidationSupportContext The validation support module will be passed in to this method. This is convenient in cases where the operation needs to make calls to
	 *                                    other method in the support chain, so that they can be passed through the entire chain. Implementations of this interface may always safely ignore this parameter.
	 * @return Returns null if this module does not know how to handle this request
	 */
	@Nullable
	default IBaseResource generateSnapshot(
			ValidationSupportContext theValidationSupportContext,
			IBaseResource theInput,
			String theUrl,
			String theWebUrl,
			String theProfileName) {
		return null;
	}

	/**
	 * Returns the FHIR Context associated with this module
	 */
	FhirContext getFhirContext();

	/**
	 * This method clears any temporary caches within the validation support. It is mainly intended for unit tests,
	 * but could be used in non-test scenarios as well.
	 */
	default void invalidateCaches() {
		// nothing
	}

	/**
	 * This method evicts a single resource from the cache. In a production setting, it makes more sense to
	 * drop the cached version of a resource that has been updated or deleted rather than to invalidate the
	 * entire cache and force unaffected resources to be reloaded. This is particularly necessary for resources
	 * such as StructureDefinition, whose caches do not expire.
	 * @param theResource a FHIR resource that has been modified in the repository
	 */
	default void evictFromCache(@Nonnull IBaseResource theResource) {
		// If an implementer does not support targeted cache eviction, it should fall back to full cache invalidation.
		invalidateCaches();
	}

	/**
	 * Attempt to translate the given concept from one code system to another
	 */
	@Nullable
	default TranslateConceptResults translateConcept(TranslateCodeRequest theRequest) {
		return null;
	}

	/**
	 * This field is used by the Terminology Troubleshooting Log to log which validation support module was used for the operation being logged.
	 */
	default String getName() {
		return "Unknown " + getFhirContext().getVersion().getVersion() + " Validation Support";
	}

	/**
	 * Defines codes in system <a href="http://hl7.org/fhir/issue-severity">http://hl7.org/fhir/issue-severity</a>.
	 */
	/* this enum would not be needed if we design/refactor to use org.hl7.fhir.r5.terminologies.utilities.ValidationResult */
	enum IssueSeverity {
		/**
		 * The issue caused the action to fail, and no further checking could be performed.
		 */
		FATAL("fatal"),
		/**
		 * The issue is sufficiently important to cause the action to fail.
		 */
		ERROR("error"),
		/**
		 * The issue is not important enough to cause the action to fail, but may cause it to be performed suboptimally or in a way that is not as desired.
		 */
		WARNING("warning"),
		/**
		 * The issue has no relation to the degree of success of the action.
		 */
		INFORMATION("information"),
		/**
		 * The operation was successful.
		 */
		SUCCESS("success");
		// the spec for OperationOutcome mentions that  a code from http://hl7.org/fhir/issue-severity is required

		private final String myCode;

		IssueSeverity(String theCode) {
			myCode = theCode;
		}
		/**
		 * Provide mapping to a code in system <a href="http://hl7.org/fhir/issue-severity">http://hl7.org/fhir/issue-severity</a>.
		 * @return the code
		 */
		public String getCode() {
			return myCode;
		}
		/**
		 * Creates a {@link IssueSeverity} object from the given code.
		 * @return the {@link IssueSeverity}
		 */
		public static IssueSeverity fromCode(String theCode) {
			switch (theCode) {
				case "fatal":
					return FATAL;
				case "error":
					return ERROR;
				case "warning":
					return WARNING;
				case "information":
					return INFORMATION;
				case "success":
					return SUCCESS;
				default:
					return null;
			}
		}
	}

	/**
	 * Defines codes in system <a href="http://hl7.org/fhir/issue-type">http://hl7.org/fhir/issue-type</a>.
	 * The binding is enforced as a part of validation logic in the FHIR Core Validation library where an exception is thrown.
	 * Only a sub-set of these codes are defined as constants because they relate to validation,
	 * If there are additional ones that come up, for Remote Terminology they are currently supported via
	 * {@link IValidationSupport.CodeValidationIssue#CodeValidationIssue(String, IssueSeverity, String)}
	 * while for internal validators, more constants can be added to make things easier and consistent.
	 * This maps to resource OperationOutcome.issue.code.
	 */
	/* this enum would not be needed if we design/refactor to use org.hl7.fhir.r5.terminologies.utilities.ValidationResult */
	class CodeValidationIssueCode {
		public static final CodeValidationIssueCode NOT_FOUND = new CodeValidationIssueCode("not-found");
		public static final CodeValidationIssueCode CODE_INVALID = new CodeValidationIssueCode("code-invalid");
		public static final CodeValidationIssueCode INVALID = new CodeValidationIssueCode("invalid");
		public static final CodeValidationIssueCode TRANSIENT = new CodeValidationIssueCode("transient");

		private final String myCode;

		// this is intentionally not exposed
		CodeValidationIssueCode(String theCode) {
			myCode = theCode;
		}

		/**
		 * Retrieve the corresponding code from system <a href="http://hl7.org/fhir/issue-type">http://hl7.org/fhir/issue-type</a>.
		 * @return the code
		 */
		public String getCode() {
			return myCode;
		}
	}

	/**
	 * Holds information about the details of a {@link CodeValidationIssue}.
	 * This maps to resource OperationOutcome.issue.details.
	 */
	/* this enum would not be needed if we design/refactor to use org.hl7.fhir.r5.terminologies.utilities.ValidationResult */
	class CodeValidationIssueDetails {
		private final String myText;
		private List<CodeValidationIssueCoding> myCodings;

		public CodeValidationIssueDetails(String theText) {
			myText = theText;
		}

		// intentionally not exposed
		void addCoding(CodeValidationIssueCoding theCoding) {
			getCodings().add(theCoding);
		}

		public CodeValidationIssueDetails addCoding(String theSystem, String theCode) {
			if (myCodings == null) {
				myCodings = new ArrayList<>();
			}
			myCodings.add(new CodeValidationIssueCoding(theSystem, theCode));
			return this;
		}

		public String getText() {
			return myText;
		}

		public List<CodeValidationIssueCoding> getCodings() {
			if (myCodings == null) {
				myCodings = new ArrayList<>();
			}
			return myCodings;
		}
	}

	/**
	 * Defines codes that can be part of the details of an issue.
	 * There are some constants available (pre-defined) for codes for system <a href="http://hl7.org/fhir/tools/CodeSystem/tx-issue-type">http://hl7.org/fhir/tools/CodeSystem/tx-issue-type</a>.
	 * This maps to resource OperationOutcome.issue.details.coding[0].code.
	 */
	class CodeValidationIssueCoding {
		public static String TX_ISSUE_SYSTEM = "http://hl7.org/fhir/tools/CodeSystem/tx-issue-type";
		public static CodeValidationIssueCoding VS_INVALID =
				new CodeValidationIssueCoding(TX_ISSUE_SYSTEM, "vs-invalid");
		public static final CodeValidationIssueCoding NOT_FOUND =
				new CodeValidationIssueCoding(TX_ISSUE_SYSTEM, "not-found");
		public static final CodeValidationIssueCoding NOT_IN_VS =
				new CodeValidationIssueCoding(TX_ISSUE_SYSTEM, "not-in-vs");
		public static final CodeValidationIssueCoding INVALID_CODE =
				new CodeValidationIssueCoding(TX_ISSUE_SYSTEM, "invalid-code");
		public static final CodeValidationIssueCoding INVALID_DISPLAY =
				new CodeValidationIssueCoding(TX_ISSUE_SYSTEM, "vs-display");
		private final String mySystem, myCode;

		// this is intentionally not exposed
		CodeValidationIssueCoding(String theSystem, String theCode) {
			mySystem = theSystem;
			myCode = theCode;
		}

		/**
		 * Retrieve the corresponding code for the details of a validation issue.
		 * @return the code
		 */
		public String getCode() {
			return myCode;
		}

		/**
		 * Retrieve the system for the details of a validation issue.
		 * @return the system
		 */
		public String getSystem() {
			return mySystem;
		}
	}

	/**
	 * This is a hapi-fhir internal version agnostic object holding information about a validation issue.
	 * An alternative (which requires significant refactoring) would be to use org.hl7.fhir.r5.terminologies.utilities.ValidationResult instead.
	 */
	class CodeValidationIssue {
		private final String myDiagnostics;
		private final IssueSeverity mySeverity;
		private final CodeValidationIssueCode myCode;
		private CodeValidationIssueDetails myDetails;

		public CodeValidationIssue(
				String theDiagnostics, IssueSeverity theSeverity, CodeValidationIssueCode theTypeCode) {
			this(theDiagnostics, theSeverity, theTypeCode, null);
		}

		public CodeValidationIssue(String theDiagnostics, IssueSeverity theSeverity, String theTypeCode) {
			this(theDiagnostics, theSeverity, new CodeValidationIssueCode(theTypeCode), null);
		}

		public CodeValidationIssue(
				String theDiagnostics,
				IssueSeverity theSeverity,
				CodeValidationIssueCode theType,
				CodeValidationIssueCoding theDetailsCoding) {
			myDiagnostics = theDiagnostics;
			mySeverity = theSeverity;
			myCode = theType;
			// reuse the diagnostics message as a detail text message
			myDetails = new CodeValidationIssueDetails(theDiagnostics);
			myDetails.addCoding(theDetailsCoding);
		}

		/**
		 * @deprecated Please use {@link #getDiagnostics()} instead.
		 */
		@Deprecated(since = "7.4.6")
		public String getMessage() {
			return getDiagnostics();
		}

		public String getDiagnostics() {
			return myDiagnostics;
		}

		public IssueSeverity getSeverity() {
			return mySeverity;
		}

		/**
		 * @deprecated Please use {@link #getType()} instead.
		 */
		@Deprecated(since = "7.4.6")
		public CodeValidationIssueCode getCode() {
			return getType();
		}

		public CodeValidationIssueCode getType() {
			return myCode;
		}

		/**
		 * @deprecated Please use {@link #getDetails()} instead. That has support for multiple codings.
		 */
		@Deprecated(since = "7.4.6")
		public CodeValidationIssueCoding getCoding() {
			return myDetails != null
					? myDetails.getCodings().stream().findFirst().orElse(null)
					: null;
		}

		public void setDetails(CodeValidationIssueDetails theDetails) {
			this.myDetails = theDetails;
		}

		public CodeValidationIssueDetails getDetails() {
			return myDetails;
		}

		public boolean hasIssueDetailCode(@Nonnull String theCode) {
			// this method is system agnostic at the moment but it can be restricted if needed
			return myDetails.getCodings().stream().anyMatch(coding -> theCode.equals(coding.getCode()));
		}
	}

	class ConceptDesignation {

		private String myLanguage;
		private String myUseSystem;
		private String myUseCode;
		private String myUseDisplay;
		private String myValue;

		public String getLanguage() {
			return myLanguage;
		}

		public ConceptDesignation setLanguage(String theLanguage) {
			myLanguage = theLanguage;
			return this;
		}

		public String getUseSystem() {
			return myUseSystem;
		}

		public ConceptDesignation setUseSystem(String theUseSystem) {
			myUseSystem = theUseSystem;
			return this;
		}

		public String getUseCode() {
			return myUseCode;
		}

		public ConceptDesignation setUseCode(String theUseCode) {
			myUseCode = theUseCode;
			return this;
		}

		public String getUseDisplay() {
			return myUseDisplay;
		}

		public ConceptDesignation setUseDisplay(String theUseDisplay) {
			myUseDisplay = theUseDisplay;
			return this;
		}

		public String getValue() {
			return myValue;
		}

		public ConceptDesignation setValue(String theValue) {
			myValue = theValue;
			return this;
		}
	}

	abstract class BaseConceptProperty {
		private final String myPropertyName;

		/**
		 * Constructor
		 */
		protected BaseConceptProperty(String thePropertyName) {
			myPropertyName = thePropertyName;
		}

		public String getPropertyName() {
			return myPropertyName;
		}

		public abstract String getType();
	}

	// The reason these cannot be declared within an enum is because a Remote Terminology Service
	// can support arbitrary types. We do not restrict against the types in the spec.
	// Some of the types in the spec are not yet implemented as well.
	// @see https://github.com/hapifhir/hapi-fhir/issues/5700
	String TYPE_CODE = "code";
	String TYPE_INTEGER = "integer";
	String TYPE_DECIMAL = "decimal";
	String TYPE_DATETIME = "dateTime";
	String TYPE_STRING = "string";
	String TYPE_BOOLEAN = "boolean";
	String TYPE_CODING = "Coding";
	String TYPE_GROUP = "group";

	class StringConceptProperty extends BaseConceptProperty {
		private final String myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public StringConceptProperty(String theName, String theValue) {
			super(theName);
			myValue = theValue;
		}

		public String getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_STRING;
		}
	}

	class IntegerConceptProperty extends BaseConceptProperty {
		private final Integer myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public IntegerConceptProperty(String theName, Integer theValue) {
			super(theName);
			myValue = theValue;
		}

		public Integer getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_INTEGER;
		}
	}

	class DecimalConceptProperty extends BaseConceptProperty {
		private final BigDecimal myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public DecimalConceptProperty(String theName, BigDecimal theValue) {
			super(theName);
			myValue = theValue;
		}

		public BigDecimal getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_DECIMAL;
		}
	}

	class DateTimeConceptProperty extends BaseConceptProperty {
		private final String myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public DateTimeConceptProperty(String theName, String theValue) {
			super(theName);
			myValue = theValue;
		}

		public String getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_DATETIME;
		}
	}

	class CodeConceptProperty extends BaseConceptProperty {
		private final String myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public CodeConceptProperty(String theName, String theValue) {
			super(theName);
			myValue = theValue;
		}

		public String getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_CODE;
		}
	}

	class BooleanConceptProperty extends BaseConceptProperty {
		private final boolean myValue;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public BooleanConceptProperty(String theName, boolean theValue) {
			super(theName);
			myValue = theValue;
		}

		public boolean getValue() {
			return myValue;
		}

		@Override
		public String getType() {
			return TYPE_BOOLEAN;
		}
	}

	class CodingConceptProperty extends BaseConceptProperty {
		private final String myCode;
		private final String myCodeSystem;
		private final String myDisplay;

		/**
		 * Constructor
		 *
		 * @param theName The name
		 */
		public CodingConceptProperty(String theName, String theCodeSystem, String theCode, String theDisplay) {
			super(theName);
			myCodeSystem = theCodeSystem;
			myCode = theCode;
			myDisplay = theDisplay;
		}

		public String getCode() {
			return myCode;
		}

		public String getCodeSystem() {
			return myCodeSystem;
		}

		public String getDisplay() {
			return myDisplay;
		}

		@Override
		public String getType() {
			return TYPE_CODING;
		}
	}

	class GroupConceptProperty extends BaseConceptProperty {
		public GroupConceptProperty(String thePropertyName) {
			super(thePropertyName);
		}

		private List<BaseConceptProperty> subProperties;

		public BaseConceptProperty addSubProperty(BaseConceptProperty theProperty) {
			if (subProperties == null) {
				subProperties = new ArrayList<>();
			}
			subProperties.add(theProperty);
			return this;
		}

		public List<BaseConceptProperty> getSubProperties() {
			return subProperties != null ? subProperties : Collections.emptyList();
		}

		@Override
		public String getType() {
			return TYPE_GROUP;
		}
	}

	/**
	 * This is a hapi-fhir internal version agnostic object holding information about the validation result.
	 * An alternative (which requires significant refactoring) would be to use org.hl7.fhir.r5.terminologies.utilities.ValidationResult.
	 */
	class CodeValidationResult {
		public static final String SOURCE_DETAILS = "sourceDetails";
		public static final String RESULT = "result";
		public static final String MESSAGE = "message";
		public static final String DISPLAY = "display";
		/**
		 * The {@code $validate-code} output parameter naming a code system the server did not support, as the HL7
		 * terminology ecosystem IG defines it
		 */
		public static final String CAUSED_BY_UNKNOWN_SYSTEM = "x-caused-by-unknown-system";

		private String myCode;
		private String myMessage;
		private IssueSeverity mySeverity;
		private String myCodeSystemName;
		private String myCodeSystemVersion;
		private List<BaseConceptProperty> myProperties;
		private String myDisplay;
		private String mySourceDetails;
		/**
		 * If the code cannot be determined to be valid or not, this will be set false.
		 */
		private boolean myIsCodeDeterminable = true;

		private List<CodeValidationIssue> myIssues;
		private Set<String> myUnknownSystems;

		public CodeValidationResult() {
			super();
		}

		/**
		 * This field may contain information about what the source of the
		 * validation information was.
		 */
		public String getSourceDetails() {
			return mySourceDetails;
		}

		/**
		 * This field may contain information about what the source of the
		 * validation information was.
		 */
		public CodeValidationResult setSourceDetails(String theSourceDetails) {
			mySourceDetails = theSourceDetails;
			return this;
		}

		/**
		 * Returns true if and only if the code can be determined.
		 * This is to help distinguish between an invalid code
		 * and a code that may or may not be valid, but the responding server
		 * didn't respond as expected.
		 */
		public boolean isCodeDeterminable() {
			return myIsCodeDeterminable;
		}

		public CodeValidationResult setCodeDeterminable(boolean theCodeDeterminable) {
			myIsCodeDeterminable = theCodeDeterminable;
			return this;
		}

		public String getDisplay() {
			return myDisplay;
		}

		public CodeValidationResult setDisplay(String theDisplay) {
			myDisplay = theDisplay;
			return this;
		}

		public String getCode() {
			return myCode;
		}

		public CodeValidationResult setCode(String theCode) {
			myCode = theCode;
			return this;
		}

		public String getCodeSystemName() {
			return myCodeSystemName;
		}

		public CodeValidationResult setCodeSystemName(String theCodeSystemName) {
			myCodeSystemName = theCodeSystemName;
			return this;
		}

		public String getCodeSystemVersion() {
			return myCodeSystemVersion;
		}

		public CodeValidationResult setCodeSystemVersion(String theCodeSystemVersion) {
			myCodeSystemVersion = theCodeSystemVersion;
			return this;
		}

		public String getMessage() {
			return myMessage;
		}

		public CodeValidationResult setMessage(String theMessage) {
			myMessage = theMessage;
			return this;
		}

		public List<BaseConceptProperty> getProperties() {
			return myProperties;
		}

		public void setProperties(List<BaseConceptProperty> theProperties) {
			myProperties = theProperties;
		}

		public IssueSeverity getSeverity() {
			return mySeverity;
		}

		public CodeValidationResult setSeverity(IssueSeverity theSeverity) {
			mySeverity = theSeverity;
			return this;
		}

		/**
		 * @deprecated Please use method {@link #getIssues()} instead.
		 */
		@Deprecated(since = "7.4.6")
		public List<CodeValidationIssue> getCodeValidationIssues() {
			return getIssues();
		}

		/**
		 * @deprecated Please use method {@link #setIssues(List)} instead.
		 */
		@Deprecated(since = "7.4.6")
		public CodeValidationResult setCodeValidationIssues(List<CodeValidationIssue> theCodeValidationIssues) {
			return setIssues(theCodeValidationIssues);
		}

		/**
		 * @deprecated Please use method {@link #addIssue(CodeValidationIssue)} instead.
		 */
		@Deprecated(since = "7.4.6")
		public CodeValidationResult addCodeValidationIssue(CodeValidationIssue theCodeValidationIssue) {
			getCodeValidationIssues().add(theCodeValidationIssue);
			return this;
		}

		public List<CodeValidationIssue> getIssues() {
			if (myIssues == null) {
				myIssues = new ArrayList<>();
			}
			return myIssues;
		}

		public CodeValidationResult setIssues(List<CodeValidationIssue> theIssues) {
			myIssues = new ArrayList<>(theIssues);
			return this;
		}

		public CodeValidationResult addIssue(CodeValidationIssue theCodeValidationIssue) {
			getIssues().add(theCodeValidationIssue);
			return this;
		}

		/**
		 * The code systems this result could not be reached for because no module supports them, each as a
		 * canonical URL carrying the version that was asked for, if any ({@literal system|version}), in the order they
		 * were added. Empty when the code systems involved were all understood.
		 *
		 * @return the canonicals, never {@literal null}
		 */
		// Created by Claude Opus 5.5
		@Nonnull
		public Set<String> getUnknownSystems() {
			if (myUnknownSystems == null) {
				myUnknownSystems = new LinkedHashSet<>();
			}
			return myUnknownSystems;
		}

		/**
		 * Records a code system this result could not be reached for, see {@link #getUnknownSystems()}.
		 *
		 * @param theCanonical the code system canonical URL, with {@literal |version} when a version was asked for
		 * @return this result
		 */
		// Created by Claude Opus 5.5
		@Nonnull
		public CodeValidationResult addUnknownSystem(@Nonnull String theCanonical) {
			getUnknownSystems().add(theCanonical);
			return this;
		}

		/**
		 * Copies this result. The copy has its own issue and property lists and unknown system set, so they can be changed
		 * without changing this result; the elements in them are shared.
		 *
		 * @return the copy
		 * @since 8.14.0
		 */
		// Created by Claude Opus 5.5
		@Nonnull
		public CodeValidationResult copy() {
			CodeValidationResult retVal = new CodeValidationResult()
					.setCode(myCode)
					.setDisplay(myDisplay)
					.setCodeSystemName(myCodeSystemName)
					.setCodeSystemVersion(myCodeSystemVersion)
					.setMessage(myMessage)
					.setSeverity(mySeverity)
					.setSourceDetails(mySourceDetails);
			if (myIssues != null) {
				retVal.setIssues(myIssues);
			}
			if (myProperties != null) {
				retVal.setProperties(new ArrayList<>(myProperties));
			}
			if (myUnknownSystems != null) {
				retVal.myUnknownSystems = new LinkedHashSet<>(myUnknownSystems);
			}
			retVal.setCodeDeterminable(myIsCodeDeterminable);
			return retVal;
		}

		public boolean isOk() {
			return isNotBlank(myCode);
		}

		public LookupCodeResult asLookupCodeResult(String theSearchedForSystem, String theSearchedForCode) {
			LookupCodeResult retVal = new LookupCodeResult();
			retVal.setSearchedForSystem(theSearchedForSystem);
			retVal.setSearchedForCode(theSearchedForCode);
			if (isOk()) {
				retVal.setFound(true);
				retVal.setCodeDisplay(myDisplay);
				retVal.setCodeSystemDisplayName(getCodeSystemName());
				retVal.setCodeSystemVersion(getCodeSystemVersion());
			}
			return retVal;
		}

		/**
		 * Convenience method that returns {@link #getSeverity()} as an IssueSeverity code string
		 */
		public String getSeverityCode() {
			String retVal = null;
			if (getSeverity() != null) {
				retVal = getSeverity().getCode();
			}
			return retVal;
		}

		/**
		 * Sets an issue severity using a severity code. Please use method {@link #setSeverity(IssueSeverity)} instead.
		 * @param theSeverityCode the code
		 * @return the current {@link CodeValidationResult} instance
		 */
		@Deprecated(since = "7.4.6")
		public CodeValidationResult setSeverityCode(@Nonnull String theSeverityCode) {
			setSeverity(IssueSeverity.fromCode(theSeverityCode));
			return this;
		}

		public IBaseParameters toParameters(FhirContext theContext) {
			IBaseParameters retVal = ParametersUtil.newInstance(theContext);

			ParametersUtil.addParameterToParametersBoolean(theContext, retVal, RESULT, isOk());
			if (isNotBlank(getMessage())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, MESSAGE, getMessage());
			}
			if (isNotBlank(getDisplay())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, DISPLAY, getDisplay());
			}
			if (isNotBlank(getSourceDetails())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, SOURCE_DETAILS, getSourceDetails());
			}
			// canonical arrived in R4; earlier versions carry the same URL as a uri
			String unknownSystemType =
					theContext.getVersion().getVersion().isEqualOrNewerThan(FhirVersionEnum.R4) ? "canonical" : "uri";
			for (String next : getUnknownSystems()) {
				ParametersUtil.addParameterToParameters(
						theContext, retVal, CAUSED_BY_UNKNOWN_SYSTEM, unknownSystemType, next);
			}
			/*
			should translate issues as well, except that is version specific code, so it requires more refactoring
			or replace the current class with org.hl7.fhir.r5.terminologies.utilities.ValidationResult
			@see VersionSpecificWorkerContextWrapper#getIssuesForCodeValidation
			*/

			return retVal;
		}
	}

	class ValueSetExpansionOutcome {

		private final IBaseResource myValueSet;
		private final String myError;

		private final boolean myErrorIsFromServer;

		public ValueSetExpansionOutcome(String theError, boolean theErrorIsFromServer) {
			myValueSet = null;
			myError = theError;
			myErrorIsFromServer = theErrorIsFromServer;
		}

		public ValueSetExpansionOutcome(IBaseResource theValueSet) {
			myValueSet = theValueSet;
			myError = null;
			myErrorIsFromServer = false;
		}

		public String getError() {
			return myError;
		}

		public IBaseResource getValueSet() {
			return myValueSet;
		}

		public boolean getErrorIsFromServer() {
			return myErrorIsFromServer;
		}
	}

	class LookupCodeResult {

		private String myCodeDisplay;
		private boolean myCodeIsAbstract;
		private String myCodeSystemDisplayName;
		private String myCodeSystemVersion;
		private boolean myFound;
		private String mySearchedForCode;
		private String mySearchedForSystem;
		private List<BaseConceptProperty> myProperties;
		private List<ConceptDesignation> myDesignations;
		private String myErrorMessage;

		/**
		 * Constructor
		 */
		public LookupCodeResult() {
			super();
		}

		public List<BaseConceptProperty> getProperties() {
			if (myProperties == null) {
				myProperties = new ArrayList<>();
			}
			return myProperties;
		}

		public void setProperties(List<BaseConceptProperty> theProperties) {
			myProperties = theProperties;
		}

		@Nonnull
		public List<ConceptDesignation> getDesignations() {
			if (myDesignations == null) {
				myDesignations = new ArrayList<>();
			}
			return myDesignations;
		}

		public String getCodeDisplay() {
			return myCodeDisplay;
		}

		public void setCodeDisplay(String theCodeDisplay) {
			myCodeDisplay = theCodeDisplay;
		}

		public String getCodeSystemDisplayName() {
			return myCodeSystemDisplayName;
		}

		public void setCodeSystemDisplayName(String theCodeSystemDisplayName) {
			myCodeSystemDisplayName = theCodeSystemDisplayName;
		}

		public String getCodeSystemVersion() {
			return myCodeSystemVersion;
		}

		public void setCodeSystemVersion(String theCodeSystemVersion) {
			myCodeSystemVersion = theCodeSystemVersion;
		}

		public String getSearchedForCode() {
			return mySearchedForCode;
		}

		public LookupCodeResult setSearchedForCode(String theSearchedForCode) {
			mySearchedForCode = theSearchedForCode;
			return this;
		}

		public String getSearchedForSystem() {
			return mySearchedForSystem;
		}

		public LookupCodeResult setSearchedForSystem(String theSearchedForSystem) {
			mySearchedForSystem = theSearchedForSystem;
			return this;
		}

		public boolean isCodeIsAbstract() {
			return myCodeIsAbstract;
		}

		public void setCodeIsAbstract(boolean theCodeIsAbstract) {
			myCodeIsAbstract = theCodeIsAbstract;
		}

		public boolean isFound() {
			return myFound;
		}

		public LookupCodeResult setFound(boolean theFound) {
			myFound = theFound;
			return this;
		}

		public void throwNotFoundIfAppropriate() {
			if (!isFound()) {
				throw new ResourceNotFoundException(Msg.code(1738) + "Unable to find code[" + getSearchedForCode()
						+ "] in system[" + getSearchedForSystem() + "]");
			}
		}

		/**
		 * Converts the current LookupCodeResult instance into a IBaseParameters instance which is returned
		 * to the client of the $lookup operation.
		 * @param theContext the FHIR context used for running the operation
		 * @param thePropertyNamesToFilter the properties which are passed as parameter to filter the result.
		 * @return the output for the lookup operation.
		 */
		public IBaseParameters toParameters(
				FhirContext theContext, List<? extends IPrimitiveType<String>> thePropertyNamesToFilter) {

			IBaseParameters retVal = ParametersUtil.newInstance(theContext);
			if (isNotBlank(getCodeSystemDisplayName())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, "name", getCodeSystemDisplayName());
			}
			if (isNotBlank(getCodeSystemVersion())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, "version", getCodeSystemVersion());
			}
			if (isNotBlank(getCodeDisplay())) {
				ParametersUtil.addParameterToParametersString(theContext, retVal, "display", getCodeDisplay());
			}
			ParametersUtil.addParameterToParametersBoolean(theContext, retVal, "abstract", isCodeIsAbstract());

			if (myProperties != null) {

				final List<BaseConceptProperty> propertiesToReturn;
				if (thePropertyNamesToFilter != null && !thePropertyNamesToFilter.isEmpty()) {
					// TODO MM: The logic to filter of properties could actually be moved to the lookupCode provider.
					// That is where the rest of the lookupCode input parameter handling is done.
					// This was left as is for now but can be done with next opportunity.
					Set<String> propertyNameList = thePropertyNamesToFilter.stream()
							.map(IPrimitiveType::getValueAsString)
							.collect(Collectors.toSet());
					propertiesToReturn = myProperties.stream()
							.filter(p -> propertyNameList.contains(p.getPropertyName()))
							.collect(Collectors.toList());
				} else {
					propertiesToReturn = myProperties;
				}

				for (BaseConceptProperty next : propertiesToReturn) {
					IBase property = ParametersUtil.addParameterToParameters(theContext, retVal, "property");
					populateProperty(theContext, property, next);
				}
			}

			if (myDesignations != null) {
				for (ConceptDesignation next : myDesignations) {
					IBase property = ParametersUtil.addParameterToParameters(theContext, retVal, "designation");
					ParametersUtil.addPartCode(theContext, property, "language", next.getLanguage());
					ParametersUtil.addPartCoding(
							theContext, property, "use", next.getUseSystem(), next.getUseCode(), next.getUseDisplay());
					ParametersUtil.addPartString(theContext, property, "value", next.getValue());
				}
			}

			return retVal;
		}

		private void populateProperty(
				FhirContext theContext, IBase theProperty, BaseConceptProperty theConceptProperty) {
			ParametersUtil.addPartCode(theContext, theProperty, "code", theConceptProperty.getPropertyName());
			String propertyType = theConceptProperty.getType();
			switch (propertyType) {
				case TYPE_DECIMAL:
					DecimalConceptProperty decimalConceptProperty = (DecimalConceptProperty) theConceptProperty;
					if (decimalConceptProperty.getValue() != null) {
						ParametersUtil.addPartDecimal(
								theContext,
								theProperty,
								"value",
								decimalConceptProperty.getValue().doubleValue());
					}
					break;
				case TYPE_DATETIME:
					DateTimeConceptProperty dateTimeConceptProperty = (DateTimeConceptProperty) theConceptProperty;
					ParametersUtil.addPartPrimitive(
							theContext, theProperty, "value", "dateTime", dateTimeConceptProperty.getValue());
					break;
				case TYPE_INTEGER:
					IntegerConceptProperty integerConceptProperty = (IntegerConceptProperty) theConceptProperty;
					ParametersUtil.addPartInteger(theContext, theProperty, "value", integerConceptProperty.getValue());
					break;
				case TYPE_CODE:
					CodeConceptProperty codeConceptProperty = (CodeConceptProperty) theConceptProperty;
					ParametersUtil.addPartCode(theContext, theProperty, "value", codeConceptProperty.getValue());
					break;
				case TYPE_STRING:
					StringConceptProperty stringConceptProperty = (StringConceptProperty) theConceptProperty;
					ParametersUtil.addPartString(theContext, theProperty, "value", stringConceptProperty.getValue());
					break;
				case TYPE_BOOLEAN:
					BooleanConceptProperty booleanConceptProperty = (BooleanConceptProperty) theConceptProperty;
					ParametersUtil.addPartBoolean(theContext, theProperty, "value", booleanConceptProperty.getValue());
					break;
				case TYPE_CODING:
					CodingConceptProperty codingConceptProperty = (CodingConceptProperty) theConceptProperty;
					ParametersUtil.addPartCoding(
							theContext,
							theProperty,
							"value",
							codingConceptProperty.getCodeSystem(),
							codingConceptProperty.getCode(),
							codingConceptProperty.getDisplay());
					break;
				case TYPE_GROUP:
					GroupConceptProperty groupConceptProperty = (GroupConceptProperty) theConceptProperty;
					if (groupConceptProperty.getSubProperties().isEmpty()) {
						break;
					}
					groupConceptProperty.getSubProperties().forEach(p -> {
						IBase subProperty = ParametersUtil.addPart(theContext, theProperty, "subproperty", null);
						populateProperty(theContext, subProperty, p);
					});
					break;
				default:
					throw new IllegalStateException(
							Msg.code(1739) + "Don't know how to handle " + theConceptProperty.getClass());
			}
		}

		public LookupCodeResult setErrorMessage(String theErrorMessage) {
			myErrorMessage = theErrorMessage;
			return this;
		}

		public String getErrorMessage() {
			return myErrorMessage;
		}

		public static LookupCodeResult notFound(String theSearchedForSystem, String theSearchedForCode) {
			return new LookupCodeResult()
					.setFound(false)
					.setSearchedForSystem(theSearchedForSystem)
					.setSearchedForCode(theSearchedForCode);
		}
	}

	class TranslateCodeRequest {
		private final String myTargetSystemUrl;
		private final String myConceptMapUrl;
		private final String myConceptMapVersion;
		private final String mySourceValueSetUrl;
		private final String myTargetValueSetUrl;
		private final IIdType myResourceId;
		private final boolean myReverse;
		private final List<IBaseCoding> myCodings;

		public TranslateCodeRequest(List<IBaseCoding> theCodings, String theTargetSystemUrl) {
			myCodings = theCodings;
			myTargetSystemUrl = theTargetSystemUrl;
			myConceptMapUrl = null;
			myConceptMapVersion = null;
			mySourceValueSetUrl = null;
			myTargetValueSetUrl = null;
			myResourceId = null;
			myReverse = false;
		}

		public TranslateCodeRequest(
				List<IBaseCoding> theCodings,
				String theTargetSystemUrl,
				String theConceptMapUrl,
				String theConceptMapVersion,
				String theSourceValueSetUrl,
				String theTargetValueSetUrl,
				IIdType theResourceId,
				boolean theReverse) {
			myCodings = theCodings;
			myTargetSystemUrl = theTargetSystemUrl;
			myConceptMapUrl = theConceptMapUrl;
			myConceptMapVersion = theConceptMapVersion;
			mySourceValueSetUrl = theSourceValueSetUrl;
			myTargetValueSetUrl = theTargetValueSetUrl;
			myResourceId = theResourceId;
			myReverse = theReverse;
		}

		@Override
		public boolean equals(Object theO) {
			if (this == theO) {
				return true;
			}

			if (theO == null || getClass() != theO.getClass()) {
				return false;
			}

			TranslateCodeRequest that = (TranslateCodeRequest) theO;

			return new EqualsBuilder()
					.append(CodingEqualsAdapter.fromList(myCodings), CodingEqualsAdapter.fromList(that.myCodings))
					.append(myTargetSystemUrl, that.myTargetSystemUrl)
					.append(myConceptMapUrl, that.myConceptMapUrl)
					.append(myConceptMapVersion, that.myConceptMapVersion)
					.append(mySourceValueSetUrl, that.mySourceValueSetUrl)
					.append(myTargetValueSetUrl, that.myTargetValueSetUrl)
					.append(myResourceId, that.myResourceId)
					.append(myReverse, that.myReverse)
					.isEquals();
		}

		@Override
		public int hashCode() {
			return new HashCodeBuilder(17, 37)
					.append(CodingEqualsAdapter.fromList(myCodings))
					.append(myTargetSystemUrl)
					.append(myConceptMapUrl)
					.append(myConceptMapVersion)
					.append(mySourceValueSetUrl)
					.append(myTargetValueSetUrl)
					.append(myResourceId)
					.append(myReverse)
					.toHashCode();
		}

		public List<IBaseCoding> getCodings() {
			return myCodings;
		}

		public String getTargetSystemUrl() {
			return myTargetSystemUrl;
		}

		public String getConceptMapUrl() {
			return myConceptMapUrl;
		}

		public String getConceptMapVersion() {
			return myConceptMapVersion;
		}

		public String getSourceValueSetUrl() {
			return mySourceValueSetUrl;
		}

		public String getTargetValueSetUrl() {
			return myTargetValueSetUrl;
		}

		public IIdType getResourceId() {
			return myResourceId;
		}

		public boolean isReverse() {
			return myReverse;
		}

		@Override
		public String toString() {
			return new ToStringBuilder(this)
					.append("sourceValueSetUrl", mySourceValueSetUrl)
					.append("targetSystemUrl", myTargetSystemUrl)
					.append("targetValueSetUrl", myTargetValueSetUrl)
					.append("reverse", myReverse)
					.toString();
		}

		/**
		 * Adapter class that provides semantic equality comparison for {@link IBaseCoding} instances in the context
		 * of TranslateCodeRequests.
		 * <p>
		 * This adapter is used to compare codings based on their semantic content (system, code, and version)
		 * rather than object identity. This is essential for proper cache key comparison.
		 * </p>
		 * <p>
		 * The display value is intentionally excluded from equality comparison as it is not semantically
		 * significant for code translation operations.
		 * </p>
		 */
		private static class CodingEqualsAdapter {
			private final IBaseCoding myCoding;

			CodingEqualsAdapter(IBaseCoding theCoding) {
				myCoding = theCoding;
			}

			@Override
			public int hashCode() {
				return new HashCodeBuilder(17, 37)
						.append(myCoding.getSystem())
						.append(myCoding.getCode())
						.append(myCoding.getVersion())
						.toHashCode();
			}

			@Override
			public boolean equals(Object theO) {

				if (this == theO) {
					return true;
				}

				if (theO == null || getClass() != theO.getClass()) {
					return false;
				}

				CodingEqualsAdapter that = (CodingEqualsAdapter) theO;
				return new EqualsBuilder()
						.append(myCoding.getSystem(), that.myCoding.getSystem())
						.append(myCoding.getCode(), that.myCoding.getCode())
						.append(myCoding.getVersion(), that.myCoding.getVersion())
						.isEquals();
			}

			static List<CodingEqualsAdapter> fromList(List<IBaseCoding> theList) {
				return theList.stream().map(CodingEqualsAdapter::new).toList();
			}
		}
	}

	/**
	 * When validating a CodeableConcept containing multiple codings, this method can be used to control whether
	 * the validator requires all codings in the CodeableConcept to be valid in order to consider the
	 * CodeableConcept valid.
	 * <p>
	 * See VersionSpecificWorkerContextWrapper#validateCode in hapi-fhir-validation, and the refer to the values below
	 * for the behaviour associated with each value.
	 * </p>
	 * <p>
	 *   <ul>
	 *     <li>If <code>false</code> (default setting) the validation for codings will return a positive result only if
	 *     ALL codings are valid.</li>
	 * 	   <li>If <code>true</code> the validation for codings will return a positive result if ANY codings are valid.
	 * 	   </li>
	 * 	  </ul>
	 * </p>
	 * @return true or false depending on the desired coding validation behaviour.
	 */
	default boolean isCodeableConceptValidationSuccessfulIfNotAllCodingsAreValid() {
		return false;
	}
}
