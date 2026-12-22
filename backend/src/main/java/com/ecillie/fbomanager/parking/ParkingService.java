package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotFilter;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;

public interface ParkingService {

	ParkingArea saveArea(ParkingArea area, ActorContext actor);

	ParkingSpot saveSpot(ParkingSpot spot, ActorContext actor);

	ParkingSpot setSpotStatus(String spotCode, OperationalStatus status, ActorContext actor);

	ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference, ActorContext actor);

	ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference, ActorContext actor);

	ParkingSpot spot(String spotCode, ActorContext actor);

	List<ParkingArea> areaTree(ActorContext actor);

	RepositoryPage<ParkingSpot> spots(ParkingSpotFilter filter, RepositoryPageRequest page, ActorContext actor);
}
