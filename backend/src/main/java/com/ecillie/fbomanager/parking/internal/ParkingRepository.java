package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.ParkingQueries;
import java.util.List;
import java.util.Optional;

public interface ParkingRepository extends ParkingQueries {

	ParkingArea saveArea(ParkingArea area);

	ParkingSpot saveSpot(ParkingSpot spot);

	ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference);

	ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference);

	Optional<ParkingSpot> findSpot(String spotCode);

	/** Locks the row until the caller's transaction completes. */
	Optional<ParkingSpot> lockSpot(String spotCode);

	List<ParkingArea> findAreaTree();

}
