package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingResourceAccess;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.parking.SpotOccupancyLookup;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultParkingService implements ParkingResourceAccess {

	private final ParkingRepository repository;

	private final ParkingAreaRepository areas;

	private final SpotOccupancyLookup occupancy;

	public DefaultParkingService(ParkingRepository repository, ParkingAreaRepository areas,
			SpotOccupancyLookup occupancy) {
		this.repository = repository;
		this.areas = areas;
		this.occupancy = occupancy;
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

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean passesOverPreferredSpot(String chosenSpotCode, String categoryCode, String heldSpotCode) {
		String chosen = NaturalKey.code(chosenSpotCode);
		String held = NaturalKey.optionalCode(heldSpotCode);
		if (chosen.equals(held)) {
			return false;
		}
		Set<String> occupied = new HashSet<>(this.occupancy.occupiedSpotCodes());
		occupied.remove(held);
		SpotViewFilter preferred = new SpotViewFilter(null, null, null, null, NaturalKey.code(categoryCode));
		boolean passedOver = false;
		int offset = 0;
		RepositoryPage<SpotView> page;
		// Every page, because the chosen spot can be preferred and not be on the first.
		do {
			page = this.repository.findSpotViews(preferred, occupied, new RepositoryPageRequest(offset,
					RepositoryPageRequest.MAXIMUM_LIMIT, "spotCode", RepositoryPageRequest.Direction.ASC));
			for (SpotView view : page.items()) {
				String code = view.spot().spotCode();
				if (code.equals(chosen)) {
					return false;
				}
				passedOver |= view.available() || code.equals(held);
			}
			offset += page.limit();
		} while (offset < page.total());
		return passedOver;
	}

	// The caller holds the spot, and this later statement sees a closure that held
	// it first. Take no area lock here: a closure locks areas before spots, so an
	// arrival holding its spot and waiting for an area would deadlock with it.
	private void requireOpenArea(ParkingSpot spot) {
		if (!this.areas.isOpen(spot.parkingAreaCode())) {
			throw new DomainValidationException("PARKING_AREA_CLOSED", "The parking area is closed.",
					Map.of("parkingSpotCode", spot.spotCode()));
		}
	}

	private ParkingSpot required(String spotCode) {
		return this.repository.lockSpot(spotCode).orElseThrow(() -> ParkingFailures.spotNotFound(spotCode));
	}

}
