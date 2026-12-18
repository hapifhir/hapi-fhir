package ca.uhn.fhir.jpa.entity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

// Created by Claude Fable 5.2
class TermConceptPropertyBinderTest {

	/**
	 * Existing indexes hold these names, so changing one would require a reindex
	 */
	@ParameterizedTest
	@ValueSource(strings = {"status", "EXTERNAL_COPYRIGHT_NOTICE", "a%2Eb", "a:b", "a/b#c", "a b"})
	void toIndexFieldName_codeWithoutDot_addsOnlyThePrefix(String thePropertyCode) {
		assertThat(TermConceptPropertyBinder.toIndexFieldName(thePropertyCode)).isEqualTo("P:" + thePropertyCode);
	}

	@Test
	void toIndexFieldName_codeWithDots_replacesEveryDot() {
		assertThat(TermConceptPropertyBinder.toIndexFieldName(".my..status."))
				.isEqualTo("P:\t_my\t_\t_status\t_");
	}

	@Test
	void toIndexFieldName_codeWithTab_doesNotMatchTheFieldNameOfACodeWithADot() {
		assertThat(TermConceptPropertyBinder.toIndexFieldName("my\tstatus"))
				.isNotEqualTo(TermConceptPropertyBinder.toIndexFieldName("my.status"));
		assertThat(TermConceptPropertyBinder.toIndexFieldName("my\t_status"))
				.isNotEqualTo(TermConceptPropertyBinder.toIndexFieldName("my.status"));
		assertThat(TermConceptPropertyBinder.toIndexFieldName("a\t"))
				.isNotEqualTo(TermConceptPropertyBinder.toIndexFieldName("a.."));
	}
}
