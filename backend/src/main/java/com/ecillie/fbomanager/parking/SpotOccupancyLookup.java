package com.ecillie.fbomanager.parking;

import java.util.Set;

/**
 * Which parking spots hold an aircraft, implemented by the module that owns
 * visits. Callers apply their own capability checks.
 */
public interface SpotOccupancyLookup {

	/** The codes of the spots that an aircraft on the ramp is parked at. */
	Set<String> occupiedSpotCodes();
}
