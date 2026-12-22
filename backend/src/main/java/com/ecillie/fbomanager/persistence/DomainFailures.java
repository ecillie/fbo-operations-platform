package com.ecillie.fbomanager.persistence;

import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.DomainUnavailableException;
import com.ecillie.fbomanager.shared.DomainUnexpectedException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;

/** Converts persistence categories without exposing SQL or driver text. */
public final class DomainFailures {

	private static final Duration RETRY_AFTER = Duration.ofSeconds(1);

	private static final Map<String, NamedConflict> NAMED_CONFLICTS = Map.of(
			"aircraft_visits_one_active_per_aircraft_uq",
			new NamedConflict("AIRCRAFT_ALREADY_ACTIVE", "The aircraft already has an active visit."),
			"aircraft_visits_one_on_ramp_per_spot_uq",
			new NamedConflict("PARKING_SPOT_OCCUPIED", "The parking spot is no longer available."),
			"tasks_one_in_progress_per_worker_uq",
			new NamedConflict("RESOURCE_UNAVAILABLE", "The requested worker or vehicle is no longer available."),
			"tasks_one_in_progress_per_vehicle_uq",
			new NamedConflict("RESOURCE_UNAVAILABLE", "The requested worker or vehicle is no longer available."),
			"worker_shifts_one_in_progress_per_worker_uq",
			new NamedConflict("WORKER_ALREADY_ON_SHIFT", "The worker already has an active shift."));

	private DomainFailures() {
	}

	/**
	 * Runs a repository write and turns a persistence failure into a domain
	 * failure.
	 */
	public static <T> T translate(String conflictCode, Supplier<T> operation) {
		try {
			return operation.get();
		} catch (PersistenceFailure failure) {
			throw from(failure, conflictCode);
		}
	}

	/**
	 * Converts a persistence failure. A violated unique constraint that the API
	 * contract names gets its own code; any other unique conflict gets
	 * {@code conflictCode}.
	 */
	public static DomainException from(PersistenceFailure failure, String conflictCode) {
		return switch (failure.kind()) {
			case UNIQUE_CONFLICT -> uniqueConflict(failure.constraint(), conflictCode);
			case FOREIGN_KEY_CONFLICT, CHECK_VIOLATION ->
				new DomainValidationException("DOMAIN_RULE_VIOLATION", "The requested change violates a domain rule.");
			case CONCURRENCY_CONFLICT -> new DomainConflictException("CONCURRENT_MODIFICATION",
					"The resource changed concurrently; retry the operation.", Map.of(), true, RETRY_AFTER);
			case DEPENDENCY_UNAVAILABLE -> new DomainUnavailableException("DATABASE_UNAVAILABLE",
					"A required dependency is temporarily unavailable.", null, failure);
			case TIMEOUT -> new DomainUnavailableException("DATABASE_OPERATION_TIMEOUT",
					"The database operation did not complete in time.", null, failure);
			case UNEXPECTED ->
				new DomainUnexpectedException("PERSISTENCE_FAILURE", "The operation could not be completed.", failure);
		};
	}

	private static DomainConflictException uniqueConflict(String constraint, String conflictCode) {
		NamedConflict named = constraint == null ? null : NAMED_CONFLICTS.get(constraint);
		return named == null
				? new DomainConflictException(conflictCode, "The requested change conflicts with current state.")
				: new DomainConflictException(named.code(), named.message());
	}

	private record NamedConflict(String code, String message) {
	}
}
