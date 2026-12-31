package com.ecillie.fbomanager.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.FboManagerApplication;
import com.ecillie.fbomanager.administration.AdministrationModels;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.administration.internal.AdministrationRepository;
import com.ecillie.fbomanager.aircraft.AircraftModels;
import com.ecillie.fbomanager.aircraft.internal.AircraftRepository;
import com.ecillie.fbomanager.fleet.FleetModels;
import com.ecillie.fbomanager.fleet.internal.FleetRepository;
import com.ecillie.fbomanager.fuel.FuelModels;
import com.ecillie.fbomanager.fuel.internal.FuelRepository;
import com.ecillie.fbomanager.parking.ParkingModels;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository;
import com.ecillie.fbomanager.parking.internal.ParkingPreferenceRepository;
import com.ecillie.fbomanager.parking.internal.ParkingRepository;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.persistence.internal.ExpiredIdempotencyRecordCleanup;
import com.ecillie.fbomanager.services.ServiceModels;
import com.ecillie.fbomanager.services.internal.ServiceRepository;
import com.ecillie.fbomanager.services.internal.ServiceTypeRepository;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.tasks.TaskModels;
import com.ecillie.fbomanager.tasks.internal.TaskRepository;
import com.ecillie.fbomanager.visits.VisitModels;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.internal.VisitRepository;
import com.ecillie.fbomanager.workforce.WorkforceModels;
import com.ecillie.fbomanager.workforce.internal.WorkforceRepository;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class PostgreSqlDataAccessIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");
	private static final String MIGRATION_USER = "fbo_migration_test";
	private static final String MIGRATION_PASSWORD = "migration-test-password";
	private static final AtomicInteger DATABASE_SEQUENCE = new AtomicInteger();

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername(MIGRATION_USER).withPassword(MIGRATION_PASSWORD);

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcClient jdbcClient;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private Clock clock;

	@Autowired
	@Qualifier("airportZoneId") private ZoneId airportZoneId;

	@Autowired
	private AdministrationRepository administrationRepository;

	@Autowired
	private AdministrationService administrationService;

	@Autowired
	private AircraftRepository aircraftRepository;

	@Autowired
	private ParkingRepository parkingRepository;

	@Autowired
	private ParkingAreaRepository parkingAreaRepository;

	@Autowired
	private ParkingPreferenceRepository parkingPreferenceRepository;

	@Autowired
	private VisitRepository visitRepository;

	@Autowired
	private VisitService visitService;

	@Autowired
	private ServiceRepository serviceRepository;

	@Autowired
	private ServiceTypeRepository serviceTypeRepository;

	@Autowired
	private FleetRepository fleetRepository;

	@Autowired
	private FuelRepository fuelRepository;

	@Autowired
	private WorkforceRepository workforceRepository;

	@Autowired
	private TaskRepository taskRepository;

	@Autowired
	private PersistenceExceptionMapper persistenceFailures;

	@Autowired
	private ExpiredIdempotencyRecordCleanup idempotencyCleanup;

	@DynamicPropertySource
	static void databaseProperties(DynamicPropertyRegistry registry) {
		registry.add("fbo.database.url", POSTGRES::getJdbcUrl);
		registry.add("fbo.database.username", POSTGRES::getUsername);
		registry.add("fbo.database.password", POSTGRES::getPassword);
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
		registry.add("spring.flyway.user", POSTGRES::getUsername);
		registry.add("spring.flyway.password", POSTGRES::getPassword);
		registry.add("spring.flyway.placeholders.applicationRole", POSTGRES::getUsername);
	}

	@Test
	void springDataAccessComponentsShareTheManagedHikariDataSourceAndJpaTransactionManager() {
		assertThat(this.dataSource).isInstanceOf(HikariDataSource.class);
		HikariDataSource hikari = (HikariDataSource) this.dataSource;
		assertThat(hikari.getMaximumPoolSize()).isEqualTo(10);
		assertThat(hikari.getMinimumIdle()).isEqualTo(2);
		assertThat(hikari.getConnectionTimeout()).isEqualTo(30_000);

		assertThat(this.transactionManager).isInstanceOf(JpaTransactionManager.class);
		assertThat(((JpaTransactionManager) this.transactionManager).getDataSource()).isSameAs(this.dataSource);
		assertThat(this.entityManagerFactory.getProperties()).containsEntry("hibernate.hbm2ddl.auto", "validate");
		assertThat(this.clock.getZone()).isEqualTo(ZoneId.of("Z"));
		assertThat(this.airportZoneId).isEqualTo(ZoneId.of("America/New_York"));

		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		transaction.executeWithoutResult(status -> {
			this.jdbcClient.sql("INSERT INTO customers (name) VALUES ('Rollback Probe')").update();
			Number visibleThroughJpa = (Number) this.entityManager
					.createNativeQuery("SELECT count(*) FROM customers WHERE name = 'Rollback Probe'")
					.getSingleResult();
			assertThat(visibleThroughJpa.longValue()).isOne();
			status.setRollbackOnly();
		});

		Long countAfterRollback = this.jdbcClient.sql("SELECT count(*) FROM customers WHERE name = 'Rollback Probe'")
				.query(Long.class).single();
		assertThat(countAfterRollback).isZero();
	}

	@Test
	void repositoriesRoundTripTheCompleteOperationalModelAndDerivedViewsWithoutLoss() {
		Instant occurredAt = Instant.parse("2026-08-13T18:03:27.123456Z");
		RepositoryPageRequest firstPage = new RepositoryPageRequest(0, 25, "customerId", Direction.ASC);

		AdministrationModels.AirportSettings airport = this.administrationRepository
				.saveAirportSettings(new AdministrationModels.AirportSettings(" kttn ", "Repository Test Airport",
						"ttn", ZoneId.of("America/New_York"), null));
		assertThat(airport.icaoCode()).isEqualTo("KTTN");
		AdministrationModels.Customer customer = this.administrationRepository
				.saveCustomer(new AdministrationModels.Customer(null, "Repository Customer", null, "OWNER@EXAMPLE.COM",
						null, true, null));
		assertThat(customer.email()).isEqualTo("owner@example.com");
		assertThat(this.administrationRepository
				.findCustomers(new AdministrationModels.CustomerFilter(true, "Repository"), firstPage).items())
				.extracting(AdministrationModels.Customer::customerId).contains(customer.customerId());

		this.fuelRepository.saveType(new FuelModels.FuelType("test_jet_a", "Test Jet A", "us_gallon", true, null));
		this.aircraftRepository.saveCategory(new AircraftModels.AircraftCategory("test_jet", "Test Jet", null, null));
		this.aircraftRepository.saveOperationType(
				new AircraftModels.AircraftOperationType("test_charter", "Test Charter", null, true, null));
		this.aircraftRepository.saveManufacturer(new AircraftModels.AircraftManufacturer("Test Manufacturer", null));
		AircraftModels.AircraftModelKey modelKey = new AircraftModels.AircraftModelKey("Test Manufacturer", "Model 8");
		this.aircraftRepository.saveModel(new AircraftModels.AircraftModel(modelKey, "test_jet", "T008", true, null));
		AircraftModels.Aircraft aircraft = this.aircraftRepository.saveAircraft(new AircraftModels.Aircraft(" n800it ",
				modelKey, "test_charter", "test_jet_a", customer.customerId(), null, null, true, null));
		assertThat(this.aircraftRepository.findModel(modelKey)).isPresent();
		assertThat(this.aircraftRepository
				.findAircraft(new AircraftModels.AircraftFilter(true, "TEST_CHARTER", "TEST_JET", "800"),
						new RepositoryPageRequest(0, 10, "tailNumber", Direction.ASC))
				.items()).containsExactly(aircraft);

		ParkingModels.ParkingArea rootArea = this.parkingAreaRepository
				.insertArea(new ParkingModels.ParkingArea("test_ramp", null, "Test Ramp", null, true, null));
		this.parkingAreaRepository.insertArea(
				new ParkingModels.ParkingArea("test_ramp_east", rootArea.areaCode(), "East", null, true, null));
		ParkingModels.ParkingSpot spot = this.parkingRepository.insertSpot(new ParkingModels.ParkingSpot("test_spot_8",
				"test_ramp_east", "Spot 8", OperationalStatus.AVAILABLE, null, null));
		this.parkingPreferenceRepository.saveAreaPreference(
				new ParkingModels.ParkingAreaPreference("test_ramp_east", "test_jet", (short) 2, null));
		this.parkingPreferenceRepository.saveSpotPreference(
				new ParkingModels.ParkingSpotPreference(spot.spotCode(), "test_jet", (short) 1, null));
		assertThat(this.parkingAreaRepository.findAreas()).extracting(state -> state.area().areaCode())
				.containsSubsequence("TEST_RAMP", "TEST_RAMP_EAST");
		assertThat(this.parkingRepository
				.findSpots(new ParkingModels.ParkingSpotFilter(null, OperationalStatus.AVAILABLE, "test_jet"),
						new RepositoryPageRequest(0, 10, "spotCode", Direction.ASC))
				.items()).contains(spot);

		VisitModels.AircraftVisit visit = this.visitRepository.save(new VisitModels.AircraftVisit(null,
				aircraft.tailNumber(), spot.spotCode(), VisitModels.VisitStatus.ON_RAMP, occurredAt.minusSeconds(600),
				occurredAt, occurredAt.plusSeconds(3600), null, null, null));
		VisitModels.VisitDetail detail = this.visitRepository.findDetail(visit.visitId()).orElseThrow();
		assertThat(detail.manufacturerName()).isEqualTo(modelKey.manufacturerName());
		assertThat(detail.parkingAreaCode()).isEqualTo("TEST_RAMP_EAST");
		assertThat(detail.visit().actualArrivalAt()).isEqualTo(occurredAt);
		assertThat(
				this.visitRepository
						.findOperationalDetails(
								new VisitModels.VisitFilter(List.of(VisitModels.VisitStatus.ON_RAMP), null,
										spot.spotCode(), null, null),
								new RepositoryPageRequest(0, 10, "estimatedArrivalAt", Direction.ASC))
						.items())
				.contains(detail);

		this.serviceTypeRepository
				.insertType(new ServiceModels.ServiceType("test_fuel", "Test Fuel", true, "us_gallon", true, null));
		ServiceModels.ServiceRequest request = this.serviceRepository.saveRequest(new ServiceModels.ServiceRequest(null,
				visit.visitId(), "test_fuel", "test_jet_a", ServiceModels.ServiceRequestStatus.REQUESTED,
				new FixedPrecisionQuantity("125.125"), "us_gallon", null, null, null));
		assertThat(this.serviceRepository.findRequests(
				new ServiceModels.ServiceRequestFilter(visit.visitId(),
						List.of(ServiceModels.ServiceRequestStatus.REQUESTED), "test_fuel"),
				new RepositoryPageRequest(0, 10, "serviceRequestId", Direction.ASC)).items())
				.containsExactly(new ServiceModels.QueuedServiceRequest(request, aircraft.tailNumber(), visit.status(),
						spot.spotCode()));

		this.fleetRepository
				.saveType(new FleetModels.ServiceVehicleType("test_fuel_truck", "Test Fuel Truck", true, null));
		FleetModels.ServiceVehicle vehicle = this.fleetRepository.saveVehicle(new FleetModels.ServiceVehicle("truck_8",
				"test_fuel_truck", OperationalStatus.AVAILABLE, null, true, null));
		this.fleetRepository.saveFuelTruck(new FleetModels.FuelTruck(vehicle.identifier(), "test_jet_a",
				new FixedPrecisionQuantity("1000.000"), "us_gallon", null));

		this.workforceRepository.saveRole(new WorkforceModels.Role("TEST_OPERATOR", "Repository test role", null));
		WorkforceModels.Worker worker = this.workforceRepository.saveWorker(new WorkforceModels.Worker(null,
				"TEST_OPERATOR", "Ada", "Repository", null, "ada.repository@example.com", true, null));
		WorkforceModels.WorkerShift shift = this.workforceRepository.saveShift(new WorkforceModels.WorkerShift(null,
				worker.workerId(), occurredAt.minusSeconds(3600), occurredAt.plusSeconds(3600),
				occurredAt.minusSeconds(1800), null, WorkforceModels.WorkerShiftStatus.IN_PROGRESS, null, null));
		assertThat(this.workforceRepository.findShifts(worker.workerId(), occurredAt.minusSeconds(7200),
				occurredAt.plusSeconds(7200), new RepositoryPageRequest(0, 10, "scheduledStartAt", Direction.ASC))
				.items()).containsExactly(shift);

		TaskModels.AirportTask task = this.taskRepository.save(new TaskModels.AirportTask(null, visit.visitId(),
				request.serviceRequestId(), vehicle.identifier(), worker.workerId(), "Fuel aircraft", null,
				TaskModels.TaskStatus.IN_PROGRESS, occurredAt.plusSeconds(1800), occurredAt, null, null));
		assertThat(this.taskRepository.findTasks(
				new TaskModels.TaskFilter(visit.visitId(), request.serviceRequestId(), worker.workerId(),
						vehicle.identifier(), List.of(TaskModels.TaskStatus.IN_PROGRESS), null, null),
				new RepositoryPageRequest(0, 10, "dueAt", Direction.ASC)).items()).containsExactly(task);
		VisitModels.OperationalVisitDetail operationalDetail = this.visitRepository
				.findOperationalDetail(visit.visitId()).orElseThrow();
		assertThat(operationalDetail.services()).singleElement()
				.extracting(VisitModels.ServiceSummary::serviceRequestId).isEqualTo(request.serviceRequestId());
		assertThat(operationalDetail.tasks()).singleElement().extracting(VisitModels.TaskSummary::taskId)
				.isEqualTo(task.taskId());
		assertThat(
				this.fleetRepository.findCurrentStatuses(new FleetModels.VehicleFilter(true, null, "test_fuel_truck"),
						new RepositoryPageRequest(0, 10, "identifier", Direction.ASC)).items())
				.singleElement().satisfies(status -> {
					assertThat(status.currentStatus()).isEqualTo(FleetModels.VehicleCurrentState.AT_AIRCRAFT);
					assertThat(status.currentTaskId()).isEqualTo(task.taskId());
				});
		assertThat(this.workforceRepository.findCurrentStatuses(
				new WorkforceModels.WorkerFilter(true, "TEST_OPERATOR",
						List.of(WorkforceModels.WorkerShiftStatus.IN_PROGRESS), "Ada"),
				new RepositoryPageRequest(0, 10, "workerId", Direction.ASC)).items()).singleElement()
				.satisfies(status -> {
					assertThat(status.atWork()).isTrue();
					assertThat(status.currentTaskId()).isEqualTo(task.taskId());
				});

		FuelModels.FuelTank tank = this.fuelRepository.saveTank(new FuelModels.FuelTank("Test Tank 8", "test_jet_a",
				new FixedPrecisionQuantity("5000.000"), "us_gallon", null, true, null));
		FuelModels.FuelLedgerEntry tankEntry = this.fuelRepository
				.append(new FuelModels.FuelLedgerEntry(null, "test_jet_a", tank.name(), null, null, worker.workerId(),
						FuelModels.FuelTransactionType.OPENING_BALANCE, new FixedPrecisionQuantity("1234.567"),
						"us_gallon", null, occurredAt, null, null));
		this.fuelRepository.append(new FuelModels.FuelLedgerEntry(null, "test_jet_a", null, vehicle.identifier(), null,
				worker.workerId(), FuelModels.FuelTransactionType.OPENING_BALANCE,
				new FixedPrecisionQuantity("500.125"), "us_gallon", null, occurredAt, null, null));
		assertThat(tankEntry.occurredAt()).isEqualTo(occurredAt);
		assertThat(this.fuelRepository.findTankBalance(tank.name()).orElseThrow().currentQuantity().value())
				.isEqualTo("1234.567");
		assertThat(this.fuelRepository.findTruckBalance(vehicle.identifier()).orElseThrow().currentQuantity().value())
				.isEqualTo("500.125");
		assertThat(this.fuelRepository.findLedger(new FuelModels.LedgerFilter(tank.name(), null, null, null, null),
				new RepositoryPageRequest(0, 10, "occurredAt", Direction.ASC)).items()).containsExactly(tankEntry);

		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		transaction.executeWithoutResult(status -> {
			assertThat(this.parkingRepository.lockSpot(spot.spotCode())).isPresent();
			assertThat(this.visitRepository.lock(visit.visitId())).isPresent();
			assertThat(this.serviceRepository.lockRequest(request.serviceRequestId())).isPresent();
			assertThat(this.fleetRepository.lockVehicle(vehicle.identifier())).isPresent();
			assertThat(this.workforceRepository.lockWorker(worker.workerId())).isPresent();
			assertThat(this.taskRepository.lockForAssignment(task.taskId())).isPresent();
			assertThat(this.fuelRepository.lockTankBalance(tank.name())).isPresent();
			assertThat(this.fuelRepository.lockTruckBalance(vehicle.identifier())).isPresent();
		});
	}

	@Test
	void repositoriesTranslateConstraintsAndParticipateInCallerRollback() {
		WorkforceModels.Worker first = this.workforceRepository.saveWorker(new WorkforceModels.Worker(null, "OPERATOR",
				"Constraint", "One", null, "repository.constraint@example.com", true, null));
		assertThat(first.workerId()).isPositive();
		assertThatThrownBy(() -> this.workforceRepository.saveWorker(new WorkforceModels.Worker(null, "OPERATOR",
				"Constraint", "Two", null, "REPOSITORY.CONSTRAINT@EXAMPLE.COM", true, null)))
				.isInstanceOf(PersistenceFailure.class)
				.satisfies(failure -> assertThat(((PersistenceFailure) failure).kind())
						.isEqualTo(PersistenceFailure.Kind.UNIQUE_CONFLICT));

		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		long rolledBackId = transaction.execute(status -> {
			AdministrationModels.Customer customer = this.administrationRepository.saveCustomer(
					new AdministrationModels.Customer(null, "Repository Rollback", null, null, null, true, null));
			status.setRollbackOnly();
			return customer.customerId();
		});
		assertThat(this.administrationRepository.findCustomer(rolledBackId)).isEmpty();
	}

	@Test
	void savingACustomerNameThatDiffersOnlyByCaseOrSurroundingSpaceIsAConflict() {
		ActorContext actor = new ActorContext("integration-administrator",
				java.util.Set.of(Capability.ADMINISTRATION_WRITE));
		this.administrationService.createCustomer(customerNamed(null, "Duplicate Probe Aviation"), actor);
		Long otherId = this.administrationService.createCustomer(customerNamed(null, "Other Probe Aviation"), actor)
				.customerId();

		for (AdministrationModels.Customer duplicate : List.of(customerNamed(null, "DUPLICATE probe aviation"),
				customerNamed(null, "  Duplicate Probe Aviation\t"),
				customerNamed(otherId, " duplicate probe aviation "))) {
			assertThatThrownBy(() -> {
				if (duplicate.customerId() == null) {
					this.administrationService.createCustomer(duplicate, actor);
				} else {
					this.administrationService.updateCustomer(duplicate, actor);
				}
			}).isInstanceOf(DomainConflictException.class)
					.satisfies(failure -> assertThat(((DomainConflictException) failure).code())
							.isEqualTo("ADMINISTRATION_CONFLICT"));
		}
		assertThat(this.jdbcClient.sql("SELECT name FROM customers WHERE name ILIKE '%Probe Aviation' ORDER BY name")
				.query(String.class).list()).containsExactly("Duplicate Probe Aviation", "Other Probe Aviation");
	}

	private static AdministrationModels.Customer customerNamed(Long customerId, String name) {
		return new AdministrationModels.Customer(customerId, name, null, null, null, true, null);
	}

	@Test
	void mapperClassifiesTriggerRulesStatementTimeoutsAndMissingIdempotencyExpiry() {
		assertThat(kindOf(() -> this.jdbcClient.sql("DO $$ BEGIN RAISE EXCEPTION 'rule broken'; END $$").update()))
				.isEqualTo(PersistenceFailure.Kind.CHECK_VIOLATION);

		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		assertThat(kindOf(() -> transaction.execute(status -> {
			this.jdbcClient.sql("SET LOCAL statement_timeout = 50").update();
			return this.jdbcClient.sql("SELECT pg_sleep(2)").query().singleValue();
		}))).isEqualTo(PersistenceFailure.Kind.TIMEOUT);

		Instant now = Instant.now(this.clock);
		assertThat(kindOf(() -> insertIdempotencyRecord("mapper-null-expiry-0001", now, null)))
				.isEqualTo(PersistenceFailure.Kind.CHECK_VIOLATION);
	}

	@Test
	void expiredIdempotencyCleanupDeletesOnlyExpiredOrdinaryRecords() {
		Instant now = Instant.now(this.clock);
		insertIdempotencyRecord("cleanup-expired-key-0001", now.minus(Duration.ofDays(3)),
				now.minus(Duration.ofDays(1)));
		insertIdempotencyRecord("cleanup-current-key-0001", now, now.plus(Duration.ofDays(1)));

		assertThat(this.idempotencyCleanup.deleteExpired()).isGreaterThanOrEqualTo(1);

		assertThat(this.jdbcClient
				.sql("SELECT idempotency_key FROM idempotency_records WHERE idempotency_key LIKE 'cleanup-%'")
				.query(String.class).list()).containsExactly("cleanup-current-key-0001");
	}

	private PersistenceFailure.Kind kindOf(Runnable databaseCall) {
		try {
			databaseCall.run();
		} catch (RuntimeException failure) {
			return this.persistenceFailures.map(failure).kind();
		}
		throw new AssertionError("Expected the database call to fail");
	}

	private int insertIdempotencyRecord(String key, Instant completedAt, Instant expiresAt) {
		return this.jdbcClient.sql("""
				INSERT INTO idempotency_records (api_version, operation_id, idempotency_key, command_fingerprint,
				    response_status, response_body, completed_at, expires_at)
				VALUES ('v1', 'testOperation', :key, :fingerprint, 200, '{}'::jsonb, :completed, :expires)
				""").param("key", key).param("fingerprint", "0".repeat(64))
				.param("completed", completedAt.atOffset(ZoneOffset.UTC))
				.param("expires", expiresAt == null ? null : expiresAt.atOffset(ZoneOffset.UTC),
						java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
				.update();
	}

	@Test
	void applicationServiceCommitsOneIdempotentEffectAndRollsBackAConflictingClaim() {
		this.aircraftRepository
				.saveManufacturer(new AircraftModels.AircraftManufacturer("Workflow Manufacturer", null));
		AircraftModels.AircraftModelKey modelKey = new AircraftModels.AircraftModelKey("Workflow Manufacturer",
				"Workflow Model");
		this.aircraftRepository.saveModel(new AircraftModels.AircraftModel(modelKey, "JET", "WF01", true, null));
		this.aircraftRepository.saveAircraft(new AircraftModels.Aircraft("N700WF", modelKey, "GENERAL_AVIATION",
				"JET_A", null, null, null, true, null));
		ActorContext actor = new ActorContext("integration-dispatcher", java.util.Set.of(Capability.VISITS_WRITE));
		VisitService.CreateVisit command = new VisitService.CreateVisit("N700WF", Instant.parse("2026-08-15T12:00:00Z"),
				Instant.parse("2026-08-15T14:00:00Z"), null);
		IdempotencyKey committedKey = new IdempotencyKey("workflow-create-0001");

		var created = this.visitService.create(command, actor, committedKey);
		var replayed = this.visitService.create(command, actor, committedKey);

		assertThat(created.replayed()).isFalse();
		assertThat(replayed.replayed()).isTrue();
		assertThat(replayed.value().visitId()).isEqualTo(created.value().visitId());
		assertThat(this.jdbcClient.sql("SELECT count(*) FROM aircraft_visits WHERE tail_number = 'N700WF'")
				.query(Long.class).single()).isOne();
		IdempotencyKey conflictingKey = new IdempotencyKey("workflow-create-0002");
		assertThatThrownBy(() -> this.visitService.create(command, actor, conflictingKey))
				.isInstanceOf(DomainConflictException.class)
				.satisfies(failure -> assertThat(((DomainConflictException) failure).code())
						.isEqualTo("AIRCRAFT_ALREADY_ACTIVE"));
		assertThat(this.jdbcClient.sql("SELECT count(*) FROM idempotency_records WHERE idempotency_key = :key")
				.param("key", conflictingKey.value()).query(Long.class).single()).isZero();
	}

	@Test
	void emptyPostgreSql18DatabaseMigratesWithoutLosingBaselineObjectsAndUsesLeastPrivilegeRole() throws Exception {
		TestDatabase database = createDatabase("empty");
		Flyway flyway = flyway(database, false);

		MigrateResult result = flyway.migrate();

		assertThat(result.success).isTrue();
		assertThat(result.migrationsExecuted).isEqualTo(9);
		assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
		try (Connection owner = database.ownerConnection()) {
			assertThat(integer(owner, "SELECT current_setting('server_version_num')::integer / 10000")).isEqualTo(18);
			assertThat(names(owner,
					"SELECT typname FROM pg_type JOIN pg_namespace ON pg_namespace.oid = pg_type.typnamespace "
							+ "WHERE pg_namespace.nspname = 'public' AND pg_type.typtype = 'e' ORDER BY typname"))
					.containsExactly("fuel_transaction_type", "operational_status", "service_request_status",
							"task_status", "visit_status", "worker_shift_status");
			assertThat(names(owner, "SELECT viewname FROM pg_views WHERE schemaname = 'public' ORDER BY viewname"))
					.containsExactly("fuel_tank_balances", "fuel_truck_balances", "service_vehicle_current_status",
							"worker_current_status");
			assertThat(names(owner,
					"SELECT proname FROM pg_proc JOIN pg_namespace ON pg_namespace.oid = pg_proc.pronamespace "
							+ "WHERE pg_namespace.nspname = 'public' ORDER BY proname"))
					.contains("prevent_parking_area_cycle", "validate_visit_parking", "prevent_fuel_inventory_mutation",
							"validate_fuel_inventory_transaction");
			assertThat(names(owner,
					"SELECT tgname FROM pg_trigger JOIN pg_class ON pg_class.oid = pg_trigger.tgrelid "
							+ "JOIN pg_namespace ON pg_namespace.oid = pg_class.relnamespace "
							+ "WHERE pg_namespace.nspname = 'public' AND NOT tgisinternal ORDER BY tgname"))
					.contains("aircraft_visits_validate_parking", "fuel_inventory_transactions_append_only");
			assertThat(string(owner,
					"SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' "
							+ "AND indexname = 'aircraft_visits_one_active_per_aircraft_uq'"))
					.contains("WHERE", "status");
			assertThat(integer(owner,
					"SELECT count(*) FROM information_schema.table_constraints WHERE constraint_schema = 'public' "
							+ "AND constraint_name IN ('fuel_inventory_transactions_one_holder_ck', "
							+ "'idempotency_records_retention_ck')"))
					.isEqualTo(2);
			assertReferenceData(owner);
		}

		try (Connection application = database.applicationConnection()) {
			assertRoleCapabilities(application);
			try (Statement statement = application.createStatement()) {
				for (String mutation : List.of("INSERT INTO role_capabilities VALUES ('VIEWER', 'FUEL_WRITE')",
						"UPDATE role_capabilities SET capability = 'FUEL_WRITE'", "DELETE FROM role_capabilities",
						"TRUNCATE role_capabilities")) {
					assertThatThrownBy(() -> statement.execute(mutation)).isInstanceOf(SQLException.class)
							.hasMessageContaining("permission denied");
				}
			}
			assertThat(bool(application, "SELECT has_schema_privilege(current_user, 'public', 'CREATE')")).isFalse();
			assertThat(bool(application,
					"SELECT has_table_privilege(current_user, 'public.customers', 'SELECT, INSERT, UPDATE, DELETE')"))
					.isTrue();
			assertThat(bool(application,
					"SELECT has_table_privilege(current_user, 'public.flyway_schema_history', 'SELECT')")).isFalse();
			assertThat(bool(application,
					"SELECT has_table_privilege(current_user, 'public.fuel_inventory_transactions', 'UPDATE')"))
					.isFalse();
			try (Statement statement = application.createStatement()) {
				assertThat(statement.executeUpdate("INSERT INTO customers (name) VALUES ('Application Grant Probe')"))
						.isOne();
				assertThatThrownBy(() -> statement.execute("CREATE TABLE forbidden_schema_change (id integer)"))
						.isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
			}
		}
	}

	@Test
	void committedBaselineFixtureUpgradesAndReferenceSeedCanRerunWithoutChangingState() throws Exception {
		TestDatabase database = createDatabase("upgrade");
		try (Connection owner = database.ownerConnection(); Statement statement = owner.createStatement()) {
			statement.execute(normalizedBaseline());
		}

		Flyway flyway = flyway(database, true);
		MigrateResult result = flyway.migrate();

		assertThat(result.success).isTrue();
		assertThat(result.migrationsExecuted).isEqualTo(8);
		assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

		try (Connection owner = database.ownerConnection()) {
			assertThat(names(owner,
					"SELECT version FROM flyway_schema_history "
							+ "WHERE success AND version IS NOT NULL ORDER BY installed_rank"))
					.containsExactly("1", "2", "3", "4", "5", "6", "7", "8");
			assertThat(bool(owner, "SELECT to_regclass('public.idempotency_records') IS NOT NULL")).isTrue();
			assertThat(bool(owner, "SELECT to_regclass('public.audit_events') IS NOT NULL")).isTrue();
			assertThat(bool(owner, "SELECT to_regclass('public.worker_identities') IS NOT NULL")).isTrue();
			assertThat(bool(owner, "SELECT to_regclass('public.application_sessions') IS NOT NULL")).isTrue();
			Map<String, String> before = referenceDataSnapshot(owner);
			ScriptUtils.executeSqlScript(owner, new ClassPathResource("db/migration/R__reference_data.sql"));
			Map<String, String> after = referenceDataSnapshot(owner);
			assertThat(after).isEqualTo(before);

			try (Statement statement = owner.createStatement()) {
				statement.execute("INSERT INTO roles (name) VALUES ('Line Technician')");
				statement.execute("INSERT INTO role_capabilities (role_name, capability) "
						+ "VALUES ('VIEWER', 'FUEL_WRITE'), ('Line Technician', 'FUEL_WRITE')");
			}
			ScriptUtils.executeSqlScript(owner, new ClassPathResource("db/migration/R__reference_data.sql"));
			assertThat(names(owner,
					"SELECT role_name || ' ' || capability FROM role_capabilities "
							+ "WHERE role_name IN ('VIEWER', 'Line Technician') AND capability = 'FUEL_WRITE'"))
					.containsExactly("Line Technician FUEL_WRITE");

			try (Statement statement = owner.createStatement()) {
				assertThat(statement.executeUpdate("DELETE FROM role_capabilities WHERE role_name = 'Line Technician'"))
						.isOne();
			}
		}
		try (Connection application = database.applicationConnection()) {
			assertRoleCapabilities(application);
		}
	}

	@Test
	void reseedingKeepsOperatorEditsToSeededCatalogsAndAddsMissingServiceTypes() throws Exception {
		TestDatabase database = createDatabase("reseed");
		flyway(database, false).migrate();

		try (Connection owner = database.ownerConnection(); Statement statement = owner.createStatement()) {
			assertThat(names(owner, "SELECT code FROM aircraft_categories")).containsExactlyInAnyOrder("JET",
					"TURBOPROP", "PISTON", "HELICOPTER");
			assertThat(names(owner, "SELECT code FROM aircraft_operation_types"))
					.containsExactlyInAnyOrder("COMMERCIAL", "GENERAL_AVIATION", "MEDICAL", "MILITARY");
			assertThat(statement.executeUpdate(
					"UPDATE aircraft_categories SET name = 'Business Jet', description = NULL WHERE code = 'JET'"))
					.isOne();
			assertThat(statement.executeUpdate("UPDATE aircraft_operation_types "
					+ "SET name = 'Air Ambulance', description = NULL, is_active = FALSE WHERE code = 'MEDICAL'"))
					.isOne();
			assertThat(statement.executeUpdate("UPDATE service_types SET name = 'Toilet Service', "
					+ "default_unit = 'US_GALLON', is_active = FALSE WHERE code = 'LAVATORY'")).isOne();
			Map<String, String> edited = referenceDataSnapshot(owner);

			ScriptUtils.executeSqlScript(owner, new ClassPathResource("db/migration/R__reference_data.sql"));

			assertThat(referenceDataSnapshot(owner)).isEqualTo(edited);

			assertThat(statement.executeUpdate("DELETE FROM service_types WHERE code = 'GPU'")).isOne();

			ScriptUtils.executeSqlScript(owner, new ClassPathResource("db/migration/R__reference_data.sql"));

			assertThat(string(owner, "SELECT name FROM service_types WHERE code = 'GPU'"))
					.isEqualTo("Ground Power Unit");
		}
	}

	@Test
	void customerNameMigrationFailsOnExistingDuplicatesAndLeavesTheDataUnchanged() throws Exception {
		TestDatabase database = createDatabase("duplicates");
		Flyway flyway = flyway(database, false);
		Flyway.configure().configuration(flyway.getConfiguration()).target("7").load().migrate();

		try (Connection owner = database.ownerConnection(); Statement statement = owner.createStatement()) {
			assertThat(statement.executeUpdate("INSERT INTO customers (name) VALUES ('Acme Air'), ('ACME AIR')"))
					.isEqualTo(2);
			String rows = "SELECT c::text FROM customers c ORDER BY customer_id";
			List<String> before = names(owner, rows);

			assertThatThrownBy(flyway::migrate).isInstanceOf(FlywayException.class)
					.hasMessageContaining("customers_name_uq");

			assertThat(names(owner, rows)).isEqualTo(before);
			assertThat(bool(owner, "SELECT to_regclass('public.customers_name_uq') IS NULL")).isTrue();
			assertThat(integer(owner, "SELECT count(*) FROM flyway_schema_history WHERE version = '8'")).isZero();
		}
	}

	@Test
	void flywayV1IsTheCommittedHistoricalBaselineConvertedFromPsqlToFlyway() throws Exception {
		String migration = new ClassPathResource("db/migration/V1__baseline_schema.sql")
				.getContentAsString(StandardCharsets.UTF_8);

		assertThat(migration).isEqualTo(normalizedBaseline());
	}

	@Test
	void oneShotMigrationProfileValidatesThePackagedPathAndReturns() {
		FboManagerApplication.main(new String[]{"--spring.profiles.active=migrate",
				"--fbo.database.url=" + POSTGRES.getJdbcUrl(), "--fbo.database.username=" + POSTGRES.getUsername(),
				"--fbo.database.password=" + POSTGRES.getPassword(), "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
				"--spring.datasource.username=" + POSTGRES.getUsername(),
				"--spring.datasource.password=" + POSTGRES.getPassword(),
				"--spring.flyway.url=" + POSTGRES.getJdbcUrl(), "--spring.flyway.user=" + POSTGRES.getUsername(),
				"--spring.flyway.password=" + POSTGRES.getPassword(),
				"--spring.flyway.placeholders.applicationRole=" + POSTGRES.getUsername()});

		assertThat(this.jdbcClient.sql("SELECT count(*) FROM flyway_schema_history WHERE success").query(Long.class)
				.single()).isEqualTo(9);
	}

	@Test
	void auditEventsCanBeAddedButNeverChangedOrRemoved() throws Exception {
		TestDatabase database = createDatabase("audit");
		flyway(database, false).migrate();

		try (Connection application = database.applicationConnection();
				Statement statement = application.createStatement()) {
			assertThat(statement.executeUpdate(
					"INSERT INTO audit_events (category, action, outcome) VALUES ('MIGRATION', 'APPLY', 'success')"))
					.isOne();
			assertThat(statement.executeUpdate("""
					INSERT INTO audit_events (occurred_at, category, action, outcome, request_id, actor_subject,
					    actor_worker_id, provider_issuer, provider_subject_hash, target_type, target_id,
					    source_network_class, changed_fields, before_values, after_values, reason, error_code)
					VALUES ('2026-08-13T18:03:27Z', 'CONFIGURATION', 'CHANGE', 'denied', 'request-0001',
					    'synthetic-subject', 1, 'https://issuer.example.com', 'synthetic-hash', 'AIRPORT_SETTINGS',
					    'KTTN', 'INTERNAL', ARRAY['name'], '{"name": "Before"}', '{"name": "After"}',
					    'Synthetic reason', 'ACCESS_DENIED')
					""")).isOne();
			for (String mutation : List.of("UPDATE audit_events SET reason = 'Rewritten'", "DELETE FROM audit_events",
					"TRUNCATE audit_events")) {
				assertThatThrownBy(() -> statement.execute(mutation)).isInstanceOf(SQLException.class)
						.hasMessageContaining("permission denied");
			}
		}

		try (Connection owner = database.ownerConnection(); Statement statement = owner.createStatement()) {
			for (String mutation : List.of("UPDATE audit_events SET reason = 'Rewritten'", "DELETE FROM audit_events",
					"TRUNCATE audit_events")) {
				assertThatThrownBy(() -> statement.execute(mutation)).isInstanceOf(SQLException.class)
						.hasMessageContaining("Audit events are append-only");
			}
			assertThat(integer(owner, "SELECT count(*) FROM audit_events")).isEqualTo(2);
		}
	}

	@Test
	void identityLinksAndSessionsNeedAnExistingWorkerAndUniqueKeys() throws Exception {
		TestDatabase database = createDatabase("identity");
		flyway(database, false).migrate();

		try (Connection application = database.applicationConnection();
				Statement statement = application.createStatement()) {
			long workerId = ((Number) scalar(application, """
					INSERT INTO workers (role_name, first_name, last_name)
					VALUES ('OPERATOR', 'Synthetic', 'Worker') RETURNING worker_id
					""")).longValue();
			String link = "INSERT INTO worker_identities (worker_id, issuer, subject) "
					+ "VALUES (%d, 'https://issuer.example.com', '%s')";
			String session = "INSERT INTO application_sessions (worker_id, session_hash, csrf_hash, "
					+ "absolute_expires_at) VALUES (%d, '%s', 'synthetic-csrf-hash', now() + INTERVAL '12 hours')";

			assertThat(statement.executeUpdate(link.formatted(workerId, "synthetic-subject"))).isOne();
			assertThatThrownBy(() -> statement.execute(link.formatted(workerId, "synthetic-subject")))
					.hasMessageContaining("worker_identities_issuer_subject_uq");
			assertThatThrownBy(() -> statement.execute(link.formatted(workerId + 1, "other-subject")))
					.hasMessageContaining("worker_identities_worker_fk");

			assertThat(statement.executeUpdate(session.formatted(workerId, "synthetic-session-hash"))).isOne();
			assertThatThrownBy(() -> statement.execute(session.formatted(workerId, "synthetic-session-hash")))
					.hasMessageContaining("application_sessions_session_hash_uq");
			assertThatThrownBy(() -> statement.execute(session.formatted(workerId + 1, "other-session-hash")))
					.hasMessageContaining("application_sessions_worker_fk");
			assertThat(bool(application, """
					SELECT issued_at IS NOT NULL AND created_at IS NOT NULL AND last_used_at IS NOT NULL
					    AND revoked_at IS NULL AND NOT rotation_required
					FROM application_sessions
					""")).isTrue();

			for (String table : List.of("worker_identities", "application_sessions")) {
				assertThat(integer(application, "SELECT count(*) FROM " + table)).isOne();
				assertThat(statement.executeUpdate("UPDATE " + table + " SET worker_id = worker_id")).isOne();
				assertThatThrownBy(() -> statement.execute("ALTER TABLE " + table + " ADD COLUMN forbidden integer"))
						.hasMessageContaining("must be owner");
				assertThatThrownBy(() -> statement.execute("DROP TABLE " + table))
						.hasMessageContaining("must be owner");
				assertThat(statement.executeUpdate("DELETE FROM " + table)).isOne();
			}
		}
	}

	private static String normalizedBaseline() throws Exception {
		String baseline = new ClassPathResource("db/baseline/001_schema.sql")
				.getContentAsString(StandardCharsets.UTF_8);
		return baseline.replaceFirst("\\\\set ON_ERROR_STOP on\\R+BEGIN;\\R+", "").replaceFirst("\\R+COMMIT;\\R?$",
				"\n");
	}

	private static synchronized TestDatabase createDatabase(String purpose) throws SQLException {
		int sequence = DATABASE_SEQUENCE.incrementAndGet();
		String databaseName = "fbo_" + purpose + "_" + sequence;
		String applicationRole = "fbo_app_" + purpose + "_" + sequence;
		String applicationPassword = "application-test-password-" + sequence;
		try (Connection admin = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()); Statement statement = admin.createStatement()) {
			statement.execute("CREATE ROLE " + applicationRole + " LOGIN PASSWORD '" + applicationPassword + "'");
			statement.execute("CREATE DATABASE " + databaseName + " OWNER " + POSTGRES.getUsername());
		}
		return new TestDatabase(jdbcUrl(databaseName), applicationRole, applicationPassword);
	}

	private static Flyway flyway(TestDatabase database, boolean baselineOnMigrate) {
		return Flyway.configure().dataSource(database.jdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
				.locations("classpath:db/migration").placeholderReplacement(true)
				.placeholders(Map.of("applicationRole", database.applicationRole()))
				.baselineOnMigrate(baselineOnMigrate).baselineVersion("1").load();
	}

	private static String jdbcUrl(String databaseName) {
		return "jdbc:postgresql://" + POSTGRES.getHost() + ":"
				+ POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + databaseName;
	}

	private static void assertReferenceData(Connection connection) throws SQLException {
		assertThat(integer(connection, "SELECT count(*) FROM fuel_types")).isEqualTo(2);
		assertThat(integer(connection, "SELECT count(*) FROM aircraft_categories")).isEqualTo(4);
		assertThat(integer(connection, "SELECT count(*) FROM aircraft_operation_types")).isEqualTo(4);
		assertThat(integer(connection, "SELECT count(*) FROM service_types")).isEqualTo(8);
		assertThat(integer(connection, "SELECT count(*) FROM service_vehicle_types")).isEqualTo(6);
		assertThat(integer(connection, "SELECT count(*) FROM roles")).isEqualTo(6);
	}

	private static void assertRoleCapabilities(Connection connection) throws SQLException {
		String reads = "AIRCRAFT_READ PARKING_READ VISITS_READ SERVICES_READ FLEET_READ FUEL_READ TASKS_READ "
				+ "OPERATIONS_READ";
		Map<String, String> additions = Map.of("DISPATCHER",
				"AIRCRAFT_WRITE PARKING_WRITE VISITS_WRITE SERVICES_WRITE TASKS_WRITE TASKS_EXECUTE DISPATCH_OVERRIDE",
				"FUEL_MANAGER", "FUEL_WRITE FUEL_ADJUST TASKS_EXECUTE", "WORKFORCE_MANAGER",
				"WORKFORCE_READ WORKFORCE_WRITE TASKS_WRITE TASKS_EXECUTE", "OPERATOR", "FUEL_WRITE TASKS_EXECUTE",
				"VIEWER", "");
		Set<String> expected = new TreeSet<>();
		for (Capability capability : Capability.values()) {
			expected.add("ADMINISTRATOR " + capability);
		}
		additions.forEach((role, added) -> {
			for (String capability : (reads + " " + added).trim().split(" ")) {
				expected.add(role + " " + capability);
			}
		});
		assertThat(names(connection, "SELECT role_name || ' ' || capability FROM role_capabilities"))
				.containsExactlyInAnyOrderElementsOf(expected);
	}

	private static Map<String, String> referenceDataSnapshot(Connection connection) throws SQLException {
		Map<String, String> snapshot = new LinkedHashMap<>();
		snapshot.put("fuel_types", jsonRows(connection, "fuel_types", "code"));
		snapshot.put("aircraft_categories", jsonRows(connection, "aircraft_categories", "code"));
		snapshot.put("aircraft_operation_types", jsonRows(connection, "aircraft_operation_types", "code"));
		snapshot.put("service_types", jsonRows(connection, "service_types", "code"));
		snapshot.put("service_vehicle_types", jsonRows(connection, "service_vehicle_types", "code"));
		snapshot.put("roles", jsonRows(connection, "roles", "name"));
		snapshot.put("role_capabilities", jsonRows(connection, "role_capabilities", "role_name, capability"));
		return snapshot;
	}

	private static String jsonRows(Connection connection, String table, String key) throws SQLException {
		return string(connection, "SELECT COALESCE(jsonb_agg(to_jsonb(seed) ORDER BY " + key
				+ ")::text, '[]') FROM (SELECT * FROM " + table + ") AS seed");
	}

	private static List<String> names(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
			java.util.ArrayList<String> values = new java.util.ArrayList<>();
			while (result.next()) {
				values.add(result.getString(1));
			}
			return values;
		}
	}

	private static int integer(Connection connection, String sql) throws SQLException {
		return ((Number) scalar(connection, sql)).intValue();
	}

	private static boolean bool(Connection connection, String sql) throws SQLException {
		return (Boolean) scalar(connection, sql);
	}

	private static String string(Connection connection, String sql) throws SQLException {
		return (String) scalar(connection, sql);
	}

	private static Object scalar(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
			assertThat(result.next()).isTrue();
			return result.getObject(1);
		}
	}

	private record TestDatabase(String jdbcUrl, String applicationRole, String applicationPassword) {

		Connection ownerConnection() throws SQLException {
			return DriverManager.getConnection(this.jdbcUrl, POSTGRES.getUsername(), POSTGRES.getPassword());
		}

		Connection applicationConnection() throws SQLException {
			return DriverManager.getConnection(this.jdbcUrl, this.applicationRole, this.applicationPassword);
		}
	}
}
