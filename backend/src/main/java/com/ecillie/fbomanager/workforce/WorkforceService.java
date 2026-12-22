package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.workforce.WorkforceModels.Role;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerFilter;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerShift;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerStatus;
import java.time.Instant;

public interface WorkforceService {

	record CreateShift(long workerId, Instant scheduledStartAt, Instant scheduledEndAt, String notes) {
	}

	record ShiftTransition(long shiftId, Instant occurredAt) {
	}

	Role saveRole(Role role, ActorContext actor);

	Worker saveWorker(Worker worker, ActorContext actor);

	IdempotentResult<WorkerShift> createShift(CreateShift command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<WorkerShift> startShift(ShiftTransition command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<WorkerShift> completeShift(ShiftTransition command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<WorkerShift> markAbsent(long shiftId, ActorContext actor, IdempotencyKey key);

	IdempotentResult<WorkerShift> cancelShift(long shiftId, ActorContext actor, IdempotencyKey key);

	Worker worker(long workerId, ActorContext actor);

	RepositoryPage<Worker> workers(WorkerFilter filter, RepositoryPageRequest page, ActorContext actor);

	RepositoryPage<WorkerShift> shifts(long workerId, Instant from, Instant before, RepositoryPageRequest page,
			ActorContext actor);

	RepositoryPage<WorkerStatus> currentStatuses(WorkerFilter filter, RepositoryPageRequest page, ActorContext actor);
}
