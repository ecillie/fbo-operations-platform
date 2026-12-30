package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.AssignParking;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

// No test method is transactional, so a refused command rolls back as it does in production.
@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class VisitOverrideIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	private static final Instant ARRIVAL = Instant.parse("2026-08-13T18:00:00Z");
	private static final Instant DEPARTURE = Instant.parse("2026-08-14T18:00:00Z");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_override_test")
			.withPassword("override-test-password");

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject, Set.of(Capability.VISITS_WRITE));

	private final ActorContext dispatcher = new ActorContext(this.subject,
			Set.of(Capability.VISITS_WRITE, Capability.DISPATCH_OVERRIDE));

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

	// A1 is the one spot preferred for the category of both aircraft.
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
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL'),
				    ('N2', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name)
				VALUES ('A1', 'RAMP', 'A1'), ('A2', 'RAMP', 'A2')
				""").update();
		this.jdbc.sql("""
				INSERT INTO parking_spot_preferences (parking_spot_code, aircraft_category_code)
				VALUES ('A1', 'PISTON')
				""").update();
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void anOverrideWithoutAReasonIsRefusedAndTheSameKeyWorksWithOne(boolean move) {
		long visit = passingOver(move);
		String row = row(visit);
		IdempotencyKey key = key();

		assertReasonRequired(() -> place(move, visit, null, this.dispatcher, key));
		assertThat(row(visit)).isEqualTo(row);
		assertThat(overrideReasons()).isEmpty();

		AircraftVisit placed = place(move, visit, "  Fuel truck access  ", this.dispatcher, key);

		assertThat(placed.parkingSpotCode()).isEqualTo("A2");
		assertThat(overrideReasons()).containsExactly(tuple(Long.toString(visit), "Fuel truck access"));
		assertThat(successes()).extracting(event -> event.get("action"))
				.contains(move ? "VISIT_ASSIGN_PARKING" : "VISIT_ARRIVE");
		assertThat(successes()).filteredOn(event -> !event.get("action").equals("PARKING_OVERRIDE"))
				.extracting(event -> event.get("reason")).containsOnlyNulls();
	}

	@ParameterizedTest
	@CsvSource({"false, ''", "false, '   '", "true, ''", "true, '   '"})
	void aBlankOverrideReasonIsRefusedLikeAMissingOne(boolean move, String reason) {
		long visit = passingOver(move);
		String row = row(visit);

		assertReasonRequired(() -> place(move, visit, reason, this.dispatcher, key()));

		assertThat(row(visit)).isEqualTo(row);
		assertThat(overrideReasons()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(value = {"false, null", "false, Fuel truck access", "true, null",
			"true, Fuel truck access"}, nullValues = "null")
	void anOverrideWithoutThePermissionIsRefusedWithOrWithoutAReason(boolean move, String reason) {
		long visit = passingOver(move);
		String row = row(visit);

		assertThatThrownBy(() -> place(move, visit, reason, this.writer, key()))
				.isInstanceOfSatisfying(DomainAuthorizationException.class, failure -> {
					assertThat(failure.code()).isEqualTo("CAPABILITY_REQUIRED");
					assertThat(failure.details()).containsEntry("capability", "DISPATCH_OVERRIDE");
				});

		assertThat(row(visit)).isEqualTo(row);
		assertThat(overrideReasons()).isEmpty();
	}

	@Test
	void aReasonForAPreferredSpotTakenByAnotherAircraftIsAcceptedAndStoredNowhere() {
		long parked = inbound("N2");
		this.visits.arrive(new ArriveVisit(parked, "A1", ARRIVAL, null), this.writer, key());
		long visit = inbound("N1");

		var placed = this.visits.arrive(new ArriveVisit(visit, "A2", ARRIVAL, "Not needed"), this.writer, key())
				.value();

		assertThat(placed.parkingSpotCode()).isEqualTo("A2");
		assertThat(overrideReasons()).isEmpty();
		assertThat(successes()).extracting(event -> event.get("reason")).containsOnlyNulls();
	}

	// A visit for which choosing A2 passes over A1: still free on arrival, or held
	// before a move.
	private long passingOver(boolean move) {
		long visit = inbound("N1");
		if (move) {
			this.visits.arrive(new ArriveVisit(visit, "A1", ARRIVAL, null), this.writer, key());
		}
		return visit;
	}

	private AircraftVisit place(boolean move, long visit, String reason, ActorContext actor, IdempotencyKey key) {
		return move
				? this.visits.assignParking(new AssignParking(visit, "A2", reason), actor, key).value()
				: this.visits.arrive(new ArriveVisit(visit, "A2", ARRIVAL, reason), actor, key).value();
	}

	private long inbound(String tailNumber) {
		long visit = this.visits.create(new CreateVisit(tailNumber, ARRIVAL, DEPARTURE, null), this.writer, key())
				.value().visitId();
		this.visits.markInbound(visit, this.writer, key());
		return visit;
	}

	private static void assertReasonRequired(Runnable command) {
		assertThatThrownBy(command::run).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("PARKING_OVERRIDE_REASON_REQUIRED"));
	}

	private String row(long visit) {
		return this.jdbc.sql("SELECT v::text FROM aircraft_visits v WHERE visit_id = :visit").param("visit", visit)
				.query(String.class).single();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private List<org.assertj.core.groups.Tuple> overrideReasons() {
		return successes().stream().filter(event -> event.get("action").equals("PARKING_OVERRIDE"))
				.map(event -> tuple(event.get("target_id"), event.get("reason"))).toList();
	}

	private List<Map<String, Object>> successes() {
		return this.jdbc.sql("""
				SELECT action, target_id, reason FROM audit_events
				WHERE actor_subject = :subject AND target_type = 'AIRCRAFT_VISIT' AND outcome = 'success'
				""").param("subject", this.subject).query().listOfRows();
	}
}
