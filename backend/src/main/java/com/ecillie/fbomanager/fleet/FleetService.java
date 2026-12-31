package com.ecillie.fbomanager.fleet;

import com.ecillie.fbomanager.fleet.FleetModels.FuelTruck;
import com.ecillie.fbomanager.fleet.FleetModels.ServiceVehicle;
import com.ecillie.fbomanager.fleet.FleetModels.ServiceVehicleType;
import com.ecillie.fbomanager.fleet.FleetModels.VehicleFilter;
import com.ecillie.fbomanager.fleet.FleetModels.VehicleStatus;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

public interface FleetService {

	ServiceVehicleType saveType(ServiceVehicleType type, ActorContext actor);

	ServiceVehicle saveVehicle(ServiceVehicle vehicle, ActorContext actor);

	FuelTruck saveFuelTruck(FuelTruck truck, ActorContext actor);

	ServiceVehicle vehicle(String identifier, ActorContext actor);

	RepositoryPage<ServiceVehicle> vehicles(VehicleFilter filter, RepositoryPageRequest page, ActorContext actor);

	RepositoryPage<VehicleStatus> currentStatuses(VehicleFilter filter, RepositoryPageRequest page, ActorContext actor);
}
