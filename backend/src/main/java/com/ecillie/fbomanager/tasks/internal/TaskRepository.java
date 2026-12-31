package com.ecillie.fbomanager.tasks.internal;

import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskQueries;
import java.util.List;
import java.util.Optional;

public interface TaskRepository extends TaskQueries {

	AirportTask save(AirportTask task);

	Optional<AirportTask> find(long taskId);

	/** Locks a task before atomically assigning its worker and vehicle. */
	Optional<AirportTask> lockForAssignment(long taskId);

	/**
	 * Locks all tasks of a service request, whatever their status, by ascending ID.
	 */
	List<AirportTask> lockByServiceRequest(long serviceRequestId);

}
