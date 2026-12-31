package com.ecillie.fbomanager.fuel;

import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface FuelQueries {

	RepositoryPage<TankBalance> findTankBalances(RepositoryPageRequest page);
	RepositoryPage<TruckBalance> findTruckBalances(RepositoryPageRequest page);
}
