package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.parking.ParkingAreaService;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.TwoClientRace;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.AssignParking;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
class VisitRaceIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_visit_race_test")
			.withPassword("visit-race-test-password");

	@Autowired
	private ParkingAreaService areas;

	@Autowired
	private VisitService visits;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.PARKING_WRITE, Capability.VISITS_READ, Capability.VISITS_WRITE));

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

	// No spot is preferred, so no command needs an override reason.
	@BeforeEach
	void createParkingAndAircraft() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.areas.createArea(new ParkingArea("RAMP", null, "RAMP", null, true, null), this.writer);
		spot("S1");
		spot("S2");
		aircraft("N1");
		aircraft("N2");
	}

	@Test
	void twoArrivalsAtOneSpotLeaveOneVisitOnTheRamp() throws Exception {
		long winner = inbound("N1");
		long loser = inbound("N2");

		Future<?> second = race(() -> arrive(winner, "S1"), () -> arrive(loser, "S1"));

		assertConflict(second, "PARKING_SPOT_OCCUPIED");
		assertVisit(winner, VisitStatus.ON_RAMP, "S1");
		assertVisit(loser, VisitStatus.INBOUND, null);
	}

	@Test
	void anArrivalAheadOfAMoveToItsSpotMakesTheMoveRefused() throws Exception {
		long arriving = inbound("N1");
		long moving = onRamp("N2", "S2");

		Future<?> move = race(() -> arrive(arriving, "S1"), () -> move(moving, "S1"));

		assertConflict(move, "PARKING_SPOT_OCCUPIED");
		assertVisit(arriving, VisitStatus.ON_RAMP, "S1");
		assertVisit(moving, VisitStatus.ON_RAMP, "S2");
	}

	@Test
	void aMoveAheadOfAnArrivalAtItsSpotMakesTheArrivalRefused() throws Exception {
		long arriving = inbound("N1");
		long moving = onRamp("N2", "S2");

		Future<?> arrival = race(() -> move(moving, "S1"), () -> arrive(arriving, "S1"));

		assertConflict(arrival, "PARKING_SPOT_OCCUPIED");
		assertVisit(moving, VisitStatus.ON_RAMP, "S1");
		assertVisit(arriving, VisitStatus.INBOUND, null);
	}

	@Test
	void twoVisitsCreatedAtOnceForOneAircraftLeaveOneVisit() throws Exception {
		Future<?> second = race(() -> create("N1"), () -> create("N1"));

		assertConflict(second, "AIRCRAFT_ALREADY_ACTIVE");
		assertThat(this.jdbc.sql("SELECT count(*) FROM aircraft_visits WHERE tail_number = 'N1'").query(Long.class)
				.single()).isOne();
	}

	private Future<?> race(Runnable first, Runnable second) throws Exception {
		return new TwoClientRace(this.transactions, this.jdbc).race(first, second);
	}

	private static void assertConflict(Future<?> operation, String code) {
		assertThatThrownBy(() -> operation.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
				.isInstanceOfSatisfying(DomainConflictException.class,
						failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private void assertVisit(long visitId, VisitStatus status, String spotCode) {
		AircraftVisit visit = this.visits.detail(visitId, this.writer).visit();
		assertThat(visit.status()).isEqualTo(status);
		assertThat(visit.parkingSpotCode()).isEqualTo(spotCode);
	}

	private long create(String tail) {
		Instant arrival = Instant.now().plus(Duration.ofHours(1));
		CreateVisit command = new CreateVisit(tail, arrival, arrival.plus(Duration.ofHours(1)), null);
		return this.visits.create(command, this.writer, key()).value().visitId();
	}

	private long inbound(String tail) {
		long visitId = create(tail);
		this.visits.markInbound(visitId, this.writer, key());
		return visitId;
	}

	private long onRamp(String tail, String spotCode) {
		long visitId = inbound(tail);
		arrive(visitId, spotCode);
		return visitId;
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

	private void spot(String code) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, 'RAMP', :code)")
				.param("code", code).update();
	}

	private void aircraft(String tail) {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
	}
}
