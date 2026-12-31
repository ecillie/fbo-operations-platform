package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.persistence.IdempotentCommandExecutor;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.services.ServiceRequestClosed;
import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceTaskRequested;
import com.ecillie.fbomanager.services.ServiceWorkflow;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.ActualTime;
import com.ecillie.fbomanager.shared.AirportTime;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.StatedReason;
import com.ecillie.fbomanager.visits.VisitResourceAccess;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultServiceRequestService implements ServiceRequestService, ServiceWorkflow {

	private static final Duration RETENTION = Duration.ofHours(24);
	private static final String REQUEST_TARGET = "SERVICE_REQUEST";

	// Named as changed in audit events, but their values are never stored.
	private static final Set<String> UNSTORED_AUDIT_VALUES = Set.of("notes");

	private final ServiceRepository repository;
	private final ServiceTypeRepository types;
	private final VisitResourceAccess visits;
	private final IdempotentCommandExecutor idempotency;
	private final ApplicationEventPublisher events;
	private final AirportTime time;
	private final AuditLog auditLog;
	private final Clock clock;

	// The commands as the idempotency record compares them.
	private record Completion(long serviceRequestId, Instant actualCompletionAt) {
	}

	private record Cancellation(long serviceRequestId, String reason) {
	}

	public DefaultServiceRequestService(ServiceRepository repository, ServiceTypeRepository types,
			VisitResourceAccess visits, IdempotentCommandExecutor idempotency, ApplicationEventPublisher events,
			AirportTime time, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.types = types;
		this.visits = visits;
		this.idempotency = idempotency;
		this.events = events;
		this.time = time;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_REQUEST_CREATE, targetType = REQUEST_TARGET)
	@Transactional
	public IdempotentResult<ServiceRequest> create(CreateServiceRequest command, ActorContext actor,
			IdempotencyKey key) {
		actor.require(Capability.SERVICES_WRITE);
		return this.idempotency.execute("createServiceRequest", key, command, actor, 201, RETENTION,
				ServiceRequest.class, () -> DomainFailures.translate("SERVICE_REQUEST_CONFLICT", () -> {
					this.visits.lockUncancelledVisit(command.aircraftVisitId());
					ServiceType type = this.types.findType(command.serviceTypeCode())
							.orElseThrow(() -> new DomainNotFoundException("SERVICE_TYPE_NOT_FOUND",
									"The service type was not found."));
					if (!type.active()) {
						throw new DomainValidationException("SERVICE_TYPE_INACTIVE", "The service type is not active.");
					}
					validate(type, command.fuelTypeCode(), command.requestedQuantity(), command.quantityUnit());
					if (type.fuelService()) {
						checkFuelType(command.aircraftVisitId(), command.fuelTypeCode());
					}
					String unit = quantityUnit(type, command.requestedQuantity(), command.quantityUnit());
					ServiceRequest request = this.repository
							.saveRequest(new ServiceRequest(null, command.aircraftVisitId(), command.serviceTypeCode(),
									command.fuelTypeCode(), ServiceRequestStatus.REQUESTED, command.requestedQuantity(),
									unit, command.notes(), null, null));
					this.events.publishEvent(new ServiceTaskRequested(request.serviceRequestId(),
							request.aircraftVisitId(), type.name(), command.dueAt()));
					return record(actor, AuditAction.SERVICE_REQUEST_CREATE, Map.of(), request);
				}));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_REQUEST_UPDATE, targetType = REQUEST_TARGET)
	@Transactional
	public ServiceRequest update(UpdateServiceRequest command, ActorContext actor) {
		actor.require(Capability.SERVICES_WRITE);
		long id = command.serviceRequestId();
		ServiceRequest request = lockWithVisit(id);
		if (finished(request)) {
			throw editRefused(request, "A completed or cancelled service request cannot be edited.");
		}
		boolean fuelTypeChanged = !Objects.equals(NaturalKey.optionalCode(command.fuelTypeCode()),
				request.fuelTypeCode());
		if (fuelTypeChanged && request.status() == ServiceRequestStatus.IN_PROGRESS) {
			throw editRefused(request, "The fuel type cannot change once the service is in progress.");
		}
		// Only a fuel request can have recorded fuel, and its unit is never defaulted.
		boolean unitChanged = !Objects.equals(NaturalKey.optionalCode(command.quantityUnit()), request.quantityUnit());
		if ((fuelTypeChanged || unitChanged) && this.repository.hasRecordedFuel(id)) {
			throw fuelRecorded(request,
					"The service request has fuel recorded against it, so its fuel type and unit cannot change.");
		}
		ServiceType type = this.types.findType(request.serviceTypeCode()).orElseThrow();
		validate(type, command.fuelTypeCode(), command.requestedQuantity(), command.quantityUnit());
		if (type.fuelService() && fuelTypeChanged) {
			checkFuelType(request.aircraftVisitId(), command.fuelTypeCode());
		}
		String unit = quantityUnit(type, command.requestedQuantity(), command.quantityUnit());
		ServiceRequest edited = new ServiceRequest(id, request.aircraftVisitId(), request.serviceTypeCode(),
				command.fuelTypeCode(), request.status(), command.requestedQuantity(), unit, command.notes(), null,
				request.audit());
		if (sameFields(edited, request)) {
			return request;
		}
		return record(actor, AuditAction.SERVICE_REQUEST_UPDATE, auditValues(request), save(edited));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_REQUEST_START, targetType = REQUEST_TARGET)
	@Transactional
	public IdempotentResult<ServiceRequest> start(long serviceRequestId, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.SERVICES_WRITE);
		return execute("startServiceRequest", serviceRequestId, actor, key, () -> {
			ServiceRequest request = lockWithVisit(serviceRequestId);
			return record(actor, AuditAction.SERVICE_REQUEST_START, auditValues(request),
					transition(request, ServiceRequestStatus.REQUESTED, ServiceRequestStatus.IN_PROGRESS, null));
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_REQUEST_COMPLETE, targetType = REQUEST_TARGET)
	@Transactional
	public IdempotentResult<ServiceRequest> complete(long serviceRequestId, Instant actualCompletionAt,
			ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.SERVICES_WRITE);
		if (actualCompletionAt != null) {
			ActualTime.requireNotInFuture(actualCompletionAt, this.clock);
		}
		Completion command = new Completion(serviceRequestId, actualCompletionAt);
		return execute("completeServiceRequest", command, actor, key, () -> {
			ServiceRequest request = lock(serviceRequestId);
			Instant completedAt = actualCompletionAt == null ? this.time.now() : actualCompletionAt;
			return closed(record(actor, AuditAction.SERVICE_REQUEST_COMPLETE, auditValues(request), transition(request,
					ServiceRequestStatus.IN_PROGRESS, ServiceRequestStatus.COMPLETED, completedAt)));
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_REQUEST_CANCEL, targetType = REQUEST_TARGET)
	@Transactional
	public IdempotentResult<ServiceRequest> cancel(long serviceRequestId, String reason, ActorContext actor,
			IdempotencyKey key) {
		actor.require(Capability.SERVICES_WRITE);
		Cancellation command = new Cancellation(serviceRequestId, StatedReason.optional(reason));
		return execute("cancelServiceRequest", command, actor, key, () -> {
			ServiceRequest request = lock(serviceRequestId);
			requireCancellable(request);
			return closed(record(actor, AuditAction.SERVICE_REQUEST_CANCEL, auditValues(request),
					save(copy(request, ServiceRequestStatus.CANCELLED, null)), command.reason()));
		});
	}

	@Override
	@Transactional(readOnly = true)
	public ServiceRequest request(long serviceRequestId, ActorContext actor) {
		actor.require(Capability.SERVICES_READ);
		return find(serviceRequestId);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<QueuedServiceRequest> requests(ServiceRequestFilter filter, RepositoryPageRequest page,
			ActorContext actor) {
		actor.require(Capability.SERVICES_READ);
		return this.repository.findRequests(filter, page);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<QueuedServiceRequest> visitRequests(ServiceRequestFilter filter, RepositoryPageRequest page,
			ActorContext actor) {
		actor.require(Capability.SERVICES_READ);
		if (filter.aircraftVisitId() == null) {
			throw new IllegalArgumentException("aircraftVisitId must not be null");
		}
		if (!this.repository.visitExists(filter.aircraftVisitId())) {
			throw new DomainNotFoundException("VISIT_NOT_FOUND", "The aircraft visit was not found.");
		}
		return this.repository.findRequests(filter, page);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest lockForWork(long serviceRequestId) {
		return requireUnfinished(lock(serviceRequestId));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest lockForNewTask(long serviceRequestId) {
		return requireUnfinished(lockWithVisit(serviceRequestId));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest lockForTask(long serviceRequestId) {
		return lock(serviceRequestId);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest lockForDispatch(long serviceRequestId) {
		return lockWithVisit(serviceRequestId);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest startForTask(long serviceRequestId, ActorContext actor) {
		actor.require(Capability.TASKS_WRITE);
		ServiceRequest request = lock(serviceRequestId);
		if (request.status() == ServiceRequestStatus.IN_PROGRESS) {
			return request;
		}
		return record(actor, AuditAction.SERVICE_REQUEST_START, auditValues(request),
				transition(request, ServiceRequestStatus.REQUESTED, ServiceRequestStatus.IN_PROGRESS, null));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest completeForTask(long serviceRequestId, Instant completedAt, ActorContext actor) {
		// Either capability completes a task, so either completes its request.
		if (!actor.capabilities().contains(Capability.TASKS_WRITE)) {
			actor.require(Capability.TASKS_EXECUTE);
		}
		ServiceRequest request = lock(serviceRequestId);
		return record(actor, AuditAction.SERVICE_REQUEST_COMPLETE, auditValues(request),
				transition(request, ServiceRequestStatus.IN_PROGRESS, ServiceRequestStatus.COMPLETED, completedAt));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ServiceRequest cancelForTask(long serviceRequestId, ActorContext actor) {
		actor.require(Capability.TASKS_WRITE);
		ServiceRequest request = lock(serviceRequestId);
		requireCancellable(request);
		return record(actor, AuditAction.SERVICE_REQUEST_CANCEL, auditValues(request),
				save(copy(request, ServiceRequestStatus.CANCELLED, null)));
	}

	private IdempotentResult<ServiceRequest> execute(String operation, Object command, ActorContext actor,
			IdempotencyKey key, Supplier<ServiceRequest> action) {
		return this.idempotency.execute(operation, key, command, actor, 200, RETENTION, ServiceRequest.class, action);
	}

	// Only a direct command announces the end; a task command closes its own task.
	private ServiceRequest closed(ServiceRequest saved) {
		this.events
				.publishEvent(new ServiceRequestClosed(saved.serviceRequestId(), saved.status(), saved.completedAt()));
		return saved;
	}

	private ServiceRequest record(ActorContext actor, AuditAction action, Map<String, String> previous,
			ServiceRequest saved) {
		return record(actor, action, previous, saved, null);
	}

	private ServiceRequest record(ActorContext actor, AuditAction action, Map<String, String> previous,
			ServiceRequest saved, String reason) {
		this.auditLog.record(actor, AuditEvent.change(action, this.clock.instant(), REQUEST_TARGET,
				Long.toString(saved.serviceRequestId()), previous, auditValues(saved), UNSTORED_AUDIT_VALUES, reason));
		return saved;
	}

	// The allowlist of the values an audit event may store.
	private static Map<String, String> auditValues(ServiceRequest request) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("aircraftVisitId", Long.toString(request.aircraftVisitId()));
		values.put("serviceTypeCode", request.serviceTypeCode());
		values.put("fuelTypeCode", request.fuelTypeCode());
		values.put("status", request.status().name());
		values.put("requestedQuantity",
				request.requestedQuantity() == null ? null : request.requestedQuantity().value());
		values.put("quantityUnit", request.quantityUnit());
		values.put("completedAt", Objects.toString(request.completedAt(), null));
		values.put("notes", request.notes());
		return values;
	}

	private ServiceRequest transition(ServiceRequest request, ServiceRequestStatus source, ServiceRequestStatus target,
			Instant completedAt) {
		if (request.status() != source) {
			throw stateConflict(request, target);
		}
		return save(copy(request, target, completedAt));
	}

	// The request must be locked: a dispense locks it too, so no fuel can follow.
	private void requireCancellable(ServiceRequest request) {
		if (finished(request)) {
			throw stateConflict(request, ServiceRequestStatus.CANCELLED);
		}
		if (this.repository.hasRecordedFuel(request.serviceRequestId())) {
			throw fuelRecorded(request, "The service request has fuel recorded against it and cannot be cancelled.");
		}
	}

	private static ServiceRequest requireUnfinished(ServiceRequest request) {
		if (finished(request)) {
			throw stateConflict(request, ServiceRequestStatus.IN_PROGRESS);
		}
		return request;
	}

	private static boolean finished(ServiceRequest request) {
		return request.status() == ServiceRequestStatus.COMPLETED || request.status() == ServiceRequestStatus.CANCELLED;
	}

	private static DomainConflictException fuelRecorded(ServiceRequest request, String message) {
		return new DomainConflictException("SERVICE_REQUEST_FUEL_RECORDED", message,
				Map.of("serviceRequestId", Long.toString(request.serviceRequestId())));
	}

	private ServiceRequest find(long id) {
		return this.repository.findRequest(id).orElseThrow(() -> notFound(id));
	}

	private ServiceRequest lock(long id) {
		return this.repository.lockRequest(id).orElseThrow(() -> notFound(id));
	}

	// The visit is locked before the request, so the unlocked read comes first.
	private ServiceRequest lockWithVisit(long id) {
		this.visits.lockUncancelledVisit(find(id).aircraftVisitId());
		return lock(id);
	}

	private ServiceRequest save(ServiceRequest request) {
		return DomainFailures.translate("SERVICE_REQUEST_CONFLICT", () -> this.repository.saveRequest(request));
	}

	private static void validate(ServiceType type, String fuelTypeCode, FixedPrecisionQuantity quantity, String unit) {
		if (type.fuelService()) {
			if (fuelTypeCode == null || quantity == null || unit == null || quantity.toBigDecimal().signum() <= 0) {
				throw new DomainValidationException("FUEL_REQUEST_INVALID",
						"Fuel services require a fuel type, positive quantity, and unit.");
			}
		} else if (fuelTypeCode != null) {
			throw new DomainValidationException("FUEL_REQUEST_INVALID", "Only fuel services may specify a fuel type.");
		}
	}

	private void checkFuelType(long visitId, String fuelTypeCode) {
		boolean active = this.repository.findFuelTypeActive(fuelTypeCode)
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TYPE_NOT_FOUND", "The fuel type was not found."));
		if (!active) {
			throw new DomainValidationException("FUEL_TYPE_INACTIVE", "The fuel type is not active.");
		}
		String aircraftFuelType = this.repository.findAircraftFuelType(visitId).orElseThrow();
		if (!aircraftFuelType.equals(NaturalKey.code(fuelTypeCode))) {
			throw new DomainValidationException("FUEL_TYPE_MISMATCH", "The aircraft does not take this fuel type.",
					Map.of("aircraftFuelTypeCode", aircraftFuelType));
		}
	}

	/**
	 * The unit to store. The quantity rules of a fuel request are part of
	 * {@code validate}.
	 */
	private static String quantityUnit(ServiceType type, FixedPrecisionQuantity quantity, String unit) {
		if (type.fuelService()) {
			return unit;
		}
		if (quantity == null) {
			if (unit != null) {
				throw quantityInvalid("A quantity unit requires a quantity.");
			}
			return null;
		}
		if (quantity.toBigDecimal().signum() <= 0) {
			throw quantityInvalid("The quantity must be greater than zero.");
		}
		if (unit != null) {
			return unit;
		}
		if (type.defaultUnit() == null) {
			throw quantityInvalid("The service type has no default unit, so the quantity requires a unit.");
		}
		return type.defaultUnit();
	}

	private static DomainValidationException quantityInvalid(String message) {
		return new DomainValidationException("SERVICE_QUANTITY_INVALID", message);
	}

	private static ServiceRequest copy(ServiceRequest request, ServiceRequestStatus status, Instant completedAt) {
		return new ServiceRequest(request.serviceRequestId(), request.aircraftVisitId(), request.serviceTypeCode(),
				request.fuelTypeCode(), status, request.requestedQuantity(), request.quantityUnit(), request.notes(),
				completedAt, request.audit());
	}

	// The four fields that an edit replaces.
	private static boolean sameFields(ServiceRequest edited, ServiceRequest request) {
		return Objects.equals(edited.fuelTypeCode(), request.fuelTypeCode())
				&& sameQuantity(edited.requestedQuantity(), request.requestedQuantity())
				&& Objects.equals(edited.quantityUnit(), request.quantityUnit())
				&& Objects.equals(edited.notes(), request.notes());
	}

	// By value, because a quantity may be written with leading zeros.
	private static boolean sameQuantity(FixedPrecisionQuantity first, FixedPrecisionQuantity second) {
		if (first == null || second == null) {
			return first == second;
		}
		return first.toBigDecimal().compareTo(second.toBigDecimal()) == 0;
	}

	private static DomainConflictException editRefused(ServiceRequest request, String message) {
		return new DomainConflictException("SERVICE_REQUEST_STATE_CONFLICT", message,
				Map.of("currentStatus", request.status().name()));
	}

	private static DomainConflictException stateConflict(ServiceRequest request, ServiceRequestStatus target) {
		return new DomainConflictException("SERVICE_REQUEST_STATE_CONFLICT",
				"The service request cannot make the requested transition.",
				Map.of("currentStatus", request.status().name(), "target", target.name()));
	}

	private static DomainNotFoundException notFound(long id) {
		return new DomainNotFoundException("SERVICE_REQUEST_NOT_FOUND", "The service request was not found.",
				Map.of("serviceRequestId", Long.toString(id)));
	}

}
