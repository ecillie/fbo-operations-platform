package com.ecillie.fbomanager.aircraft;

import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFuelType;
import java.util.Optional;

/**
 * The fuel types aircraft can burn, implemented by the module that owns them.
 * Callers apply their own capability checks.
 */
public interface FuelTypeLookup {

	/** The fuel type with this code, active or not. */
	Optional<AircraftFuelType> findFuelType(String code);
}
