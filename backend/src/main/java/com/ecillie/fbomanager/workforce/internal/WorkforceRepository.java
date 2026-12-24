package com.ecillie.fbomanager.workforce.internal;

import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.workforce.WorkforceModels.Role;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerFilter;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerShift;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerStatus;
import com.ecillie.fbomanager.workforce.WorkforceQueries;
import java.time.Instant;
import java.util.Optional;

public interface WorkforceRepository extends WorkforceQueries {

	Role saveRole(Role role);

	/**
	 * Inserts the role, or returns empty and changes nothing when the name is
	 * taken.
	 */
	Optional<Role> insertRole(Role role);

	Optional<Role> lockRole(String name);

	Worker saveWorker(Worker worker);

	WorkerShift saveShift(WorkerShift shift);

	Optional<WorkerShift> findShift(long shiftId);

	Optional<WorkerShift> lockShift(long shiftId);

	Optional<Worker> findWorker(long workerId);

	Optional<Worker> lockWorker(long workerId);

	Optional<WorkerStatus> findCurrentStatus(long workerId);

	RepositoryPage<Worker> findWorkers(WorkerFilter filter, RepositoryPageRequest page);

	RepositoryPage<WorkerShift> findShifts(long workerId, Instant from, Instant before, RepositoryPageRequest page);

}
