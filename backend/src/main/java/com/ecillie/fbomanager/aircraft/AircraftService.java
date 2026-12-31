package com.ecillie.fbomanager.aircraft;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftDetail;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.List;

public interface AircraftService {

	/** Creating a code that already exists is a conflict. */
	AircraftCategory createCategory(AircraftCategory category, ActorContext actor);

	/** Replaces the name and description of the category with this code. */
	AircraftCategory updateCategory(AircraftCategory category, ActorContext actor);

	AircraftCategory category(String code, ActorContext actor);

	RepositoryPage<AircraftCategory> categories(RepositoryPageRequest page, ActorContext actor);

	/** Creating a code that already exists is a conflict. */
	AircraftOperationType createOperationType(AircraftOperationType operationType, ActorContext actor);

	/**
	 * Replaces the name and description of the operation type with this code. The
	 * stored active state is kept; only deactivation and activation change it.
	 */
	AircraftOperationType updateOperationType(AircraftOperationType operationType, ActorContext actor);

	AircraftOperationType operationType(String code, ActorContext actor);

	RepositoryPage<AircraftOperationType> operationTypes(AircraftOperationTypeFilter filter, RepositoryPageRequest page,
			ActorContext actor);

	AircraftOperationType deactivateOperationType(String code, ActorContext actor);

	AircraftOperationType activateOperationType(String code, ActorContext actor);

	/**
	 * Creating a name that already exists, in any letter case, is a conflict. A
	 * name cannot be "." or "..", cannot contain "/", ";", "%", a backslash or a
	 * control character, and never changes.
	 */
	AircraftManufacturer createManufacturer(AircraftManufacturer manufacturer, ActorContext actor);

	AircraftManufacturer manufacturer(String name, ActorContext actor);

	RepositoryPage<AircraftManufacturer> manufacturers(RepositoryPageRequest page, ActorContext actor);

	/**
	 * Creating a key that already exists is a conflict. A model name is restricted
	 * like a manufacturer name.
	 */
	AircraftModel createModel(AircraftModel model, ActorContext actor);

	/**
	 * Replaces the category and ICAO type code of the model with this key. The
	 * stored active state is kept; only deactivation and activation change it.
	 */
	AircraftModel updateModel(AircraftModel model, ActorContext actor);

	AircraftModel model(AircraftModelKey key, ActorContext actor);

	RepositoryPage<AircraftModel> models(AircraftModelFilter filter, RepositoryPageRequest page, ActorContext actor);

	AircraftModel deactivateModel(AircraftModelKey key, ActorContext actor);

	AircraftModel activateModel(AircraftModelKey key, ActorContext actor);

	List<AircraftModel> modelsByCategory(String categoryCode, ActorContext actor);

	/**
	 * Creating a tail number that already exists, in any letter case, is a
	 * conflict. A tail number is 2 to 12 letters, digits or hyphens, does not start
	 * with a hyphen, and never changes. The model, operation type, fuel type, owner
	 * and operator must exist and be active.
	 */
	Aircraft createAircraft(Aircraft aircraft, ActorContext actor);

	/**
	 * Replaces the details of the aircraft with this tail number. A reference that
	 * changes must be active; one that stays may be inactive. The stored active
	 * state is kept; only deactivation and activation change it.
	 */
	Aircraft updateAircraft(Aircraft aircraft, ActorContext actor);

	Aircraft deactivateAircraft(String tailNumber, ActorContext actor);

	Aircraft activateAircraft(String tailNumber, ActorContext actor);

	AircraftDetail aircraft(String tailNumber, ActorContext actor);

	RepositoryPage<Aircraft> aircraft(AircraftFilter filter, RepositoryPageRequest page, ActorContext actor);
}
