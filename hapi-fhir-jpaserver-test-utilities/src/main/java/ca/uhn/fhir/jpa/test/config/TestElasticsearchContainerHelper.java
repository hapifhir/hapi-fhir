/*-
 * #%L
 * HAPI FHIR JPA Server Test Utilities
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
package ca.uhn.fhir.jpa.test.config;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.elasticsearch.ElasticsearchContainer;

import java.time.Duration;
import java.util.Properties;

import static java.time.temporal.ChronoUnit.MINUTES;
import static java.util.Objects.requireNonNull;

public class TestElasticsearchContainerHelper {

	private static final Logger ourLog = LoggerFactory.getLogger(TestElasticsearchContainerHelper.class);

	/**
	 * System property that overrides the Elasticsearch version the tests run against,
	 * e.g. {@code -Dhapi.test.elasticsearch.version=9.2.8}.
	 */
	public static final String ELASTICSEARCH_VERSION_PROPERTY = "hapi.test.elasticsearch.version";

	/**
	 * Elasticsearch version the tests run against unless {@link #ELASTICSEARCH_VERSION_PROPERTY} is set.
	 */
	public static final String DEFAULT_ELASTICSEARCH_VERSION = "8.19.26";

	public static final String ELASTICSEARCH_VERSION = elasticsearchVersion(System.getProperties());
	public static final String ELASTICSEARCH_IMAGE = "docker.elastic.co/elasticsearch/elasticsearch:" + ELASTICSEARCH_VERSION;

	/**
	 * @param theProperties the properties to read {@link #ELASTICSEARCH_VERSION_PROPERTY} from
	 * @return the version from {@link #ELASTICSEARCH_VERSION_PROPERTY}, or {@link #DEFAULT_ELASTICSEARCH_VERSION}
	 * 	if it is not set or blank
	 */
	static String elasticsearchVersion(Properties theProperties) {
		String version = theProperties.getProperty(ELASTICSEARCH_VERSION_PROPERTY);
		return StringUtils.isBlank(version) ? DEFAULT_ELASTICSEARCH_VERSION : version.trim();
	}

	public static ElasticsearchContainer getEmbeddedElasticSearch() {
		ourLog.info("Using Elasticsearch image {}", ELASTICSEARCH_IMAGE);

		ElasticsearchContainer elasticsearchContainer = new ElasticsearchContainer(ELASTICSEARCH_IMAGE)
			// the default is 4GB which is too much for our little tests
			.withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
			// turn off security warnings
			.withEnv("xpack.security.enabled", "false")
			// turn off machine learning (we don't need it in tests anyways)
			.withEnv("xpack.ml.enabled", "false")
			// we have some slow runners sometimes.
			.withStartupTimeout(Duration.of(4, MINUTES))
			.withCreateContainerCmdModifier(c -> requireNonNull(c.getHostConfig()).withMemory(1_000_000_000L))
			.withLogConsumer(new Slf4jLogConsumer(ourLog));

		return elasticsearchContainer;
	}

}
