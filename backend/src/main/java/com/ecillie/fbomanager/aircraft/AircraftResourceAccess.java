package com.ecillie.fbomanager.aircraft;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;

/** Transaction-aware aircraft access used by visit workflows. */
public interface AircraftResourceAccess {

	Aircraft lockActiveAircraft(String tailNumber);
}
