package com.ecillie.fbomanager.fuel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ecillie.fbomanager.fleet.FleetResourceAccess;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Receipt;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Transfer;
import com.ecillie.fbomanager.fuel.FuelModels.FuelLedgerEntry;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTank;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTransactionType;
import com.ecillie.fbomanager.fuel.FuelModels.TankBalance;
import com.ecillie.fbomanager.fuel.FuelModels.TruckBalance;
import com.ecillie.fbomanager.fuel.internal.DefaultFuelInventoryService;
import com.ecillie.fbomanager.fuel.internal.FuelRepository;
import com.ecillie.fbomanager.persistence.IdempotentCommandExecutor;
import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceWorkflow;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class FuelAdjustmentCapabilityTests {

	private static final IdempotencyKey KEY = new IdempotencyKey("fuel-adjust-unit-key-0001");
	private static final Instant NOW = Instant.parse("2026-08-13T18:00:00Z");
	private static final Adjustment ADJUSTMENT = new Adjustment("Main Tank", null, quantity("-5.000"), "US_GALLON", NOW,
			"Stick reading correction");

	private final FuelRepository repository = mock(FuelRepository.class);
	private final ServiceWorkflow services = mock(ServiceWorkflow.class);
	private final DirectExecutor idempotency = new DirectExecutor();
	private final WorkforceResourceAccess workforce = mock(WorkforceResourceAccess.class);
	private final FuelInventoryService service = new DefaultFuelInventoryService(this.repository,
			mock(FleetResourceAccess.class), this.workforce, this.services, this.idempotency);

	@Test
	void movingFuelDoesNotPermitAdjustingIt() {
		stubHolders();
		ActorContext actor = actor(Capability.FUEL_WRITE);

		assertThatThrownBy(() -> this.service.adjust(ADJUSTMENT, actor, KEY)).isInstanceOfSatisfying(
				DomainAuthorizationException.class,
				failure -> assertThat(failure.code()).isEqualTo("CAPABILITY_REQUIRED"));
		verifyNoInteractions(this.repository);
		assertThat(this.idempotency.executions).isZero();

		this.service.receipt(new Receipt("Main Tank", quantity("25.000"), "US_GALLON", NOW, null), actor, KEY);
		this.service.transfer(new Transfer("Main Tank", "TRUCK_1", quantity("25.000"), "US_GALLON", NOW, null), actor,
				KEY);
		this.service.dispense(new Dispense("TRUCK_1", 20L, quantity("5.000"), "US_GALLON", NOW, null), actor, KEY);
		// One receipt, two transfer legs, and one dispense.
		verify(this.repository, times(4)).append(any());
	}

	@Test
	void theAdjustmentCapabilityPermitsAnAdjustment() {
		stubHolders();

		FuelLedgerEntry entry = this.service.adjust(ADJUSTMENT, actor(Capability.FUEL_ADJUST), KEY).value();

		assertThat(entry.transactionType()).isEqualTo(FuelTransactionType.ADJUSTMENT);
		assertThat(entry.quantityDelta()).isEqualTo(quantity("-5.000"));
		verify(this.repository).append(any());
	}

	@Test
	void everyMovementIsRecordedAgainstTheSignedInWorker() {
		stubHolders();

		movements().forEach(movement -> movement.accept(worker(41L)));

		ArgumentCaptor<FuelLedgerEntry> entries = ArgumentCaptor.forClass(FuelLedgerEntry.class);
		verify(this.repository, times(5)).append(entries.capture());
		assertThat(entries.getAllValues()).extracting(FuelLedgerEntry::recordedByWorkerId).containsOnly(41L);
		verify(this.workforce, times(4)).lockActiveWorker(41L);
		assertThat(this.idempotency.commands).hasSize(4)
				.allSatisfy(command -> assertThat(JsonMapper.builder().build().writeValueAsString(command))
						.contains("\"recordedByWorkerId\":41"));
	}

	@Test
	void anInactiveSignedInWorkerRecordsNothing() {
		stubHolders();
		when(this.workforce.lockActiveWorker(41L))
				.thenThrow(new DomainValidationException("WORKER_INACTIVE", "The worker is not active."));

		movements().forEach(movement -> assertThatThrownBy(() -> movement.accept(worker(41L))).isInstanceOfSatisfying(
				DomainValidationException.class, failure -> assertThat(failure.code()).isEqualTo("WORKER_INACTIVE")));
		verify(this.repository, never()).append(any());
	}

	@Test
	void anActorWhoIsNotAWorkerRecordsNothing() {
		stubHolders();

		movements().forEach(movement -> assertThatThrownBy(() -> movement.accept(worker(null))).isInstanceOfSatisfying(
				DomainAuthorizationException.class,
				failure -> assertThat(failure.code()).isEqualTo("WORKER_IDENTITY_REQUIRED")));
		verifyNoInteractions(this.repository, this.workforce);
		assertThat(this.idempotency.commands).isEmpty();
	}

	/** Receipt, transfer, dispense and adjustment, in that order. */
	private List<Consumer<ActorContext>> movements() {
		return List.of(
				actor -> this.service.receipt(new Receipt("Main Tank", quantity("25.000"), "US_GALLON", NOW, null),
						actor, KEY),
				actor -> this.service.transfer(
						new Transfer("Main Tank", "TRUCK_1", quantity("25.000"), "US_GALLON", NOW, null), actor, KEY),
				actor -> this.service.dispense(new Dispense("TRUCK_1", 20L, quantity("5.000"), "US_GALLON", NOW, null),
						actor, KEY),
				actor -> this.service.adjust(ADJUSTMENT, actor, KEY));
	}

	private static ActorContext worker(Long workerId) {
		return new ActorContext("fuel-unit-actor", Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST), workerId);
	}

	private void stubHolders() {
		TankBalance tank = new TankBalance("Main Tank", "JET_A", quantity("1000.000"), "US_GALLON", quantity("100.000"),
				quantity("900.000"));
		TruckBalance truck = new TruckBalance("TRUCK_1", "JET_A", quantity("500.000"), "US_GALLON", quantity("100.000"),
				quantity("400.000"));
		when(this.repository.lockTankBalance("Main Tank")).thenReturn(Optional.of(tank));
		when(this.repository.findTankBalance("Main Tank")).thenReturn(Optional.of(tank));
		when(this.repository.findTank("Main Tank")).thenReturn(
				Optional.of(new FuelTank("Main Tank", "JET_A", quantity("1000.000"), "US_GALLON", null, true, null)));
		when(this.repository.lockTruckBalance("TRUCK_1")).thenReturn(Optional.of(truck));
		when(this.repository.findTruckBalance("TRUCK_1")).thenReturn(Optional.of(truck));
		when(this.services.lockForWork(20L)).thenReturn(new ServiceRequest(20L, 10L, "FUEL", "JET_A",
				ServiceRequestStatus.IN_PROGRESS, quantity("5.000"), "US_GALLON", null, null, null));
		when(this.repository.append(any())).thenAnswer(invocation -> {
			FuelLedgerEntry entry = invocation.getArgument(0);
			return new FuelLedgerEntry(100L, entry.fuelTypeCode(), entry.fuelTankName(), entry.fuelTruckIdentifier(),
					entry.serviceRequestId(), entry.recordedByWorkerId(), entry.transactionType(),
					entry.quantityDelta(), entry.quantityUnit(), entry.transferGroupId(), entry.occurredAt(),
					entry.notes(), NOW);
		});
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static ActorContext actor(Capability capability) {
		return new ActorContext("fuel-unit-actor", Set.of(capability), 40L);
	}

	private static final class DirectExecutor implements IdempotentCommandExecutor {

		private int executions;
		private final List<Object> commands = new ArrayList<>();

		@Override
		public <T> IdempotentResult<T> execute(String operationId, IdempotencyKey key, Object command,
				ActorContext actor, int responseStatus, Duration retention, Class<T> resultType, Supplier<T> action) {
			this.executions++;
			this.commands.add(command);
			return new IdempotentResult<>(action.get(), responseStatus, false);
		}

		@Override
		public <T> IdempotentResult<T> executeInventory(String operationId, IdempotencyKey key, Object command,
				ActorContext actor, int responseStatus, Class<T> resultType, Function<T, Long> evidenceTransaction,
				Supplier<T> action) {
			this.executions++;
			this.commands.add(command);
			return new IdempotentResult<>(action.get(), responseStatus, false);
		}
	}
}
