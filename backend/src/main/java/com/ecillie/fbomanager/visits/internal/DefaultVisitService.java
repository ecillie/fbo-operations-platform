package com.ecillie.fbomanager.visits.internal;

import com.ecillie.fbomanager.aircraft.AircraftResourceAccess;
import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.parking.ParkingResourceAccess;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.persistence.IdempotentCommandExecutor;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import com.ecillie.fbomanager.visits.VisitResourceAccess;
import com.ecillie.fbomanager.visits.VisitService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultVisitService implements VisitService, VisitResourceAccess {

	private static final Duration RETENTION = Duration.ofHours(24);
	private static final String VISIT_TARGET = "AIRCRAFT_VISIT";

	// Allows for a client clock that runs ahead of the server's.
	private static final Duration ACTUAL_TIME_TOLERANCE = Duration.ofMinutes(5);

	// Named as changed in audit events, but their values are never stored.
	private static final Set<String> UNSTORED_AUDIT_VALUES = Set.of("notes");

	private final VisitRepository repository;
	private final AircraftResourceAccess aircraft;
	private final ParkingResourceAccess parking;
	private final IdempotentCommandExecutor idempotency;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultVisitService(VisitRepository repository, AircraftResourceAccess aircraft,
			ParkingResourceAccess parking, IdempotentCommandExecutor idempotency, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.aircraft = aircraft;
		this.parking = parking;
		this.idempotency = idempotency;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_CREATE, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> create(CreateVisit command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		validateEstimatedTimes(command.estimatedArrivalAt(), command.estimatedDepartureAt());
		return this.idempotency.execute("createAircraftVisit", key, command, actor, 201, RETENTION, AircraftVisit.class,
				() -> DomainFailures.translate("VISIT_CONFLICT", () -> {
					this.aircraft.lockActiveAircraft(command.tailNumber());
					AircraftVisit saved = this.repository.save(new AircraftVisit(null, command.tailNumber(), null,
							VisitStatus.EXPECTED, command.estimatedArrivalAt(), null, command.estimatedDepartureAt(),
							null, command.notes(), null));
					record(actor, AuditAction.VISIT_CREATE, Map.of(), saved, null);
					return saved;
				}));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_UPDATE, targetType = VISIT_TARGET)
	@Transactional
	public AircraftVisit update(UpdateVisit command, ActorContext actor) {
		actor.require(Capability.VISITS_WRITE);
		validateEstimatedTimes(command.estimatedArrivalAt(), command.estimatedDepartureAt());
		AircraftVisit visit = lock(command.visitId());
		if (visit.status() == VisitStatus.DEPARTED || visit.status() == VisitStatus.CANCELLED) {
			throw stateConflict(visit, "updated");
		}
		if (command.estimatedArrivalAt().equals(visit.estimatedArrivalAt())
				&& command.estimatedDepartureAt().equals(visit.estimatedDepartureAt())
				&& Objects.equals(command.notes(), visit.notes())) {
			return visit;
		}
		return save(actor, AuditAction.VISIT_UPDATE, visit,
				new AircraftVisit(visit.visitId(), visit.tailNumber(), visit.parkingSpotCode(), visit.status(),
						command.estimatedArrivalAt(), visit.actualArrivalAt(), command.estimatedDepartureAt(),
						visit.actualDepartureAt(), command.notes(), visit.audit()));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_MARK_INBOUND, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> markInbound(long visitId, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		return execute("markAircraftVisitInbound", key, visitId, actor, () -> {
			AircraftVisit visit = lock(visitId);
			requireState(visit, VisitStatus.EXPECTED);
			return save(actor, AuditAction.VISIT_MARK_INBOUND, visit, copy(visit, visit.parkingSpotCode(),
					VisitStatus.INBOUND, visit.actualArrivalAt(), visit.actualDepartureAt()));
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_ARRIVE, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> arrive(ArriveVisit command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		if (command.actualArrivalAt() == null) {
			throw new DomainValidationException("ARRIVAL_TIME_REQUIRED", "An actual arrival time is required.");
		}
		requireNotInFuture(command.actualArrivalAt());
		return execute("arriveAircraftVisit", key, command, actor, () -> {
			this.parking.lockAvailableSpot(command.parkingSpotCode());
			AircraftVisit visit = lock(command.visitId());
			requireState(visit, VisitStatus.INBOUND);
			requireSpotUnoccupied(command.parkingSpotCode(), visit.visitId());
			return place(actor, AuditAction.VISIT_ARRIVE, visit,
					copy(visit, command.parkingSpotCode(), VisitStatus.ON_RAMP, command.actualArrivalAt(), null),
					command.overrideReason());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_ASSIGN_PARKING, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> assignParking(AssignParking command, ActorContext actor,
			IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		return execute("assignAircraftVisitParking", key, command, actor, () -> {
			this.parking.lockAvailableSpot(command.parkingSpotCode());
			AircraftVisit visit = lock(command.visitId());
			requireState(visit, VisitStatus.ON_RAMP);
			if (command.parkingSpotCode().equals(visit.parkingSpotCode())) {
				return visit;
			}
			requireSpotUnoccupied(command.parkingSpotCode(), visit.visitId());
			return place(
					actor, AuditAction.VISIT_ASSIGN_PARKING, visit, copy(visit, command.parkingSpotCode(),
							visit.status(), visit.actualArrivalAt(), visit.actualDepartureAt()),
					command.overrideReason());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_DEPART, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> depart(VisitTransition command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		if (command.occurredAt() == null) {
			throw new DomainValidationException("DEPARTURE_TIME_REQUIRED", "An actual departure time is required.");
		}
		requireNotInFuture(command.occurredAt());
		return execute("departAircraftVisit", key, command, actor, () -> {
			AircraftVisit visit = lock(command.visitId());
			requireState(visit, VisitStatus.ON_RAMP);
			if (visit.actualArrivalAt() != null && command.occurredAt().isBefore(visit.actualArrivalAt())) {
				throw new DomainValidationException("VISIT_TIME_ORDER_INVALID",
						"The departure time cannot precede the arrival time.");
			}
			return save(actor, AuditAction.VISIT_DEPART, visit, copy(visit, visit.parkingSpotCode(),
					VisitStatus.DEPARTED, visit.actualArrivalAt(), command.occurredAt()));
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.VISIT_CANCEL, targetType = VISIT_TARGET)
	@Transactional
	public IdempotentResult<AircraftVisit> cancel(CancelVisit command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.VISITS_WRITE);
		return execute("cancelAircraftVisit", key, command, actor, () -> {
			AircraftVisit visit = lock(command.visitId());
			if (visit.status() != VisitStatus.EXPECTED && visit.status() != VisitStatus.INBOUND) {
				throw stateConflict(visit, "cancelled");
			}
			return save(actor, AuditAction.VISIT_CANCEL, visit,
					copy(visit, null, VisitStatus.CANCELLED, visit.actualArrivalAt(), visit.actualDepartureAt()),
					command.reason());
		});
	}

	@Override
	public void requireRead(ActorContext actor) {
		actor.require(Capability.VISITS_READ);
	}

	@Override
	@Transactional(readOnly = true)
	public VisitDetail detail(long visitId, ActorContext actor) {
		actor.require(Capability.VISITS_READ);
		return this.repository.findDetail(visitId).orElseThrow(() -> notFound(visitId));
	}

	@Override
	@Transactional(readOnly = true)
	public OperationalVisitDetail operationalDetail(long visitId, ActorContext actor) {
		actor.require(Capability.VISITS_READ);
		return this.repository.findOperationalDetail(visitId).orElseThrow(() -> notFound(visitId));
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<VisitDetail> visits(VisitFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.VISITS_READ);
		return this.repository.findOperationalDetails(filter, page);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public AircraftVisit lockActiveVisit(long visitId) {
		AircraftVisit visit = lock(visitId);
		if (visit.status() == VisitStatus.DEPARTED || visit.status() == VisitStatus.CANCELLED) {
			throw new DomainValidationException("VISIT_NOT_ACTIVE", "The aircraft visit is no longer active.",
					Map.of("visitId", Long.toString(visitId)));
		}
		return visit;
	}

	private IdempotentResult<AircraftVisit> execute(String operation, IdempotencyKey key, Object command,
			ActorContext actor, Supplier<AircraftVisit> action) {
		return this.idempotency.execute(operation, key, command, actor, 200, RETENTION, AircraftVisit.class, action);
	}

	// Passing over a preferred spot is an override: it needs its own permission and
	// a reason, which is kept in a record of its own.
	private AircraftVisit place(ActorContext actor, AuditAction action, AircraftVisit previous, AircraftVisit next,
			String overrideReason) {
		String category = this.repository.findDetail(previous.visitId()).orElseThrow(() -> notFound(previous.visitId()))
				.categoryCode();
		boolean override = this.parking.passesOverPreferredSpot(next.parkingSpotCode(), category,
				previous.parkingSpotCode());
		if (override) {
			actor.require(Capability.DISPATCH_OVERRIDE);
			if (overrideReason == null) {
				throw new DomainValidationException("PARKING_OVERRIDE_REASON_REQUIRED",
						"A reason is required to pass over a preferred parking spot.");
			}
		}
		AircraftVisit saved = save(actor, action, previous, next);
		if (override) {
			record(actor, AuditAction.PARKING_OVERRIDE, auditValues(previous), saved, overrideReason);
		}
		return saved;
	}

	private AircraftVisit lock(long visitId) {
		return this.repository.lock(visitId).orElseThrow(() -> notFound(visitId));
	}

	private AircraftVisit save(ActorContext actor, AuditAction action, AircraftVisit previous, AircraftVisit next) {
		return save(actor, action, previous, next, null);
	}

	private AircraftVisit save(ActorContext actor, AuditAction action, AircraftVisit previous, AircraftVisit next,
			String reason) {
		AircraftVisit saved = DomainFailures.translate("VISIT_CONFLICT", () -> this.repository.save(next));
		record(actor, action, auditValues(previous), saved, reason);
		return saved;
	}

	private void record(ActorContext actor, AuditAction action, Map<String, String> previous, AircraftVisit saved,
			String reason) {
		this.auditLog.record(actor, AuditEvent.change(action, this.clock.instant(), VISIT_TARGET,
				Long.toString(saved.visitId()), previous, auditValues(saved), UNSTORED_AUDIT_VALUES, reason));
	}

	// The allowlist of the values an audit event may store.
	private static Map<String, String> auditValues(AircraftVisit visit) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("tailNumber", visit.tailNumber());
		values.put("parkingSpotCode", visit.parkingSpotCode());
		values.put("status", visit.status().name());
		values.put("estimatedArrivalAt", Objects.toString(visit.estimatedArrivalAt(), null));
		values.put("actualArrivalAt", Objects.toString(visit.actualArrivalAt(), null));
		values.put("estimatedDepartureAt", Objects.toString(visit.estimatedDepartureAt(), null));
		values.put("actualDepartureAt", Objects.toString(visit.actualDepartureAt(), null));
		values.put("notes", visit.notes());
		return values;
	}

	private void requireSpotUnoccupied(String spotCode, Long currentVisitId) {
		VisitFilter filter = new VisitFilter(List.of(VisitStatus.ON_RAMP), null, spotCode, null, null);
		RepositoryPageRequest page = new RepositoryPageRequest(0, 1, "visitId", Direction.ASC);
		boolean occupied = this.repository.findOperationalDetails(filter, page).items().stream()
				.anyMatch(detail -> !detail.visit().visitId().equals(currentVisitId));
		if (occupied) {
			throw new DomainConflictException("PARKING_SPOT_OCCUPIED", "The parking spot is already occupied.",
					Map.of("parkingSpotCode", spotCode));
		}
	}

	private static void requireState(AircraftVisit visit, VisitStatus expected) {
		if (visit.status() != expected) {
			throw stateConflict(visit, expected.name());
		}
	}

	private static DomainConflictException stateConflict(AircraftVisit visit, String target) {
		return new DomainConflictException("VISIT_STATE_CONFLICT", "The visit cannot make the requested transition.",
				Map.of("currentStatus", visit.status().name(), "target", target));
	}

	private void requireNotInFuture(Instant actualTime) {
		if (actualTime.isAfter(this.clock.instant().plus(ACTUAL_TIME_TOLERANCE))) {
			throw new DomainValidationException("ACTUAL_TIME_IN_FUTURE",
					"An actual time cannot be more than five minutes in the future.");
		}
	}

	private static void validateEstimatedTimes(Instant arrival, Instant departure) {
		if (arrival == null || departure == null || !arrival.isBefore(departure)) {
			throw new DomainValidationException("VISIT_TIME_ORDER_INVALID",
					"Estimated arrival must precede estimated departure.");
		}
	}

	private static AircraftVisit copy(AircraftVisit visit, String spot, VisitStatus status, Instant arrival,
			Instant departure) {
		return new AircraftVisit(visit.visitId(), visit.tailNumber(), spot, status, visit.estimatedArrivalAt(), arrival,
				visit.estimatedDepartureAt(), departure, visit.notes(), visit.audit());
	}

	private static DomainNotFoundException notFound(long visitId) {
		return new DomainNotFoundException("VISIT_NOT_FOUND", "The aircraft visit was not found.",
				Map.of("visitId", Long.toString(visitId)));
	}

}
