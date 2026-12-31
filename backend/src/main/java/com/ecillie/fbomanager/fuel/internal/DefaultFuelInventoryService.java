package com.ecillie.fbomanager.fuel.internal;

import com.ecillie.fbomanager.fleet.FleetResourceAccess;
import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelModels.FuelLedgerEntry;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTank;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTransactionType;
import com.ecillie.fbomanager.fuel.FuelModels.FuelType;
import com.ecillie.fbomanager.fuel.FuelModels.LedgerFilter;
import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.persistence.IdempotentCommandExecutor;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceWorkflow;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultFuelInventoryService implements FuelInventoryService {

	private final FuelRepository repository;
	private final FleetResourceAccess fleet;
	private final WorkforceResourceAccess workforce;
	private final ServiceWorkflow services;
	private final IdempotentCommandExecutor idempotency;

	public DefaultFuelInventoryService(FuelRepository repository, FleetResourceAccess fleet,
			WorkforceResourceAccess workforce, ServiceWorkflow services, IdempotentCommandExecutor idempotency) {
		this.repository = repository;
		this.fleet = fleet;
		this.workforce = workforce;
		this.services = services;
		this.idempotency = idempotency;
	}

	@Override
	@Transactional
	public FuelType saveType(FuelType type, ActorContext actor) {
		actor.require(Capability.FUEL_WRITE);
		return DomainFailures.translate("FUEL_INVENTORY_CONFLICT", () -> this.repository.saveType(type));
	}

	@Override
	@Transactional
	public FuelTank saveTank(FuelTank tank, ActorContext actor) {
		actor.require(Capability.FUEL_WRITE);
		FuelType type = this.repository.findType(tank.fuelTypeCode())
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TYPE_NOT_FOUND", "The fuel type was not found."));
		if (!type.active() || !type.defaultUnit().equals(tank.quantityUnit())
				|| tank.capacity().toBigDecimal().signum() <= 0) {
			throw new DomainValidationException("FUEL_TANK_INVALID",
					"The fuel tank must use an active compatible fuel type, unit, and positive capacity.");
		}
		return DomainFailures.translate("FUEL_INVENTORY_CONFLICT", () -> this.repository.saveTank(tank));
	}

	@Override
	@Transactional
	public IdempotentResult<FuelLedgerEntry> receipt(Receipt command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.FUEL_WRITE);
		long worker = recordingWorker(actor);
		requirePositive(command.quantity());
		return inventory("recordFuelReceipt", key, command, worker, actor, () -> {
			TankBalance tank = lockTank(command.tankName());
			this.workforce.lockActiveWorker(worker);
			validateCompatibility(tank.fuelTypeCode(), tank.quantityUnit(), command.quantityUnit());
			return append(tank.fuelTypeCode(), tank.name(), null, null, worker, FuelTransactionType.RECEIPT,
					command.quantity(), command.quantityUnit(), null, command.occurredAt(), command.notes());
		});
	}

	@Override
	@Transactional
	public IdempotentResult<TransferResult> transfer(Transfer command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.FUEL_WRITE);
		long worker = recordingWorker(actor);
		requirePositive(command.quantity());
		return this.idempotency.executeInventory("transferFuelToTruck", key, new Recorded(command, worker), actor, 201,
				TransferResult.class, result -> result.tankEntry().fuelTransactionId(),
				() -> DomainFailures.translate("FUEL_INVENTORY_CONFLICT", () -> {
					TankBalance tank = lockTank(command.tankName());
					TruckBalance truck = lockTruck(command.truckIdentifier());
					this.fleet.lockActiveVehicle(command.truckIdentifier());
					this.workforce.lockActiveWorker(worker);
					validateCompatibility(tank.fuelTypeCode(), tank.quantityUnit(), command.quantityUnit());
					validateCompatibility(truck.fuelTypeCode(), truck.quantityUnit(), command.quantityUnit());
					if (!tank.fuelTypeCode().equals(truck.fuelTypeCode())) {
						throw compatibility();
					}
					long group = this.repository.nextTransferGroupId();
					FuelLedgerEntry tankEntry = append(tank.fuelTypeCode(), tank.name(), null, null, worker,
							FuelTransactionType.TRANSFER, negative(command.quantity()), command.quantityUnit(), group,
							command.occurredAt(), command.notes());
					FuelLedgerEntry truckEntry = append(truck.fuelTypeCode(), null, truck.serviceVehicleIdentifier(),
							null, worker, FuelTransactionType.TRANSFER, command.quantity(), command.quantityUnit(),
							group, command.occurredAt(), command.notes());
					return new TransferResult(tankEntry, truckEntry, tankBalanceRequired(tank.name()),
							truckBalanceRequired(truck.serviceVehicleIdentifier()));
				}));
	}

	@Override
	@Transactional
	public IdempotentResult<FuelLedgerEntry> dispense(Dispense command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.FUEL_WRITE);
		long worker = recordingWorker(actor);
		requirePositive(command.quantity());
		return inventory("dispenseAircraftFuel", key, command, worker, actor, () -> {
			TruckBalance truck = lockTruck(command.truckIdentifier());
			this.fleet.lockActiveVehicle(command.truckIdentifier());
			ServiceRequest request = this.services.lockForWork(command.serviceRequestId());
			this.workforce.lockActiveWorker(worker);
			validateCompatibility(truck.fuelTypeCode(), truck.quantityUnit(), command.quantityUnit());
			if (request.fuelTypeCode() == null || !request.fuelTypeCode().equals(truck.fuelTypeCode())
					|| !request.quantityUnit().equals(command.quantityUnit())) {
				throw compatibility();
			}
			return append(truck.fuelTypeCode(), null, truck.serviceVehicleIdentifier(), request.serviceRequestId(),
					worker, FuelTransactionType.DISPENSE, negative(command.quantity()), command.quantityUnit(), null,
					command.occurredAt(), command.notes());
		});
	}

	@Override
	@Transactional
	public IdempotentResult<FuelLedgerEntry> adjust(Adjustment command, ActorContext actor, IdempotencyKey key) {
		actor.require(Capability.FUEL_ADJUST);
		long worker = recordingWorker(actor);
		if ((command.tankName() == null) == (command.truckIdentifier() == null) || command.quantityDelta() == null
				|| command.quantityDelta().toBigDecimal().signum() == 0 || command.notes() == null
				|| command.notes().isBlank()) {
			throw new DomainValidationException("FUEL_ADJUSTMENT_INVALID",
					"An adjustment requires one holder, a nonzero quantity, and explanatory notes.");
		}
		return inventory("adjustFuelInventory", key, command, worker, actor, () -> {
			this.workforce.lockActiveWorker(worker);
			if (command.tankName() != null) {
				TankBalance tank = lockTank(command.tankName());
				validateCompatibility(tank.fuelTypeCode(), tank.quantityUnit(), command.quantityUnit());
				return append(tank.fuelTypeCode(), tank.name(), null, null, worker, FuelTransactionType.ADJUSTMENT,
						command.quantityDelta(), command.quantityUnit(), null, command.occurredAt(), command.notes());
			}
			TruckBalance truck = lockTruck(command.truckIdentifier());
			this.fleet.lockActiveVehicle(command.truckIdentifier());
			validateCompatibility(truck.fuelTypeCode(), truck.quantityUnit(), command.quantityUnit());
			return append(truck.fuelTypeCode(), null, truck.serviceVehicleIdentifier(), null, worker,
					FuelTransactionType.ADJUSTMENT, command.quantityDelta(), command.quantityUnit(), null,
					command.occurredAt(), command.notes());
		});
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<FuelType> fuelTypes(Boolean active, RepositoryPageRequest page,
			RepositoryPageRequest.Direction codeOrder, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findTypes(active, page, codeOrder);
	}

	@Override
	@Transactional(readOnly = true)
	public TankBalance tankBalance(String tankName, ActorContext actor) {
		actor.require(Capability.FUEL_READ);
		return tankBalanceRequired(tankName);
	}

	@Override
	@Transactional(readOnly = true)
	public TruckBalance truckBalance(String truckIdentifier, ActorContext actor) {
		actor.require(Capability.FUEL_READ);
		return truckBalanceRequired(truckIdentifier);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<FuelLedgerEntry> ledger(LedgerFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.FUEL_READ);
		return this.repository.findLedger(filter, page);
	}

	private IdempotentResult<FuelLedgerEntry> inventory(String operation, IdempotencyKey key, Object command,
			long worker, ActorContext actor, Supplier<FuelLedgerEntry> action) {
		return this.idempotency.executeInventory(operation, key, new Recorded(command, worker), actor, 201,
				FuelLedgerEntry.class, FuelLedgerEntry::fuelTransactionId,
				() -> DomainFailures.translate("FUEL_INVENTORY_CONFLICT", action));
	}

	private static long recordingWorker(ActorContext actor) {
		if (actor.workerId() == null) {
			throw new DomainAuthorizationException("WORKER_IDENTITY_REQUIRED",
					"Fuel movements can only be recorded by a signed-in worker.", Map.of());
		}
		return actor.workerId();
	}

	private TankBalance lockTank(String name) {
		TankBalance balance = this.repository.lockTankBalance(name)
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TANK_NOT_FOUND", "The fuel tank was not found.",
						Map.of("tankName", name)));
		FuelTank tank = this.repository.findTank(name).orElseThrow();
		if (!tank.active()) {
			throw new DomainValidationException("FUEL_TANK_INACTIVE", "The fuel tank is not active.");
		}
		return balance;
	}

	private TruckBalance lockTruck(String identifier) {
		return this.repository.lockTruckBalance(identifier)
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TRUCK_NOT_FOUND", "The fuel truck was not found.",
						Map.of("vehicleIdentifier", identifier)));
	}

	private FuelLedgerEntry append(String fuelType, String tank, String truck, Long request, long worker,
			FuelTransactionType type, FixedPrecisionQuantity quantity, String unit, Long transfer,
			java.time.Instant occurred, String notes) {
		if (occurred == null) {
			throw new DomainValidationException("FUEL_OCCURRED_AT_REQUIRED",
					"The inventory occurrence time is required.");
		}
		return this.repository.append(new FuelLedgerEntry(null, fuelType, tank, truck, request, worker, type, quantity,
				unit, transfer, occurred, notes, null));
	}

	private TankBalance tankBalanceRequired(String name) {
		return this.repository.findTankBalance(name)
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TANK_NOT_FOUND", "The fuel tank was not found."));
	}

	private TruckBalance truckBalanceRequired(String identifier) {
		return this.repository.findTruckBalance(identifier).orElseThrow(
				() -> new DomainNotFoundException("FUEL_TRUCK_NOT_FOUND", "The fuel truck was not found."));
	}

	private static void validateCompatibility(String fuelType, String holderUnit, String commandUnit) {
		if (commandUnit == null || !holderUnit.equals(commandUnit)) {
			throw compatibility();
		}
	}

	private static DomainValidationException compatibility() {
		return new DomainValidationException("FUEL_COMPATIBILITY_ERROR",
				"The fuel type or quantity unit is incompatible with the inventory holder.");
	}

	private static void requirePositive(FixedPrecisionQuantity quantity) {
		if (quantity == null || quantity.toBigDecimal().signum() <= 0) {
			throw new DomainValidationException("POSITIVE_FUEL_QUANTITY_REQUIRED",
					"A positive fuel quantity is required.");
		}
	}

	private static FixedPrecisionQuantity negative(FixedPrecisionQuantity quantity) {
		return FixedPrecisionQuantity.from(quantity.toBigDecimal().negate());
	}

	/**
	 * What identifies a replay: the command and the worker it is recorded against.
	 */
	private record Recorded(Object command, long recordedByWorkerId) {
	}

}
