package com.ecillie.fbomanager.tasks.internal;

import com.ecillie.fbomanager.fleet.FleetResourceAccess;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.persistence.IdempotentCommandExecutor;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestClosed;
import com.ecillie.fbomanager.services.ServiceTaskRequested;
import com.ecillie.fbomanager.services.ServiceWorkflow;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.ActualTime;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskModels.TaskFilter;
import com.ecillie.fbomanager.tasks.TaskModels.TaskStatus;
import com.ecillie.fbomanager.tasks.TaskService;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultTaskService implements TaskService {

	private static final Duration RETENTION = Duration.ofHours(24);
	private final TaskRepository repository;
	private final WorkforceResourceAccess workforce;
	private final FleetResourceAccess fleet;
	private final ServiceWorkflow services;
	private final IdempotentCommandExecutor idempotency;
	private final Clock clock;

	// A locked task and the other tasks of its service request.
	private record LockedTask(AirportTask task, List<AirportTask> others) {
	}

	public DefaultTaskService(TaskRepository repository, WorkforceResourceAccess workforce, FleetResourceAccess fleet,
			ServiceWorkflow services, IdempotentCommandExecutor idempotency, Clock clock) {
		this.repository = repository;
		this.workforce = workforce;
		this.fleet = fleet;
		this.services = services;
		this.idempotency = idempotency;
		this.clock = clock;
	}

	@Override
	@Transactional
	public IdempotentResult<AirportTask> create(CreateTask command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.TASKS_WRITE);
		return this.idempotency.execute("createTask", key, command, actor, 201, RETENTION, AirportTask.class, () -> {
			if (command.serviceRequestId() != null) {
				this.services.lockForNewTask(command.serviceRequestId());
			}
			return save(new AirportTask(null, command.aircraftVisitId(), command.serviceRequestId(), null, null,
					command.title(), command.description(), TaskStatus.PENDING, command.dueAt(), null, null, null));
		});
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void createLinkedServiceTask(ServiceTaskRequested event) {
		save(new AirportTask(null, event.aircraftVisitId(), event.serviceRequestId(), null, null, event.title(), null,
				TaskStatus.PENDING, event.dueAt(), null, null, null));
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void closeLinkedServiceTasks(ServiceRequestClosed event) {
		for (AirportTask task : this.repository.lockByServiceRequest(event.serviceRequestId())) {
			if (finished(task)) {
				continue;
			}
			boolean completes = event.status() == ServiceRequestStatus.COMPLETED
					&& task.status() == TaskStatus.IN_PROGRESS;
			save(completes
					? end(task, TaskStatus.COMPLETED, event.completedAt())
					: end(task, TaskStatus.CANCELLED, null));
		}
	}

	@Override
	@Transactional
	public IdempotentResult<AirportTask> dispatchAndStart(DispatchTask command, ActorContext actor,
			IdempotencyKey key) {
		actor.require(Capability.TASKS_WRITE);
		if (command.startedAt() == null) {
			throw new DomainValidationException("TASK_START_REQUIRED", "An actual task start time is required.");
		}
		ActualTime.requireNotInFuture(command.startedAt(), this.clock);
		return execute("dispatchTask", command, actor, key, () -> {
			this.workforce.lockAssignableWorker(command.workerId());
			if (command.serviceVehicleIdentifier() != null) {
				this.fleet.lockAssignableVehicle(command.serviceVehicleIdentifier());
			}
			AirportTask task = lockAfterRequest(command.taskId(), this.services::lockForDispatch);
			requireState(task, TaskStatus.PENDING, TaskStatus.IN_PROGRESS);
			if (task.serviceRequestId() != null) {
				this.services.startForTask(task.serviceRequestId(), actor);
			}
			return save(copy(task, command.serviceVehicleIdentifier(), command.workerId(), TaskStatus.IN_PROGRESS,
					command.startedAt(), null));
		});
	}

	@Override
	@Transactional
	public IdempotentResult<AirportTask> complete(CompleteTask command, ActorContext actor, IdempotencyKey key) {
		boolean completesAnyTask = actor.capabilities().contains(Capability.TASKS_WRITE);
		if (!completesAnyTask) {
			actor.require(Capability.TASKS_EXECUTE);
		}
		if (command.completedAt() == null) {
			throw new DomainValidationException("TASK_COMPLETION_REQUIRED",
					"An actual task completion time is required.");
		}
		ActualTime.requireNotInFuture(command.completedAt(), this.clock);
		return execute("completeTask", command, actor, key, () -> {
			LockedTask locked = lockWithRequestTasks(command.taskId());
			AirportTask task = locked.task();
			// Before the state check, so another worker's task reveals nothing about it.
			if (!completesAnyTask && !isAssignee(actor, task)) {
				actor.require(Capability.TASKS_WRITE);
			}
			requireState(task, TaskStatus.IN_PROGRESS, TaskStatus.COMPLETED);
			AirportTask completed = end(task, TaskStatus.COMPLETED, command.completedAt());
			// An open task keeps the request open.
			if (task.serviceRequestId() != null && locked.others().stream().allMatch(DefaultTaskService::finished)) {
				this.services.completeForTask(task.serviceRequestId(), command.completedAt(), actor);
			}
			return save(completed);
		});
	}

	@Override
	@Transactional
	public IdempotentResult<AirportTask> cancel(long taskId, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.TASKS_WRITE);
		return execute("cancelTask", taskId, actor, key, () -> {
			LockedTask locked = lockWithRequestTasks(taskId);
			AirportTask task = locked.task();
			if (finished(task)) {
				throw stateConflict(task, TaskStatus.CANCELLED);
			}
			// An open or completed task keeps the request.
			if (task.serviceRequestId() != null
					&& locked.others().stream().allMatch(other -> other.status() == TaskStatus.CANCELLED)) {
				this.services.cancelForTask(task.serviceRequestId(), actor);
			}
			return save(end(task, TaskStatus.CANCELLED, null));
		});
	}

	@Override
	@Transactional(readOnly = true)
	public AirportTask task(long taskId, ActorContext actor) {
		actor.require(Capability.TASKS_READ);
		return find(taskId);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<AirportTask> tasks(TaskFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.TASKS_READ);
		return this.repository.findTasks(filter, page);
	}

	private IdempotentResult<AirportTask> execute(String operation, Object command, ActorContext actor,
			IdempotencyKey key, Supplier<AirportTask> action) {
		return this.idempotency.execute(operation, key, command, actor, 200, RETENTION, AirportTask.class, action);
	}

	private AirportTask find(long taskId) {
		return this.repository.find(taskId).orElseThrow(() -> notFound(taskId));
	}

	// The request is locked before the task, so the unlocked read comes first.
	private AirportTask lockAfterRequest(long taskId, LongConsumer lockRequest) {
		Long serviceRequestId = find(taskId).serviceRequestId();
		if (serviceRequestId != null) {
			lockRequest.accept(serviceRequestId);
		}
		return lock(taskId);
	}

	// The request is locked first, then all its tasks by ascending ID.
	private LockedTask lockWithRequestTasks(long taskId) {
		Long serviceRequestId = find(taskId).serviceRequestId();
		if (serviceRequestId == null) {
			return new LockedTask(lock(taskId), List.of());
		}
		this.services.lockForTask(serviceRequestId);
		AirportTask own = null;
		List<AirportTask> others = new ArrayList<>();
		for (AirportTask task : this.repository.lockByServiceRequest(serviceRequestId)) {
			if (task.taskId() == taskId) {
				own = task;
			} else {
				others.add(task);
			}
		}
		if (own == null) {
			throw notFound(taskId);
		}
		return new LockedTask(own, others);
	}

	private AirportTask lock(long taskId) {
		return this.repository.lockForAssignment(taskId).orElseThrow(() -> notFound(taskId));
	}

	private AirportTask save(AirportTask task) {
		try {
			return this.repository.save(task);
		} catch (PersistenceFailure failure) {
			throw DomainFailures.from(failure, "TASK_RESOURCE_CONFLICT");
		}
	}

	private static boolean isAssignee(ActorContext actor, AirportTask task) {
		return actor.workerId() != null && actor.workerId().equals(task.assignedWorkerId());
	}

	private static boolean finished(AirportTask task) {
		return task.status() == TaskStatus.COMPLETED || task.status() == TaskStatus.CANCELLED;
	}

	// The task in its end state; only a completed one has a completion time.
	private static AirportTask end(AirportTask task, TaskStatus target, Instant completedAt) {
		if (completedAt != null && completedAt.isBefore(task.startedAt())) {
			throw new DomainValidationException("TASK_TIME_ORDER_INVALID",
					"The task completion time cannot precede its start.");
		}
		return copy(task, task.serviceVehicleIdentifier(), task.assignedWorkerId(), target, task.startedAt(),
				completedAt);
	}

	private static void requireState(AirportTask task, TaskStatus source, TaskStatus target) {
		if (task.status() != source) {
			throw stateConflict(task, target);
		}
	}

	private static DomainConflictException stateConflict(AirportTask task, TaskStatus target) {
		return new DomainConflictException("TASK_STATE_CONFLICT", "The task cannot make the requested transition.",
				Map.of("currentStatus", task.status().name(), "target", target.name()));
	}

	private static AirportTask copy(AirportTask task, String vehicle, Long worker, TaskStatus status, Instant started,
			Instant completed) {
		return new AirportTask(task.taskId(), task.aircraftVisitId(), task.serviceRequestId(), vehicle, worker,
				task.title(), task.description(), status, task.dueAt(), started, completed, task.audit());
	}

	private static DomainNotFoundException notFound(long taskId) {
		return new DomainNotFoundException("TASK_NOT_FOUND", "The task was not found.",
				Map.of("taskId", Long.toString(taskId)));
	}
}
