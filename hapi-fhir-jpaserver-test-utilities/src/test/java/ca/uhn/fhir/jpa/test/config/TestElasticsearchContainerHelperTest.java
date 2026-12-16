package ca.uhn.fhir.jpa.test.config;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

// Created by claude-opus-5-5
class TestElasticsearchContainerHelperTest {

	@Test
	void elasticsearchVersion_withoutProperty_usesDefault() {
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(new Properties());
		assertThat(version).isEqualTo(TestElasticsearchContainerHelper.DEFAULT_ELASTICSEARCH_VERSION);
	}

	@Test
	void elasticsearchVersion_withProperty_usesProperty() {
		Properties properties = new Properties();
		properties.setProperty(TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION_PROPERTY, "9.2.8");
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(properties);
		assertThat(version).isEqualTo("9.2.8");
	}

	@Test
	void elasticsearchVersion_withBlankProperty_usesDefault() {
		Properties properties = new Properties();
		properties.setProperty(TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION_PROPERTY, " ");
		String version = TestElasticsearchContainerHelper.elasticsearchVersion(properties);
		assertThat(version).isEqualTo(TestElasticsearchContainerHelper.DEFAULT_ELASTICSEARCH_VERSION);
	}

	@Test
	void elasticsearchImage_usesResolvedVersion() {
		assertThat(TestElasticsearchContainerHelper.ELASTICSEARCH_IMAGE)
				.isEqualTo("docker.elastic.co/elasticsearch/elasticsearch:"
						+ TestElasticsearchContainerHelper.ELASTICSEARCH_VERSION);
	}
}
