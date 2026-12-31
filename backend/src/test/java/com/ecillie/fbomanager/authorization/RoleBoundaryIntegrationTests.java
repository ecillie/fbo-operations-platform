package com.ecillie.fbomanager.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftService;
import com.ecillie.fbomanager.fleet.FleetModels.ServiceVehicleType;
import com.ecillie.fbomanager.fleet.FleetService;
import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Receipt;
import com.ecillie.fbomanager.fuel.FuelModels.FuelTank;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.ecillie.fbomanager.operations.OperationsService;
import com.ecillie.fbomanager.parking.ParkingAreaService;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.tasks.TaskService;
import com.ecillie.fbomanager.tasks.TaskService.CreateTask;
import com.ecillie.fbomanager.tasks.TaskService.DispatchTask;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceService;
import com.ecillie.fbomanager.workforce.WorkforceService.CreateShift;
import com.ecillie.fbomanager.workforce.WorkforceService.ShiftTransition;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One boundary of each capability family, against the real services, with
 * actors that hold what a signed-in worker of a seeded role holds.
 */
@Testcontainers
// Closed while its database still runs, not from the JVM shutdown hook.
@DirtiesContext
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class RoleBoundaryIntegrationTests {

	private static final Instant NOW = Instant.parse("2026-08-13T18:00:00Z");

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@Autowired
	private AdministrationService administration;

	@Autowired
	private OperationsService operations;

	@Autowired
	private AircraftService aircraft;

	@Autowired
	private ParkingAreaService parkingAreas;

	@Autowired
	private VisitService visits;

	@Autowired
	private ServiceRequestService serviceRequests;

	@Autowired
	private FleetService fleet;

	@Autowired
	private FuelInventoryService fuel;

	@Autowired
	private WorkforceService workforce;

	@Autowired
	private TaskService tasks;

	@Autowired
	private SessionService sessions;

	@Autowired
	private JdbcClient jdbc;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	// Reading airport settings is bounded by AirportSettingsHttpIntegrationTests.
	@Test
	void anAdministratorSavesCustomersAndADispatcherDoesNot() {
		Customer customer = new Customer(null, unique("Customer"), null, null, null, true, null);

		assertRefused(() -> this.administration.createCustomer(customer, actor("DISPATCHER")));
		assertThat(this.administration.createCustomer(customer, actor("ADMINISTRATOR")).customerId()).isNotNull();
	}

	@Test
	void anAdministratorChangesARoleAndAWorkforceManagerDoesNot() {
		long workerId = worker("OPERATOR");
		ActorContext administrator = actor("ADMINISTRATOR");
		Worker operator = this.workforce.worker(workerId, administrator);
		Worker promoted = new Worker(workerId, "DISPATCHER", operator.firstName(), operator.lastName(),
				operator.phone(), operator.email(), true, null);

		assertRefused(() -> this.workforce.saveWorker(promoted, "promotion", actor("WORKFORCE_MANAGER")));
		assertThat(this.workforce.saveWorker(promoted, "promotion", administrator).roleName()).isEqualTo("DISPATCHER");
	}

	// Every seeded role reads operations, so only a role without grants is refused.
	@Test
	void aViewerReadsTheDashboardAndAnUngrantedRoleDoesNot() {
		this.jdbc.sql("""
				INSERT INTO airport_settings (icao_code, name, timezone)
				VALUES ('KTST', 'Synthetic Field', 'UTC') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Synthetic Ungranted') ON CONFLICT DO NOTHING").update();

		assertRefused(() -> this.operations.dashboard(null, actor("Synthetic Ungranted")));
		assertThat(this.operations.dashboard(null, actor("VIEWER")).rampBoard()).isNotNull();
	}

	@Test
	void aDispatcherSavesAircraftRecordsAndAViewerDoesNot() {
		AircraftManufacturer manufacturer = new AircraftManufacturer(unique("Maker"), null);

		assertRefused(() -> this.aircraft.createManufacturer(manufacturer, actor("VIEWER")));
		assertThat(this.aircraft.createManufacturer(manufacturer, actor("DISPATCHER")).name())
				.isEqualTo(manufacturer.name());

		Aircraft stored = this.aircraft.aircraft(tail(), actor("VIEWER")).aircraft();
		long owner = this.administration.createCustomer(
				new Customer(null, unique("Owner"), null, null, null, true, null), actor("ADMINISTRATOR")).customerId();
		Aircraft owned = new Aircraft(stored.tailNumber(), stored.modelKey(), stored.operationTypeCode(),
				stored.fuelTypeCode(), owner, null, null, true, null);

		assertRefused(() -> this.aircraft.updateAircraft(owned, actor("VIEWER")));
		this.aircraft.updateAircraft(owned, actor("DISPATCHER"));
		// Roles that cannot read customers still see the owner's summary.
		assertThat(this.aircraft.aircraft(stored.tailNumber(), actor("VIEWER")).owner().customerId()).isEqualTo(owner);
	}

	@Test
	void aDispatcherCreatesAParkingAreaAndAnOperatorDoesNot() {
		ParkingArea area = new ParkingArea("RAMP_A", null, "Ramp A", null, true, null);

		assertRefused(() -> this.parkingAreas.createArea(area, actor("OPERATOR")));
		assertThat(this.parkingAreas.createArea(area, actor("DISPATCHER")).area().areaCode()).isEqualTo("RAMP_A");
	}

	@Test
	void aDispatcherCreatesVisitsAndServicesAndAnOperatorDoesNot() {
		CreateVisit visit = new CreateVisit(tail(), NOW, NOW.plusSeconds(3600), null);
		ActorContext operator = actor("OPERATOR");
		ActorContext dispatcher = actor("DISPATCHER");

		assertRefused(() -> this.visits.create(visit, operator, key()));
		long visitId = this.visits.create(visit, dispatcher, key()).value().visitId();

		CreateServiceRequest service = new CreateServiceRequest(visitId, "GPU", null, null, null, null, null);
		assertRefused(() -> this.serviceRequests.create(service, operator, key()));
		assertThat(this.serviceRequests.create(service, dispatcher, key()).value().aircraftVisitId())
				.isEqualTo(visitId);
	}

	@Test
	void anAdministratorSavesFleetRecordsAndADispatcherDoesNot() {
		ServiceVehicleType type = new ServiceVehicleType("SYNTHETIC_TUG", "Synthetic Tug", false, null);

		assertRefused(() -> this.fleet.saveType(type, actor("DISPATCHER")));
		assertThat(this.fleet.saveType(type, actor("ADMINISTRATOR")).code()).isEqualTo("SYNTHETIC_TUG");
	}

	@Test
	void anOperatorMovesFuelButDoesNotAdjustIt() {
		String tank = tank();
		ActorContext operator = actor("OPERATOR");
		Adjustment adjustment = new Adjustment(tank, null, quantity("-5.000"), "US_GALLON", NOW, "Stick reading");

		assertRefused(() -> this.fuel.receipt(receipt(tank), actor("VIEWER"), key()));
		this.fuel.receipt(receipt(tank), operator, key());
		assertRefused(() -> this.fuel.adjust(adjustment, operator, key()));
		this.fuel.adjust(adjustment, actor("FUEL_MANAGER"), key());

		assertThat(movements(tank)).isEqualTo(2);
	}

	@Test
	void aWorkforceManagerReadsWorkersAndADispatcherDoesNot() {
		long workerId = worker("OPERATOR");

		assertRefused(() -> this.workforce.worker(workerId, actor("DISPATCHER")));
		assertThat(this.workforce.worker(workerId, actor("WORKFORCE_MANAGER")).workerId()).isEqualTo(workerId);
	}

	@Test
	void aDispatcherCreatesTasksAndAnOperatorDoesNot() {
		CreateTask task = new CreateTask(null, null, "Tow", null, null);

		assertRefused(() -> this.tasks.create(task, actor("OPERATOR"), key()));
		assertThat(this.tasks.create(task, actor("DISPATCHER"), key()).value().taskId()).isNotNull();
	}

	// Sign-in and session refusal of an inactive worker are proven by
	// SessionServiceIntegrationTests.anInactiveWorkerHasNoSession and
	// WorkerAccessChangeIntegrationTests.deactivationRevokesTheSessionsForGood.
	@Test
	void aDeactivatedWorkerIsGivenNoNewWorkAndStartsNone() {
		ActorContext administrator = actor("ADMINISTRATOR");
		ActorContext dispatcher = actor("DISPATCHER");
		long workerId = worker("OPERATOR");
		// Resolved while the worker was active, as by a request already under way.
		ActorContext stale = actorOf(workerId);
		long atWork = shift(workerId, NOW, administrator);
		this.workforce.startShift(new ShiftTransition(atWork, NOW), administrator, key());
		long scheduled = shift(workerId, NOW.plusSeconds(86_400), administrator);
		long taskId = this.tasks.create(new CreateTask(null, null, "Tow", null, null), dispatcher, key()).value()
				.taskId();
		String tank = tank();
		Worker worker = this.workforce.worker(workerId, administrator);
		this.workforce.saveWorker(new Worker(workerId, worker.roleName(), worker.firstName(), worker.lastName(),
				worker.phone(), worker.email(), false, null), "leaver", administrator);

		assertInactive(
				() -> this.tasks.dispatchAndStart(new DispatchTask(taskId, workerId, null, NOW), dispatcher, key()));
		assertInactive(() -> shift(workerId, NOW.plusSeconds(172_800), administrator));
		assertInactive(() -> this.workforce.startShift(new ShiftTransition(scheduled, NOW.plusSeconds(86_400)),
				administrator, key()));
		assertInactive(() -> this.fuel.receipt(receipt(tank), stale, key()));

		assertThat(this.jdbc.sql("SELECT status::text FROM tasks WHERE task_id = :id").param("id", taskId)
				.query(String.class).single()).isEqualTo("PENDING");
		assertThat(this.jdbc.sql("SELECT count(*) FROM worker_shifts WHERE worker_id = :id").param("id", workerId)
				.query(Long.class).single()).isEqualTo(2);
		assertThat(this.jdbc.sql("SELECT status::text FROM worker_shifts WHERE shift_id = :id").param("id", scheduled)
				.query(String.class).single()).isEqualTo("SCHEDULED");
		assertThat(movements(tank)).isZero();
	}

	@Test
	void aFuelMovementReplayedByAnotherWorkerIsRefusedAndRecordsNothing() {
		String tank = tank();
		ActorContext first = actor("OPERATOR");
		ActorContext second = actor("OPERATOR");
		IdempotencyKey key = key();
		this.fuel.receipt(receipt(tank), first, key);

		assertThatThrownBy(() -> this.fuel.receipt(receipt(tank), second, key)).isInstanceOfSatisfying(
				DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));

		assertThat(this.jdbc
				.sql("SELECT recorded_by_worker_id FROM fuel_inventory_transactions WHERE fuel_tank_name = :tank")
				.param("tank", tank).query(Long.class).list()).containsExactly(first.workerId());
	}

	private long worker(String role) {
		return this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name)
				VALUES (:role, 'Synthetic', 'Worker') RETURNING worker_id
				""").param("role", role).query(Long.class).single();
	}

	private ActorContext actor(String role) {
		return actorOf(worker(role));
	}

	private ActorContext actorOf(long workerId) {
		var session = this.sessions.check(this.sessions.create(workerId, null).value(), null).orElseThrow();
		return new ActorContext("worker:" + workerId, session.capabilities(), workerId);
	}

	private long shift(long workerId, Instant start, ActorContext actor) {
		return this.workforce.createShift(new CreateShift(workerId, start, start.plusSeconds(3600), null), actor, key())
				.value().shiftId();
	}

	private String tail() {
		String maker = unique("Maker");
		String tail = "N" + UUID.randomUUID().toString().substring(0, 5).toUpperCase(Locale.ROOT);
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES (:maker)").param("maker", maker).update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES (:maker, 'Model', 'JET')
				""").param("maker", maker).update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, :maker, 'Model', 'GENERAL_AVIATION', 'JET_A')
				""").param("tail", tail).param("maker", maker).update();
		return tail;
	}

	private String tank() {
		return this.fuel
				.saveTank(new FuelTank(unique("Tank"), "JET_A", quantity("1000.000"), "US_GALLON", null, true, null),
						actor("FUEL_MANAGER"))
				.name();
	}

	private long movements(String tank) {
		return this.jdbc.sql("SELECT count(*) FROM fuel_inventory_transactions WHERE fuel_tank_name = :tank")
				.param("tank", tank).query(Long.class).single();
	}

	private static Receipt receipt(String tank) {
		return new Receipt(tank, quantity("25.000"), "US_GALLON", NOW, null);
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static String unique(String prefix) {
		return prefix + " " + UUID.randomUUID();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private static void assertRefused(ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(DomainAuthorizationException.class,
				failure -> assertThat(failure.code()).isEqualTo("CAPABILITY_REQUIRED"));
	}

	private static void assertInactive(ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class,
				failure -> assertThat(failure.code()).isEqualTo("WORKER_INACTIVE"));
	}
}
