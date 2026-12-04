package ca.uhn.fhir.mdm.rules.config;

import ca.uhn.fhir.mdm.api.IMdmSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Created by claude-opus-5-5
class MdmSettingsTest {

	private final MdmSettings mySettings = new MdmSettings(null);

	@Test
	void testSyncMdmClearMaxLinkCount_hasDefault() {
		assertThat(mySettings.getSyncMdmClearMaxLinkCount()).isEqualTo(IMdmSettings.DEFAULT_SYNC_MDM_CLEAR_MAX_LINK_COUNT);
	}

	@Test
	void testSyncMdmClearMaxLinkCount_isConfigurable() {
		mySettings.setSyncMdmClearMaxLinkCount(25);

		assertThat(mySettings.getSyncMdmClearMaxLinkCount()).isEqualTo(25);
	}

	@ParameterizedTest
	@ValueSource(ints = {0, -1})
	void testSyncMdmClearMaxLinkCount_mustBePositive(int theCount) {
		assertThatThrownBy(() -> mySettings.setSyncMdmClearMaxLinkCount(theCount))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("HAPI-3093");
		assertThat(mySettings.getSyncMdmClearMaxLinkCount()).isEqualTo(IMdmSettings.DEFAULT_SYNC_MDM_CLEAR_MAX_LINK_COUNT);
	}
}
