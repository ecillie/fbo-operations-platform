package com.ecillie.fbomanager.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ActualTimeTests {

	private static final Instant NOW = Instant.parse("2026-01-15T12:00:00Z");
	private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

	@ParameterizedTest
	@ValueSource(longs = {-3600, 0, 299, 300})
	void aTimeUpToFiveMinutesAheadOfTheClockIsAccepted(long secondsAhead) {
		assertThatCode(() -> ActualTime.requireNotInFuture(NOW.plusSeconds(secondsAhead), CLOCK))
				.doesNotThrowAnyException();
	}

	@Test
	void aLaterTimeIsRefused() {
		assertThatThrownBy(() -> ActualTime.requireNotInFuture(NOW.plusSeconds(300).plusNanos(1), CLOCK))
				.isInstanceOfSatisfying(DomainValidationException.class,
						failure -> assertThat(failure.code()).isEqualTo("ACTUAL_TIME_IN_FUTURE"));
	}
}
