package com.ecillie.fbomanager.tasks.internal;

import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskQueries;
import java.util.Optional;

public interface TaskRepository extends TaskQueries {

	AirportTask save(AirportTask task);

	Optional<AirportTask> find(long taskId);

	/** Locks a task before atomically assigning its worker and vehicle. */
	Optional<AirportTask> lockForAssignment(long taskId);

}
