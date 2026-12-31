package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;

/**
 * Transaction-aware service lifecycle access used by task and fuel workflows.
 */
public interface ServiceWorkflow {

	ServiceRequest lockForWork(long serviceRequestId);

	/**
	 * Locks the request whatever its state, for a task command to call before it
	 * locks the task.
	 */
	ServiceRequest lockForTask(long serviceRequestId);

	/**
	 * Locks the visit of the request, which must not be cancelled, then the
	 * request.
	 */
	ServiceRequest lockForDispatch(long serviceRequestId);

	ServiceRequest startForTask(long serviceRequestId);

	ServiceRequest completeForTask(long serviceRequestId);

	ServiceRequest cancelForTask(long serviceRequestId);
}
