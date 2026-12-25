package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;

/** Transaction-aware parking access used by visit workflows. */
public interface ParkingResourceAccess {

	ParkingSpot lockAvailableSpot(String spotCode);
}
