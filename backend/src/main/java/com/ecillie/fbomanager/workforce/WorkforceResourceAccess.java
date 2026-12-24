package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import java.util.Optional;

/** Transaction-aware worker access used by other modules' workflows. */
public interface WorkforceResourceAccess {

	Worker lockAssignableWorker(long workerId);

	Worker lockActiveWorker(long workerId);

	/**
	 * Locks the worker whether or not they are active, for callers that must not
	 * fail on an inactive or missing worker.
	 */
	Optional<Worker> lockWorkerIfPresent(long workerId);
}
