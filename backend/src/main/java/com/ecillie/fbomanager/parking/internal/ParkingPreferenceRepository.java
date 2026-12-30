package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import java.util.List;
import java.util.Optional;

public interface ParkingPreferenceRepository {

	/** Ordered by rank, then by category code. */
	List<ParkingAreaPreference> findAreaPreferences(String areaCode);

	/** Locks the row until the caller's transaction completes. */
	Optional<ParkingAreaPreference> lockAreaPreference(String areaCode, String categoryCode);

	ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference);

	boolean removeAreaPreference(String areaCode, String categoryCode);

	/** Ordered by rank, then by category code. */
	List<ParkingSpotPreference> findSpotPreferences(String spotCode);

	/** Locks the row until the caller's transaction completes. */
	Optional<ParkingSpotPreference> lockSpotPreference(String spotCode, String categoryCode);

	ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference);

	boolean removeSpotPreference(String spotCode, String categoryCode);

}
