package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskModels.TaskFilter;
import com.ecillie.fbomanager.tasks.TaskModels.TaskStatus;
import com.ecillie.fbomanager.tasks.TaskService;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ServiceRequestRecordedFuelIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_recorded_fuel_test")
			.withPassword("recorded-fuel-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private TaskService tasks;

	@Autowired
	private FuelInventoryService fuel;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject, Set.of(Capability.SERVICES_READ,
			Capability.SERVICES_WRITE, Capability.TASKS_READ, Capability.TASKS_WRITE, Capability.VISITS_WRITE));

	private ActorContext fueller;

	private long request;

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

	@BeforeEach
	void seed() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit)
				VALUES ('TEST_FUELING', 'Test fueling', TRUE, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicle_types (code, name, is_fuel_truck)
				VALUES ('TEST_FUEL_TRUCK', 'Test fuel truck', TRUE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicles (identifier, service_vehicle_type_code)
				VALUES ('TRUCK_1', 'TEST_FUEL_TRUCK') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO fuel_trucks (service_vehicle_identifier, fuel_type_code, capacity, quantity_unit)
				VALUES ('TRUCK_1', 'AVGAS_100LL', 1000, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Fueller') ON CONFLICT DO NOTHING").update();
		long worker = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('Fueller', 'Ada', 'Fueller')
				RETURNING worker_id
				""").query(Long.class).single();
		this.fueller = new ActorContext(this.subject, Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST), worker);
		this.fuel.adjust(new Adjustment(null, "TRUCK_1", quantity("100.000"), "US_GALLON", Instant.now(), "Test load"),
				this.fueller, key());
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		long visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
		CreateServiceRequest command = new CreateServiceRequest(visit, "TEST_FUELING", "AVGAS_100LL", quantity("5.000"),
				"US_GALLON", null, null);
		this.request = this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	@Test
	void aRequestWithRecordedFuelCannotBeCancelled() {
		TaskStatus taskStatus = task().status();
		dispense();

		assertRefused("SERVICE_REQUEST_FUEL_RECORDED",
				() -> this.requests.cancel(this.request, null, this.writer, key()));

		assertThat(status()).isEqualTo(ServiceRequestStatus.REQUESTED);
		assertThat(task().status()).isEqualTo(taskStatus);
	}

	@Test
	void theTaskOfARequestWithRecordedFuelCannotBeCancelled() {
		AirportTask task = task();
		dispense();

		assertRefused("SERVICE_REQUEST_FUEL_RECORDED", () -> this.tasks.cancel(task.taskId(), this.writer, key()));

		assertThat(status()).isEqualTo(ServiceRequestStatus.REQUESTED);
		assertThat(task().status()).isEqualTo(task.status());
	}

	@Test
	void aRequestWithRecordedFuelCanStillBeStartedAndCompleted() {
		dispense();

		this.requests.start(this.request, this.writer, key());
		this.requests.complete(this.request, null, this.writer, key());

		assertThat(status()).isEqualTo(ServiceRequestStatus.COMPLETED);
		assertRefused("SERVICE_REQUEST_STATE_CONFLICT",
				() -> this.requests.cancel(this.request, null, this.writer, key()));
	}

	private void dispense() {
		this.fuel.dispense(new Dispense("TRUCK_1", this.request, quantity("5.000"), "US_GALLON", Instant.now(), null),
				this.fueller, key());
	}

	private ServiceRequestStatus status() {
		return this.requests.request(this.request, this.writer).status();
	}

	private AirportTask task() {
		return this.tasks
				.tasks(new TaskFilter(null, this.request, null, null, null, null, null),
						new RepositoryPageRequest(0, 10, "dueAt", RepositoryPageRequest.Direction.ASC), this.writer)
				.items().getFirst();
	}

	private static void assertRefused(String code, ThrowingCallable command) {
		assertThatThrownBy(command).isInstanceOfSatisfying(DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
