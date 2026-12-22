package com.ecillie.fbomanager.operations;

import com.ecillie.fbomanager.fleet.FleetModels.VehicleStatus;
import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerStatus;
import java.time.Instant;
import java.time.LocalDate;

public final class OperationsModels {

	private OperationsModels() {
	}

	public record OperationsDashboard(LocalDate operatingDate, Instant asOf, RepositoryPage<VisitDetail> rampBoard,
			RepositoryPage<ParkingSpot> parking, RepositoryPage<AirportTask> workQueue,
			RepositoryPage<WorkerStatus> workers, RepositoryPage<VehicleStatus> vehicles,
			RepositoryPage<TankBalance> tanks, RepositoryPage<TruckBalance> trucks) {
	}
}
