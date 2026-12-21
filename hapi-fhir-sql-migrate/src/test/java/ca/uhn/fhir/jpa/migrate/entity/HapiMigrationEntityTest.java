package ca.uhn.fhir.jpa.migrate.entity;

import ca.uhn.fhir.util.VersionEnum;
import ca.uhn.fhir.util.VersionUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class HapiMigrationEntityTest {

	/**
	 * A release records itself, also a patch release that already lists later versions in VersionEnum
	 */
	@ParameterizedTest
	@CsvSource({"8.10.0, V8_10_0", "8.10.1, V8_10_1", "8.6.1, V8_6_1"})
	void testInstalledBy_release(String theVersion, String theExpectedInstalledBy) {
		assertThat(HapiMigrationEntity.toInstalledBy(theVersion)).isEqualTo(theExpectedInstalledBy);
	}

	/**
	 * A snapshot, a version that VersionEnum doesn't list, or no version at all records the latest version, as before
	 */
	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"9.1.4-SNAPSHOT", "8.10.99", "(unknown)"})
	void testInstalledBy_versionNotListed(String theVersion) {
		assertThat(HapiMigrationEntity.toInstalledBy(theVersion))
				.isEqualTo(VersionEnum.latestVersion().name());
	}

	@Test
	void testTableCreatedRecord_recordsRunningRelease() {
		try (MockedStatic<VersionUtil> versionUtil = Mockito.mockStatic(VersionUtil.class)) {
			versionUtil.when(VersionUtil::getVersion).thenReturn("8.10.1");

			assertThat(HapiMigrationEntity.tableCreatedRecord().getInstalledBy()).isEqualTo("V8_10_1");
		}
	}
}
