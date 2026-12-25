package com.ecillie.fbomanager.tasks;

import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskModels.TaskFilter;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface TaskQueries {

	RepositoryPage<AirportTask> findTasks(TaskFilter filter, RepositoryPageRequest page);
}
