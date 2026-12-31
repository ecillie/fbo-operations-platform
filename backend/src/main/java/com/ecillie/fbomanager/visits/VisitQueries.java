package com.ecillie.fbomanager.visits;

import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface VisitQueries {

	RepositoryPage<VisitDetail> findOperationalDetails(VisitFilter filter, RepositoryPageRequest page);
}
