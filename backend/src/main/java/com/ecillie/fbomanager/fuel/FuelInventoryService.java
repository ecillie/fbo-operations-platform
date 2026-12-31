package com.ecillie.fbomanager.fuel;

import com.ecillie.fbomanager.fuel.FuelModels.FuelLedgerEntry;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTank;
import com.ecillie.fbomanager.fuel.FuelModels.FuelType;
import com.ecillie.fbomanager.fuel.FuelModels.LedgerFilter;
import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Instant;

public interface FuelInventoryService {

	record Receipt(String tankName, FixedPrecisionQuantity quantity, String quantityUnit, Instant occurredAt,
			String notes) {
	}

	record Transfer(String tankName, String truckIdentifier, FixedPrecisionQuantity quantity, String quantityUnit,
			Instant occurredAt, String notes) {
	}

	record Dispense(String truckIdentifier, long serviceRequestId, FixedPrecisionQuantity quantity, String quantityUnit,
			Instant occurredAt, String notes) {
	}

	record Adjustment(String tankName, String truckIdentifier, FixedPrecisionQuantity quantityDelta,
			String quantityUnit, Instant occurredAt, String notes) {
	}

	record TransferResult(FuelLedgerEntry tankEntry, FuelLedgerEntry truckEntry, TankBalance tankBalance,
			TruckBalance truckBalance) {
	}

	FuelType saveType(FuelType type, ActorContext actor);

	FuelTank saveTank(FuelTank tank, ActorContext actor);

	IdempotentResult<FuelLedgerEntry> receipt(Receipt command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<TransferResult> transfer(Transfer command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<FuelLedgerEntry> dispense(Dispense command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<FuelLedgerEntry> adjust(Adjustment command, ActorContext actor, IdempotencyKey key);

	/**
	 * Fuel types for anyone who can read aircraft. A null {@code active} returns
	 * active and inactive ones; {@code codeOrder} orders equal sort values.
	 */
	RepositoryPage<FuelType> fuelTypes(Boolean active, RepositoryPageRequest page,
			RepositoryPageRequest.Direction codeOrder, ActorContext actor);

	TankBalance tankBalance(String tankName, ActorContext actor);

	TruckBalance truckBalance(String truckIdentifier, ActorContext actor);

	RepositoryPage<FuelLedgerEntry> ledger(LedgerFilter filter, RepositoryPageRequest page, ActorContext actor);
}
