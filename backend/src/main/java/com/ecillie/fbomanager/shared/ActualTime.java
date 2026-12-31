package com.ecillie.fbomanager.shared;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** The rule for a time reported as having happened. */
public final class ActualTime {

	// Allows for a client clock that runs ahead of the server's.
	private static final Duration TOLERANCE = Duration.ofMinutes(5);

	private ActualTime() {
	}

	public static void requireNotInFuture(Instant actualTime, Clock clock) {
		if (actualTime.isAfter(clock.instant().plus(TOLERANCE))) {
			throw new DomainValidationException("ACTUAL_TIME_IN_FUTURE",
					"An actual time cannot be more than five minutes in the future.");
		}
	}
}
