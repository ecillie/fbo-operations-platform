package com.ecillie.fbomanager.fleet.internal;

import com.ecillie.fbomanager.fleet.FleetModels.FuelTruck;
import com.ecillie.fbomanager.fleet.FleetModels.ServiceVehicle;
import com.ecillie.fbomanager.fleet.FleetModels.ServiceVehicleType;
import com.ecillie.fbomanager.fleet.FleetModels.VehicleFilter;
import com.ecillie.fbomanager.fleet.FleetModels.VehicleStatus;
import com.ecillie.fbomanager.fleet.FleetQueries;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface FleetRepository extends FleetQueries {

	ServiceVehicleType saveType(ServiceVehicleType type);

	Optional<ServiceVehicleType> findType(String code);

	ServiceVehicle saveVehicle(ServiceVehicle vehicle);

	FuelTruck saveFuelTruck(FuelTruck truck);

	Optional<FuelTruck> findFuelTruck(String vehicleIdentifier);

	Optional<ServiceVehicle> findVehicle(String identifier);

	Optional<ServiceVehicle> lockVehicle(String identifier);

	Optional<VehicleStatus> findCurrentStatus(String identifier);

	RepositoryPage<ServiceVehicle> findVehicles(VehicleFilter filter, RepositoryPageRequest page);

}
