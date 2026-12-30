package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.AssignParking;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ClosedAreaArrivalIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_closed_area_test")
			.withPassword("closed-area-test-password");

	@Autowired
	private ParkingAreaService areas;

	@Autowired
	private VisitService visits;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.PARKING_READ, Capability.PARKING_WRITE, Capability.VISITS_WRITE));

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

	// RAMP holds RAMP-A, which holds the spot S1. OTHER holds the spot S2.
	@BeforeEach
	void createParking() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		area("RAMP", null);
		area("RAMP-A", "RAMP");
		area("OTHER", null);
		spot("S1", "RAMP-A");
		spot("S2", "OTHER");
	}

	@Test
	void arrivingInAnInactiveAreaIsRefused() {
		long visit = visit("N1", "INBOUND", null);
		close("RAMP-A");

		assertClosed(() -> arrive(visit, "S1"), "S1");
	}

	@Test
	void arrivingBeneathAnInactiveAreaIsRefused() {
		long visit = visit("N1", "INBOUND", null);
		close("RAMP");

		assertClosed(() -> arrive(visit, "S1"), "S1");
	}

	@Test
	void movingAVisitIntoAClosedAreaIsRefused() {
		long visit = visit("N1", "ON_RAMP", "S2");
		close("RAMP");

		assertClosed(() -> move(visit, "S1"), "S1");

		assertThat(storedSpot(visit)).isEqualTo("S2");
	}

	@Test
	void anOutOfServiceSpotInAClosedAreaKeepsItsOwnError() {
		long visit = visit("N1", "INBOUND", null);
		this.jdbc.sql("UPDATE parking_spots SET operational_status = 'OUT_OF_SERVICE' WHERE spot_code = 'S1'").update();
		close("RAMP");

		assertThatThrownBy(() -> arrive(visit, "S1")).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("PARKING_SPOT_OUT_OF_SERVICE"));
	}

	@Test
	void anArrivalAheadOfAClosureMakesTheClosureRefused() throws Exception {
		long visit = visit("N1", "INBOUND", null);

		Future<?> closure = new TwoClientRace(this.transactions, this.jdbc).race(() -> arrive(visit, "S1"),
				() -> close("RAMP"));

		assertThatThrownBy(() -> closure.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
				.isInstanceOfSatisfying(DomainConflictException.class,
						failure -> assertThat(failure.code()).isEqualTo("PARKING_SPOT_OCCUPIED"));
		assertThat(storedSpot(visit)).isEqualTo("S1");
		assertThat(this.areas.area("RAMP", this.writer).open()).isTrue();
	}

	@Test
	void aClosureAheadOfAnArrivalMakesTheArrivalRefused() throws Exception {
		long visit = visit("N1", "INBOUND", null);

		Future<?> arrival = new TwoClientRace(this.transactions, this.jdbc).race(() -> close("RAMP"),
				() -> arrive(visit, "S1"));

		assertThatThrownBy(() -> arrival.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
				.isInstanceOfSatisfying(DomainValidationException.class,
						failure -> assertThat(failure.code()).isEqualTo("PARKING_AREA_CLOSED"));
		assertThat(storedSpot(visit)).isNull();
		assertThat(this.areas.area("RAMP", this.writer).open()).isFalse();
	}

	private void assertClosed(ThrowingCallable call, String spotCode) {
		assertThatThrownBy(call).isInstanceOfSatisfying(DomainValidationException.class, failure -> {
			assertThat(failure.code()).isEqualTo("PARKING_AREA_CLOSED");
			assertThat(failure.category()).isEqualTo(DomainException.Category.VALIDATION);
			assertThat(failure.details()).isEqualTo(Map.of("parkingSpotCode", spotCode));
		});
	}

	private void arrive(long visitId, String spotCode) {
		this.visits.arrive(new ArriveVisit(visitId, spotCode, Instant.now(), null), this.writer, key());
	}

	private void move(long visitId, String spotCode) {
		this.visits.assignParking(new AssignParking(visitId, spotCode, null), this.writer, key());
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private void area(String code, String parent) {
		this.areas.createArea(new ParkingArea(code, parent, code, null, true, null), this.writer);
	}

	private void close(String areaCode) {
		this.areas.deactivateArea(areaCode, null, this.writer);
	}

	private void spot(String code, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", code).param("area", areaCode).update();
	}

	private long visit(String tail, String status, String spotCode) {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		return this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES (:tail, :spot, CAST(:status AS visit_status), CURRENT_TIMESTAMP)
				RETURNING visit_id
				""").param("tail", tail).param("spot", spotCode).param("status", status).query(Long.class).single();
	}

	private String storedSpot(long visitId) {
		return this.jdbc.sql("SELECT parking_spot_code FROM aircraft_visits WHERE visit_id = :id").param("id", visitId)
				.query((row, ignored) -> row.getString(1)).list().getFirst();
	}
}
