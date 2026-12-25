package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;
import java.util.Optional;

public interface AircraftRepository {

	AircraftCategory saveCategory(AircraftCategory category);

	AircraftOperationType saveOperationType(AircraftOperationType operationType);

	AircraftManufacturer saveManufacturer(AircraftManufacturer manufacturer);

	AircraftModel saveModel(AircraftModel model);

	Optional<AircraftModel> findModel(AircraftModelKey key);

	List<AircraftModel> findModelsByCategory(String categoryCode);

	Aircraft saveAircraft(Aircraft aircraft);

	Optional<Aircraft> findAircraft(String tailNumber);

	/** Locks an aircraft before creating an active visit. */
	Optional<Aircraft> lockAircraft(String tailNumber);

	RepositoryPage<Aircraft> findAircraft(AircraftFilter filter, RepositoryPageRequest page);
}
