package ca.uhn.fhir.jpa.test.config;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

// Created by claude-opus-5-5
class TestElasticsearchContainerHelperTest {

	@Test
	void elasticsearchVersion_withoutProperty_usesDefault() {
		// execute
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(new Properties());

		// verify
		assertThat(version).isEqualTo(TestElasticsearchContainerHelper.DEFAULT_ELASTICSEARCH_VERSION);
	}

	@Test
	void elasticsearchVersion_withProperty_usesProperty() {
		// setup
		Properties properties = new Properties();
		properties.setProperty(TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION_PROPERTY, "9.2.8");

		// execute
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(properties);

		// verify
		assertThat(version).isEqualTo("9.2.8");
	}

	@Test
	void elasticsearchVersion_withBlankProperty_usesDefault() {
		// setup
		Properties properties = new Properties();
		properties.setProperty(TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION_PROPERTY, " ");

		// execute
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(properties);

		// verify
		assertThat(version).isEqualTo(TestElasticsearchContainerHelper.DEFAULT_ELASTICSEARCH_VERSION);
	}

	@Test
	void elasticsearchImage_usesResolvedVersion() {
		// verify
		assertThat(TestElasticsearchContainerHelper.ELASTICSEARCH_IMAGE)
				.isEqualTo("docker.elastic.co/elasticsearch/elasticsearch:"
						+ TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION);
	}
}
