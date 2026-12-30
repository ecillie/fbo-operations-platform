package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.parking.SpotOccupancyLookup;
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
class SpotOccupancyIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_occupancy_test")
			.withPassword("occupancy-test-password");

	@Autowired
	private SpotOccupancyLookup occupancy;

	@Autowired
	private JdbcClient jdbc;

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
	void onlySpotsOfVisitsOnTheRampAreOccupied() {
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna')").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();

		visit("N1", "EXPECTED", "EXPECTED-1");
		visit("N2", "INBOUND", "INBOUND-1");
		visit("N3", "DEPARTED", "DEPARTED-1");
		visit("N4", "CANCELLED", "CANCELLED-1");
		spot("EMPTY-1");

		assertThat(this.occupancy.occupiedSpotCodes()).isEmpty();

		visit("N5", "ON_RAMP", "RAMP-1");
		visit("N6", "ON_RAMP", "RAMP-2");

		assertThat(this.occupancy.occupiedSpotCodes()).containsExactlyInAnyOrder("RAMP-1", "RAMP-2");
	}

	private void spot(String code) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, 'RAMP', :code)")
				.param("code", code).update();
	}

	private void visit(String tail, String status, String spotCode) {
		spot(spotCode);
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at,
				    actual_departure_at)
				VALUES (:tail, :spot, CAST(:status AS visit_status), CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
				""").param("tail", tail).param("spot", spotCode).param("status", status).update();
	}
}
