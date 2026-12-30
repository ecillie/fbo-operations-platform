package com.ecillie.fbomanager.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class StatedReasonTests {

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "   ", "\t\n"})
	void aMissingOrBlankReasonIsNone(String reason) {
		assertThat(StatedReason.optional(reason)).isNull();
	}

	@Test
	void aGivenReasonIsStripped() {
		assertThat(StatedReason.optional("  Wing  repair \n")).isEqualTo("Wing  repair");
	}
}
