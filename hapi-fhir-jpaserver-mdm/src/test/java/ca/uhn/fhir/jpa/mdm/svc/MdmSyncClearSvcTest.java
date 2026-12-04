package ca.uhn.fhir.jpa.mdm.svc;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

// Created by claude-opus-5-5
class MdmSyncClearSvcTest {

	@ParameterizedTest
	@CsvSource({
		"0, 0",
		"30, 30",
		"300, 300",
		"301, 300",
		"100000, 300"
	})
	void testWaitIsCappedAt300Seconds(int theRequestedWait, int theExpectedWait) {
		assertThat(MdmSyncClearSvc.capWaitSeconds(theRequestedWait)).isEqualTo(theExpectedWait);
	}
}
