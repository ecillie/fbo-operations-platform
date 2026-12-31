package com.ecillie.fbomanager.fuel.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFuelType;
import com.ecillie.fbomanager.aircraft.FuelTypeLookup;
import java.util.Optional;
import org.springframework.stereotype.Component;

// Kept apart from the inventory service, whose dependencies lead back to the
// aircraft service.
@Component
class AircraftFuelTypeLookup implements FuelTypeLookup {

	private final FuelRepository repository;

	AircraftFuelTypeLookup(FuelRepository repository) {
		this.repository = repository;
	}

	@Override
	public Optional<AircraftFuelType> findFuelType(String code) {
		return this.repository.findType(code)
				.map(type -> new AircraftFuelType(type.code(), type.name(), type.defaultUnit(), type.active()));
	}
}
