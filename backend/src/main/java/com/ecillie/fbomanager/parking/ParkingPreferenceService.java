package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.shared.ActorContext;
import java.util.List;

/** Which aircraft categories a parking area or spot is preferred for. */
public interface ParkingPreferenceService {

	/** Ordered by rank, then by category code. */
	List<ParkingAreaPreference> areaPreferences(String areaCode, ActorContext actor);

	/** Creates the preference or changes its rank. */
	ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference, ActorContext actor);

	void removeAreaPreference(String areaCode, String categoryCode, ActorContext actor);

	/** Ordered by rank, then by category code. */
	List<ParkingSpotPreference> spotPreferences(String spotCode, ActorContext actor);

	/** Creates the preference or changes its rank. */
	ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference, ActorContext actor);

	void removeSpotPreference(String spotCode, String categoryCode, ActorContext actor);
}
