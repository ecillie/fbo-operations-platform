package com.ecillie.fbomanager.aircraft;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;

public interface AircraftService {

	AircraftCategory saveCategory(AircraftCategory category, ActorContext actor);

	AircraftOperationType saveOperationType(AircraftOperationType operationType, ActorContext actor);

	AircraftManufacturer saveManufacturer(AircraftManufacturer manufacturer, ActorContext actor);

	AircraftModel saveModel(AircraftModel model, ActorContext actor);

	AircraftModel model(AircraftModelKey key, ActorContext actor);

	List<AircraftModel> modelsByCategory(String categoryCode, ActorContext actor);

	Aircraft saveAircraft(Aircraft aircraft, ActorContext actor);

	Aircraft aircraft(String tailNumber, ActorContext actor);

	RepositoryPage<Aircraft> aircraft(AircraftFilter filter, RepositoryPageRequest page, ActorContext actor);
}
