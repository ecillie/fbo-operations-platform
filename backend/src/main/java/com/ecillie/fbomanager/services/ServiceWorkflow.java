package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import java.time.Instant;

/**
 * Transaction-aware service lifecycle access used by task and fuel workflows.
 */
public interface ServiceWorkflow {

	ServiceRequest lockForWork(long serviceRequestId);

	/**
	 * Locks the visit of the request, which must not be cancelled, then the
	 * request, which must not be finished.
	 */
	ServiceRequest lockForNewTask(long serviceRequestId);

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

	/**
	 * Starts a requested request and audits it as the actor of the task command. A
	 * request in progress stays as it is.
	 */
	ServiceRequest startForTask(long serviceRequestId, ActorContext actor);

	ServiceRequest completeForTask(long serviceRequestId, Instant completedAt, ActorContext actor);

	ServiceRequest cancelForTask(long serviceRequestId, ActorContext actor);
}
