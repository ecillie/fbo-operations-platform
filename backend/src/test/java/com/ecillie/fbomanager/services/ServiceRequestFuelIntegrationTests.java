package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class ServiceRequestFuelIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_fuel_test").withPassword("fuel-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.SERVICES_READ, Capability.SERVICES_WRITE, Capability.VISITS_WRITE));

	private long visit;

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
				INSERT INTO fuel_types (code, name, default_unit, is_active)
				VALUES ('RETIRED', 'Retired fuel', 'US_GALLON', FALSE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit)
				VALUES ('TEST_FUELING', 'Test fueling', TRUE, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@ParameterizedTest
	@ValueSource(strings = {"AVGAS_100LL", "avgas_100ll"})
	void theFuelTypeOfTheAircraftIsAccepted(String fuelType) {
		ServiceRequest request = create(fuelType);

		assertThat(request.fuelTypeCode()).isEqualTo("AVGAS_100LL");
	}

	@Test
	void anotherFuelTypeIsRefusedNamingTheOneTheAircraftTakes() {
		assertThatThrownBy(() -> create("JET_A")).isInstanceOfSatisfying(DomainValidationException.class, failure -> {
			assertThat(failure.code()).isEqualTo("FUEL_TYPE_MISMATCH");
			assertThat(failure.details()).isEqualTo(Map.of("aircraftFuelTypeCode", "AVGAS_100LL"));
		});

		assertNothingStored();
	}

	@Test
	void anUnknownFuelTypeIsNotFoundRatherThanMismatched() {
		assertThatThrownBy(() -> create("UNKNOWN")).isInstanceOfSatisfying(DomainNotFoundException.class,
				failure -> assertThat(failure.code()).isEqualTo("FUEL_TYPE_NOT_FOUND"));

		assertNothingStored();
	}

	@Test
	void anInactiveFuelTypeIsRefusedAsInactiveRatherThanMismatched() {
		assertThatThrownBy(() -> create("RETIRED")).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("FUEL_TYPE_INACTIVE"));

		assertNothingStored();
	}

	private ServiceRequest create(String fuelType) {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "TEST_FUELING", fuelType,
				FixedPrecisionQuantity.from(new BigDecimal("5.000")), "US_GALLON", null, null);
		return this.requests.create(command, this.writer, key()).value();
	}

	private void assertNothingStored() {
		assertThat(this.jdbc.sql("SELECT count(*) FROM service_requests").query(Long.class).single()).isZero();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
