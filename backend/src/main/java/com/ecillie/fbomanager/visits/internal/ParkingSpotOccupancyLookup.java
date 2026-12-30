package com.ecillie.fbomanager.visits.internal;

import com.ecillie.fbomanager.parking.SpotOccupancyLookup;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class ParkingSpotOccupancyLookup implements SpotOccupancyLookup {

	private final VisitRepository repository;

	ParkingSpotOccupancyLookup(VisitRepository repository) {
		this.repository = repository;
	}

	@Override
	public Set<String> occupiedSpotCodes() {
		return this.repository.findOccupiedSpotCodes();
	}
}
