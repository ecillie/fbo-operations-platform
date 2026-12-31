package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerFilter;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerStatus;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface WorkforceQueries {

	RepositoryPage<WorkerStatus> findCurrentStatuses(WorkerFilter filter, RepositoryPageRequest page);
}
