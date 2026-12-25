package com.ecillie.fbomanager.fleet;

import com.ecillie.fbomanager.fleet.FleetModels.VehicleFilter;
import com.ecillie.fbomanager.fleet.FleetModels.VehicleStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface FleetQueries {

	RepositoryPage<VehicleStatus> findCurrentStatuses(VehicleFilter filter, RepositoryPageRequest page);
}
