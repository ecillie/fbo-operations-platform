package com.ecillie.fbomanager.fuel.internal;

import com.ecillie.fbomanager.fuel.FuelModels.FuelLedgerEntry;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTank;
import com.ecillie.fbomanager.fuel.FuelModels.FuelType;
import com.ecillie.fbomanager.fuel.FuelModels.LedgerFilter;
import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.fuel.FuelQueries;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface FuelRepository extends FuelQueries {

	FuelType saveType(FuelType type);

	Optional<FuelType> findType(String code);

	RepositoryPage<FuelType> findTypes(Boolean active, RepositoryPageRequest page,
			RepositoryPageRequest.Direction codeOrder);

	FuelTank saveTank(FuelTank tank);

	Optional<FuelTank> findTank(String name);

	FuelLedgerEntry append(FuelLedgerEntry entry);

	long nextTransferGroupId();

	Optional<TankBalance> findTankBalance(String tankName);

	Optional<TruckBalance> findTruckBalance(String vehicleIdentifier);

	Optional<TankBalance> lockTankBalance(String tankName);

	Optional<TruckBalance> lockTruckBalance(String vehicleIdentifier);

	RepositoryPage<FuelLedgerEntry> findLedger(LedgerFilter filter, RepositoryPageRequest page);
}
