package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Transaction-aware worker access used by other modules' workflows. */
public interface WorkforceResourceAccess {

	Worker lockAssignableWorker(long workerId);

	Worker lockActiveWorker(long workerId);

	/**
	 * Locks the worker whether or not they are active, for callers that must not
	 * fail on an inactive or missing worker.
	 */
	Optional<Worker> lockWorkerIfPresent(long workerId);

	/**
	 * Holds off every other removal of administrator access until the transaction
	 * ends, then returns the IDs of the active administrators. Lock the affected
	 * worker first.
	 */
	List<Long> lockActiveAdministrators();

	/** The capabilities recorded for the role, empty when none are. */
	Set<Capability> roleCapabilities(String roleName);
}
