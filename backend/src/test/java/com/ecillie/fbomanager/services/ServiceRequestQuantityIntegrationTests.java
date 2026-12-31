package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
class ServiceRequestQuantityIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_quantity_test")
			.withPassword("quantity-test-password");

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
				INSERT INTO service_types (code, name, default_unit)
				VALUES ('WATER', 'Water service', 'GALLON'), ('TOW', 'Tow', NULL)
				ON CONFLICT DO NOTHING
				""").update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@ParameterizedTest
	@CsvSource({"WATER", "TOW"})
	void aRequestWithoutQuantityAndUnitIsAccepted(String type) {
		ServiceRequest request = create(type, null, null);

		assertThat(stored(request).requestedQuantity()).isNull();
		assertThat(stored(request).quantityUnit()).isNull();
	}

	@Test
	void aQuantityWithoutAUnitTakesTheDefaultUnitOfItsType() {
		ServiceRequest request = create("WATER", "5.000", null);

		assertThat(request.quantityUnit()).isEqualTo("GALLON");
		assertThat(stored(request).quantityUnit()).isEqualTo("GALLON");
	}

	@ParameterizedTest
	@CsvSource({"WATER", "TOW"})
	void aGivenUnitIsStoredAsGiven(String type) {
		ServiceRequest request = create(type, "5.000", "LITER");

		assertThat(stored(request).quantityUnit()).isEqualTo("LITER");
	}

	@ParameterizedTest
	@CsvSource(nullValues = "none", value = {"TOW, 5.000, none", "WATER, none, GALLON", "TOW, none, LITER",
			"WATER, 0.000, GALLON", "WATER, -1.000, none", "TOW, 0.000, LITER"})
	void anIncompleteOrNonPositiveQuantityIsRefused(String type, String quantity, String unit) {
		assertThatThrownBy(() -> create(type, quantity, unit)).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("SERVICE_QUANTITY_INVALID"));

		assertThat(this.jdbc.sql("SELECT count(*) FROM service_requests").query(Long.class).single()).isZero();
	}

	private ServiceRequest create(String type, String quantity, String unit) {
		FixedPrecisionQuantity requested = quantity == null
				? null
				: FixedPrecisionQuantity.from(new BigDecimal(quantity));
		CreateServiceRequest command = new CreateServiceRequest(this.visit, type, null, requested, unit, null, null);
		return this.requests.create(command, this.writer, key()).value();
	}

	private ServiceRequest stored(ServiceRequest request) {
		return this.requests.request(request.serviceRequestId(), this.writer);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
