package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotFilter;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

/**
 * Read-only views other modules may compose; callers apply their own capability
 * checks.
 */
public interface ParkingQueries {

	RepositoryPage<ParkingSpot> findSpots(ParkingSpotFilter filter, RepositoryPageRequest page);
}
