package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.ParkingQueries;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface ParkingRepository extends ParkingQueries {

	ParkingArea saveArea(ParkingArea area);

	ParkingSpot saveSpot(ParkingSpot spot);

	/** Fails with a unique conflict when the spot code exists. */
	ParkingSpot insertSpot(ParkingSpot spot);

	/** Replaces the area, name, status and notes of the spot with this code. */
	ParkingSpot updateSpot(ParkingSpot spot);

	Optional<SpotView> findSpotView(String spotCode, Set<String> occupiedSpotCodes);

	/**
	 * The area filter includes sub-areas. With a preferred category, the page is
	 * ordered by rank and spot code and the requested sort is not used.
	 */
	RepositoryPage<SpotView> findSpotViews(SpotViewFilter filter, Set<String> occupiedSpotCodes,
			RepositoryPageRequest page);

	ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference);

	ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference);

	Optional<ParkingSpot> findSpot(String spotCode);

	/** Locks the row until the caller's transaction completes. */
	Optional<ParkingSpot> lockSpot(String spotCode);

	List<ParkingArea> findAreaTree();

}
