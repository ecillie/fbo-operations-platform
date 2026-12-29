package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;
import java.util.Optional;

public interface AircraftRepository {

	AircraftCategory saveCategory(AircraftCategory category);

	AircraftOperationType saveOperationType(AircraftOperationType operationType);

	AircraftCategory insertCategory(AircraftCategory category);

	AircraftCategory updateCategory(AircraftCategory category);

	Optional<AircraftCategory> findCategory(String code);

	/** Locks a category before changing it. */
	Optional<AircraftCategory> lockCategory(String code);

	RepositoryPage<AircraftCategory> findCategories(RepositoryPageRequest page);

	AircraftOperationType insertOperationType(AircraftOperationType operationType);

	AircraftOperationType updateOperationType(AircraftOperationType operationType);

	Optional<AircraftOperationType> findOperationType(String code);

	/** Locks an operation type before changing it. */
	Optional<AircraftOperationType> lockOperationType(String code);

	RepositoryPage<AircraftOperationType> findOperationTypes(AircraftOperationTypeFilter filter,
			RepositoryPageRequest page);

	AircraftManufacturer saveManufacturer(AircraftManufacturer manufacturer);

	AircraftModel saveModel(AircraftModel model);

	AircraftManufacturer insertManufacturer(AircraftManufacturer manufacturer);

	Optional<AircraftManufacturer> findManufacturer(String name);

	RepositoryPage<AircraftManufacturer> findManufacturers(RepositoryPageRequest page);

	AircraftModel insertModel(AircraftModel model);

	AircraftModel updateModel(AircraftModel model);

	Optional<AircraftModel> findModel(AircraftModelKey key);

	/** Locks a model before changing it. */
	Optional<AircraftModel> lockModel(AircraftModelKey key);

	RepositoryPage<AircraftModel> findModels(AircraftModelFilter filter, RepositoryPageRequest page);

	List<AircraftModel> findModelsByCategory(String categoryCode);

	Aircraft saveAircraft(Aircraft aircraft);

	Aircraft insertAircraft(Aircraft aircraft);

	Aircraft updateAircraft(Aircraft aircraft);

	Optional<Aircraft> findAircraft(String tailNumber);

	/** Locks an aircraft before changing it or creating an active visit. */
	Optional<Aircraft> lockAircraft(String tailNumber);

	RepositoryPage<Aircraft> findAircraft(AircraftFilter filter, RepositoryPageRequest page);
}
