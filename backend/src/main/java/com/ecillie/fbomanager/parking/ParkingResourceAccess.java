package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;

/** Transaction-aware parking access used by visit workflows. */
public interface ParkingResourceAccess {

	ParkingSpot lockAvailableSpot(String spotCode);

	/**
	 * Whether choosing the spot passes over one preferred for the aircraft
	 * category. The held spot, null when the visit has none, counts as free. Takes
	 * no lock.
	 */
	boolean passesOverPreferredSpot(String chosenSpotCode, String categoryCode, String heldSpotCode);
}
