package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;

/** Transaction-aware worker access used by task and fuel workflows. */
public interface WorkforceResourceAccess {

	Worker lockAssignableWorker(long workerId);

	Worker lockActiveWorker(long workerId);
}
