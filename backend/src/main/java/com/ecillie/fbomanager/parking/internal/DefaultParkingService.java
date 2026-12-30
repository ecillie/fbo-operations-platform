package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingResourceAccess;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.OperationalStatus;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultParkingService implements ParkingResourceAccess {

	private final ParkingRepository repository;

	private final ParkingAreaRepository areas;

	public DefaultParkingService(ParkingRepository repository, ParkingAreaRepository areas) {
		this.repository = repository;
		this.areas = areas;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public ParkingSpot lockAvailableSpot(String spotCode) {
		ParkingSpot spot = required(spotCode);
		if (spot.status() != OperationalStatus.AVAILABLE) {
			throw new DomainValidationException("PARKING_SPOT_OUT_OF_SERVICE", "The parking spot is out of service.",
					Map.of("parkingSpotCode", spot.spotCode()));
		}
		requireOpenArea(spot);
		return spot;
	}

	// The caller holds the spot, and this later statement sees a closure that held
	// it first. Take no area lock here: a closure locks areas before spots, so an
	// arrival holding its spot and waiting for an area would deadlock with it.
	private void requireOpenArea(ParkingSpot spot) {
		boolean open = this.areas.findAreas().stream()
				.anyMatch(state -> state.open() && state.area().areaCode().equals(spot.parkingAreaCode()));
		if (!open) {
			throw new DomainValidationException("PARKING_AREA_CLOSED", "The parking area is closed.",
					Map.of("parkingSpotCode", spot.spotCode()));
		}
	}

	private ParkingSpot required(String spotCode) {
		return this.repository.lockSpot(spotCode)
				.orElseThrow(() -> new DomainNotFoundException("PARKING_SPOT_NOT_FOUND",
						"The parking spot was not found.", Map.of("parkingSpotCode", spotCode)));
	}

}
