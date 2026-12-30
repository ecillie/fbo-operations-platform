package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.NaturalKey;
import java.util.Map;

/** The failures that the parking services report alike. */
final class ParkingFailures {

	private ParkingFailures() {
	}

	static DomainNotFoundException areaNotFound(String areaCode) {
		return new DomainNotFoundException("PARKING_AREA_NOT_FOUND", "The parking area was not found.",
				Map.of("parkingAreaCode", NaturalKey.code(areaCode)));
	}

	static DomainNotFoundException spotNotFound(String spotCode) {
		return new DomainNotFoundException("PARKING_SPOT_NOT_FOUND", "The parking spot was not found.",
				Map.of("parkingSpotCode", NaturalKey.code(spotCode)));
	}
}
