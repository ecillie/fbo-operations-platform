package com.ecillie.fbomanager.workforce.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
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
import com.ecillie.fbomanager.workforce.WorkerAccessChanged;
import com.ecillie.fbomanager.workforce.WorkforceModels.Role;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerFilter;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerShift;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerShiftStatus;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerStatus;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import com.ecillie.fbomanager.workforce.WorkforceService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultWorkforceService implements WorkforceService, WorkforceResourceAccess {

	private static final Duration RETENTION = Duration.ofHours(24);
	private static final int MAXIMUM_REASON_LENGTH = 500;
	private static final String ADMINISTRATOR_ROLE = "ADMINISTRATOR";
	private final WorkforceRepository repository;
	private final IdempotentCommandExecutor idempotency;

	private final ApplicationEventPublisher events;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultWorkforceService(WorkforceRepository repository, IdempotentCommandExecutor idempotency,
			ApplicationEventPublisher events, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.idempotency = idempotency;
		this.events = events;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional
	public Role saveRole(Role role, String reason, ActorContext actor) {
		actor.require(Capability.WORKFORCE_WRITE);
		String statedReason = requireSecurityChange(reason, actor);
		return DomainFailures.translate("WORKFORCE_CONFLICT", () -> {
			// Inserted first, so that only one of two concurrent saves records a creation.
			Optional<Role> created = this.repository.insertRole(role);
			if (created.isPresent()) {
				record(actor, AuditAction.ROLE_CREATE, "ROLE", role.name(), Map.of(), roleValues(created.get()),
						statedReason);
				return created.get();
			}
			Role previous = this.repository.lockRole(role.name()).orElseThrow();
			Role saved = this.repository.saveRole(role);
			record(actor, AuditAction.ROLE_CHANGE, "ROLE", saved.name(), roleValues(previous), roleValues(saved),
					statedReason);
			return saved;
		});
	}

	@Override
	@Transactional
	public Worker saveWorker(Worker worker, String reason, ActorContext actor) {
		actor.require(Capability.WORKFORCE_WRITE);
		return DomainFailures.translate("WORKFORCE_CONFLICT", () -> {
			// Locked before the update, so that the comparison is with what it replaces.
			Optional<Worker> previous = worker.workerId() == null
					? Optional.empty()
					: this.repository.lockWorker(worker.workerId());
			String statedReason = worker.workerId() == null
					|| previous.filter(before -> accessDiffers(before, worker)).isPresent()
							? requireSecurityChange(reason, actor)
							: null;
			boolean administratorRemoved = previous.filter(before -> removesAdministrator(before, worker)).isPresent();
			if (administratorRemoved
					&& lockActiveAdministrators().stream().allMatch(id -> id.equals(worker.workerId()))) {
				throw new DomainConflictException("LAST_ADMINISTRATOR", "The last administrator cannot be removed.");
			}
			Worker saved = this.repository.saveWorker(worker);
			if (worker.workerId() == null) {
				recordWorker(actor, AuditAction.WORKER_CREATE, saved, Map.of(),
						values("roleName", saved.roleName(), "active", Boolean.toString(saved.active())), statedReason);
			}
			previous.ifPresent(before -> {
				publishAccessChange(before, saved, administratorRemoved, actor);
				recordAccessChange(before, saved, statedReason, actor);
			});
			return saved;
		});
	}

	@Override
	@Transactional
	public IdempotentResult<WorkerShift> createShift(CreateShift command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.WORKFORCE_WRITE);
		if (command.scheduledStartAt() == null || command.scheduledEndAt() == null
				|| !command.scheduledStartAt().isBefore(command.scheduledEndAt())) {
			throw new DomainValidationException("SHIFT_TIME_ORDER_INVALID",
					"The scheduled shift start must precede its end.");
		}
		return this.idempotency.execute("createWorkerShift", key, command, actor, 201, RETENTION, WorkerShift.class,
				() -> DomainFailures.translate("WORKFORCE_CONFLICT", () -> {
					lockActiveWorker(command.workerId());
					return this.repository.saveShift(new WorkerShift(null, command.workerId(),
							command.scheduledStartAt(), command.scheduledEndAt(), null, null,
							WorkerShiftStatus.SCHEDULED, command.notes(), null));
				}));
	}

	@Override
	@Transactional
	public IdempotentResult<WorkerShift> startShift(ShiftTransition command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.WORKFORCE_WRITE);
		if (command.occurredAt() == null) {
			throw new DomainValidationException("SHIFT_START_REQUIRED", "An actual shift start time is required.");
		}
		return execute("startWorkerShift", command, actor, key, () -> {
			WorkerShift initial = this.repository.findShift(command.shiftId())
					.orElseThrow(() -> notFound(command.shiftId()));
			lockActiveWorker(initial.workerId());
			WorkerShift shift = lockShift(command.shiftId());
			requireState(shift, WorkerShiftStatus.SCHEDULED, WorkerShiftStatus.IN_PROGRESS);
			return save(copy(shift, WorkerShiftStatus.IN_PROGRESS, command.occurredAt(), null));
		});
	}

	@Override
	@Transactional
	public IdempotentResult<WorkerShift> completeShift(ShiftTransition command, ActorContext actor,
			IdempotencyKey key) {
		actor.require(Capability.WORKFORCE_WRITE);
		if (command.occurredAt() == null) {
			throw new DomainValidationException("SHIFT_END_REQUIRED", "An actual shift end time is required.");
		}
		return execute("completeWorkerShift", command, actor, key, () -> {
			WorkerShift shift = lockShift(command.shiftId());
			requireState(shift, WorkerShiftStatus.IN_PROGRESS, WorkerShiftStatus.COMPLETED);
			if (command.occurredAt().isBefore(shift.actualStartAt())) {
				throw new DomainValidationException("SHIFT_TIME_ORDER_INVALID",
						"The actual shift end cannot precede its start.");
			}
			return save(copy(shift, WorkerShiftStatus.COMPLETED, shift.actualStartAt(), command.occurredAt()));
		});
	}

	@Override
	@Transactional
	public IdempotentResult<WorkerShift> markAbsent(long shiftId, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.WORKFORCE_WRITE);
		return execute("markWorkerShiftAbsent", shiftId, actor, key, () -> {
			WorkerShift shift = lockShift(shiftId);
			requireState(shift, WorkerShiftStatus.SCHEDULED, WorkerShiftStatus.ABSENT);
			return save(copy(shift, WorkerShiftStatus.ABSENT, null, null));
		});
	}

	@Override
	@Transactional
	public IdempotentResult<WorkerShift> cancelShift(long shiftId, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.WORKFORCE_WRITE);
		return execute("cancelWorkerShift", shiftId, actor, key, () -> {
			WorkerShift shift = lockShift(shiftId);
			requireState(shift, WorkerShiftStatus.SCHEDULED, WorkerShiftStatus.CANCELLED);
			return save(copy(shift, WorkerShiftStatus.CANCELLED, null, null));
		});
	}

	@Override
	@Transactional(readOnly = true)
	public Worker worker(long workerId, ActorContext actor) {
		actor.require(Capability.WORKFORCE_READ);
		return requiredWorker(workerId, false);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<Worker> workers(WorkerFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.WORKFORCE_READ);
		return this.repository.findWorkers(filter, page);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<WorkerShift> shifts(long workerId, Instant from, Instant before, RepositoryPageRequest page,
			ActorContext actor) {
		actor.require(Capability.WORKFORCE_READ);
		requiredWorker(workerId, false);
		return this.repository.findShifts(workerId, from, before, page);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<WorkerStatus> currentStatuses(WorkerFilter filter, RepositoryPageRequest page,
			ActorContext actor) {
		actor.require(Capability.WORKFORCE_READ);
		return this.repository.findCurrentStatuses(filter, page);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Worker lockAssignableWorker(long workerId) {
		Worker worker = lockActiveWorker(workerId);
		WorkerStatus status = this.repository.findCurrentStatus(workerId)
				.orElseThrow(() -> new DomainNotFoundException("WORKER_NOT_FOUND", "The worker was not found."));
		if (!status.atWork()) {
			throw new DomainValidationException("WORKER_NOT_AT_WORK", "The worker is not currently at work.",
					Map.of("workerId", Long.toString(workerId)));
		}
		if (status.currentTaskId() != null) {
			throw new DomainConflictException("WORKER_UNAVAILABLE", "The worker is already assigned.",
					Map.of("workerId", Long.toString(workerId)));
		}
		return worker;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Worker lockActiveWorker(long workerId) {
		Worker worker = requiredWorker(workerId, true);
		if (!worker.active()) {
			throw new DomainValidationException("WORKER_INACTIVE", "The worker is not active.",
					Map.of("workerId", Long.toString(workerId)));
		}
		return worker;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Worker> lockWorkerIfPresent(long workerId) {
		return this.repository.lockWorker(workerId);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<Long> lockActiveAdministrators() {
		return this.repository.lockActiveAdministrators(ADMINISTRATOR_ROLE);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Set<Capability> roleCapabilities(String roleName) {
		return this.repository.findRoleCapabilities(roleName);
	}

	private static boolean removesAdministrator(Worker before, Worker after) {
		return before.active() && before.roleName().equals(ADMINISTRATOR_ROLE)
				&& !(after.active() && after.roleName().equals(ADMINISTRATOR_ROLE));
	}

	private static boolean accessDiffers(Worker before, Worker after) {
		return !before.roleName().equals(after.roleName()) || before.active() != after.active();
	}

	private static String requireSecurityChange(String reason, ActorContext actor) {
		actor.require(Capability.SECURITY_WRITE);
		String stripped = reason == null ? "" : reason.strip();
		if (stripped.isEmpty() || stripped.codePointCount(0, stripped.length()) > MAXIMUM_REASON_LENGTH
				|| stripped.indexOf('\0') >= 0) {
			throw new DomainValidationException("CHANGE_REASON_INVALID",
					"A reason of at most 500 characters is required for this change.");
		}
		return stripped;
	}

	private void publishAccessChange(Worker before, Worker after, boolean administratorRemoved, ActorContext actor) {
		boolean roleChanged = !before.roleName().equals(after.roleName());
		if (roleChanged || before.active() != after.active()) {
			this.events.publishEvent(new WorkerAccessChanged(after.workerId(), after.active(), roleChanged,
					administratorRemoved, actor));
		}
	}

	private void recordAccessChange(Worker before, Worker after, String reason, ActorContext actor) {
		if (!before.roleName().equals(after.roleName())) {
			recordWorker(actor, AuditAction.WORKER_ROLE_CHANGE, after, values("roleName", before.roleName()),
					values("roleName", after.roleName()), reason);
		}
		if (before.active() != after.active()) {
			recordWorker(actor, after.active() ? AuditAction.WORKER_ACTIVATE : AuditAction.WORKER_DEACTIVATE, after,
					values("active", Boolean.toString(before.active())),
					values("active", Boolean.toString(after.active())), reason);
		}
	}

	private void recordWorker(ActorContext actor, AuditAction action, Worker worker, Map<String, String> before,
			Map<String, String> after, String reason) {
		record(actor, action, "WORKER", Long.toString(worker.workerId()), before, after, reason);
	}

	private void record(ActorContext actor, AuditAction action, String targetType, String targetId,
			Map<String, String> before, Map<String, String> after, String reason) {
		List<String> changed = after.keySet().stream()
				.filter(field -> !Objects.equals(before.get(field), after.get(field))).toList();
		this.auditLog.record(actor, new AuditEvent(action, AuditOutcome.SUCCESS, this.clock.instant(), null, null, null,
				targetType, targetId, null, changed, before, after, reason, null));
	}

	// Allowlist of the role values an audit event may store.
	private static Map<String, String> roleValues(Role role) {
		return values("roleName", role.name(), "description", role.description());
	}

	// Ordered, and unlike Map.of it keeps an unset value.
	private static Map<String, String> values(String... pairs) {
		Map<String, String> values = new LinkedHashMap<>();
		for (int index = 0; index < pairs.length; index += 2) {
			values.put(pairs[index], pairs[index + 1]);
		}
		return values;
	}

	private IdempotentResult<WorkerShift> execute(String operation, Object command, ActorContext actor,
			IdempotencyKey key, Supplier<WorkerShift> action) {
		return this.idempotency.execute(operation, key, command, actor, 200, RETENTION, WorkerShift.class, action);
	}

	private Worker requiredWorker(long workerId, boolean lock) {
		return (lock ? this.repository.lockWorker(workerId) : this.repository.findWorker(workerId))
				.orElseThrow(() -> new DomainNotFoundException("WORKER_NOT_FOUND", "The worker was not found.",
						Map.of("workerId", Long.toString(workerId))));
	}

	private WorkerShift lockShift(long shiftId) {
		return this.repository.lockShift(shiftId).orElseThrow(() -> notFound(shiftId));
	}

	private WorkerShift save(WorkerShift shift) {
		return DomainFailures.translate("WORKFORCE_CONFLICT", () -> this.repository.saveShift(shift));
	}

	private static void requireState(WorkerShift shift, WorkerShiftStatus source, WorkerShiftStatus target) {
		if (shift.status() != source) {
			throw new DomainConflictException("SHIFT_STATE_CONFLICT",
					"The worker shift cannot make the requested transition.",
					Map.of("currentStatus", shift.status().name(), "target", target.name()));
		}
	}

	private static WorkerShift copy(WorkerShift shift, WorkerShiftStatus status, Instant actualStart,
			Instant actualEnd) {
		return new WorkerShift(shift.shiftId(), shift.workerId(), shift.scheduledStartAt(), shift.scheduledEndAt(),
				actualStart, actualEnd, status, shift.notes(), shift.audit());
	}

	private static DomainNotFoundException notFound(long shiftId) {
		return new DomainNotFoundException("SHIFT_NOT_FOUND", "The worker shift was not found.",
				Map.of("shiftId", Long.toString(shiftId)));
	}

}
