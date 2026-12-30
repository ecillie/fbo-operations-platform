package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.AssignParking;
import com.ecillie.fbomanager.visits.VisitService.CancelVisit;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import com.ecillie.fbomanager.visits.VisitService.UpdateVisit;
import com.ecillie.fbomanager.visits.VisitService.VisitTransition;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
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
class VisitServiceIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	private static final Instant ARRIVAL = Instant.parse("2026-08-13T18:00:00Z");
	private static final Instant DEPARTURE = Instant.parse("2026-08-14T18:00:00Z");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_visit_test").withPassword("visit-test-password");

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject, Set.of(Capability.VISITS_WRITE));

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
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name)
				VALUES ('A1', 'RAMP', 'A1'), ('A2', 'RAMP', 'A2')
				""").update();
	}

	@Test
	void eachCommandWritesOneRecordOfItsChangedValuesAndAReplayWritesNone() {
		CreateVisit create = new CreateVisit("N1", ARRIVAL, DEPARTURE, "Private remark");
		IdempotencyKey createKey = key();
		long visit = this.visits.create(create, this.writer, createKey).value().visitId();
		this.visits.create(create, this.writer, createKey);
		IdempotencyKey inboundKey = key();
		this.visits.markInbound(visit, this.writer, inboundKey);
		this.visits.markInbound(visit, this.writer, inboundKey);
		ArriveVisit arrive = new ArriveVisit(visit, "A1", ARRIVAL, null);
		IdempotencyKey arriveKey = key();
		this.visits.arrive(arrive, this.writer, arriveKey);
		this.visits.arrive(arrive, this.writer, arriveKey);
		AssignParking assign = new AssignParking(visit, "A2", null);
		IdempotencyKey assignKey = key();
		this.visits.assignParking(assign, this.writer, assignKey);
		this.visits.assignParking(assign, this.writer, assignKey);
		VisitTransition depart = new VisitTransition(visit, DEPARTURE);
		IdempotencyKey departKey = key();
		this.visits.depart(depart, this.writer, departKey);
		this.visits.depart(depart, this.writer, departKey);
		long other = this.visits.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, null), this.writer, key()).value()
				.visitId();
		IdempotencyKey cancelKey = key();
		CancelVisit cancel = new CancelVisit(other, null);
		this.visits.cancel(cancel, this.writer, cancelKey);
		this.visits.cancel(cancel, this.writer, cancelKey);

		String id = Long.toString(visit);
		String otherId = Long.toString(other);
		assertThat(events()).extracting("action", "outcome", "target_id", "changed").containsExactly(
				tuple("VISIT_CREATE", "success", id, "tailNumber,status,estimatedArrivalAt,estimatedDepartureAt,notes"),
				tuple("VISIT_MARK_INBOUND", "success", id, "status"),
				tuple("VISIT_ARRIVE", "success", id, "parkingSpotCode,status,actualArrivalAt"),
				tuple("VISIT_ASSIGN_PARKING", "success", id, "parkingSpotCode"),
				tuple("VISIT_DEPART", "success", id, "status,actualDepartureAt"),
				tuple("VISIT_CREATE", "success", otherId, "tailNumber,status,estimatedArrivalAt,estimatedDepartureAt"),
				tuple("VISIT_CANCEL", "success", otherId, "status"));
		assertThat(this.jdbc.sql("""
				SELECT (before_values->>'parkingSpotCode') || ' ' || (after_values->>'parkingSpotCode')
				FROM audit_events WHERE actor_subject = :subject AND action = 'VISIT_ASSIGN_PARKING'
				""").param("subject", this.subject).query(String.class).single()).isEqualTo("A1 A2");
		assertThat(events()).allSatisfy(event -> assertThat(event.get("before_text") + " " + event.get("after_text"))
				.doesNotContain("remark", "notes"));
	}

	@Test
	void aRefusedCommandWritesNoRecord() {
		long visit = this.visits.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, null), this.writer, key()).value()
				.visitId();

		assertThatThrownBy(() -> this.visits.depart(new VisitTransition(visit, DEPARTURE), this.writer, key()))
				.isInstanceOf(DomainConflictException.class);

		assertThat(events()).extracting("action").containsExactly("VISIT_CREATE");
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void anExpectedOrInboundVisitWithOpenWorkCanBeCancelled(boolean inbound) {
		long visit = createVisit();
		if (inbound) {
			this.visits.markInbound(visit, this.writer, key());
		}
		this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code)
				SELECT :visit, code FROM service_types WHERE NOT is_fuel_service ORDER BY code LIMIT 1
				""").param("visit", visit).update();
		this.jdbc.sql("INSERT INTO tasks (aircraft_visit_id, title) VALUES (:visit, 'Chock the wheels')")
				.param("visit", visit).update();

		this.visits.cancel(new CancelVisit(visit, null), this.writer, key());

		assertThat(status(visit)).isEqualTo("CANCELLED");
	}

	@Test
	void aVisitThatArrivedDepartedOrWasCancelledCannotBeCancelled() {
		long visit = createVisit();
		this.visits.markInbound(visit, this.writer, key());
		this.visits.arrive(new ArriveVisit(visit, "A1", ARRIVAL, null), this.writer, key());
		assertCancelRefused(visit);
		this.visits.depart(new VisitTransition(visit, DEPARTURE), this.writer, key());
		assertCancelRefused(visit);
		long cancelled = createVisit();
		this.visits.cancel(new CancelVisit(cancelled, null), this.writer, key());
		assertCancelRefused(cancelled);
	}

	@Test
	void aDepartedVisitKeepsItsSpotAndAnotherAircraftCanArriveThereAtOnce() {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N2', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		long departing = createVisit();
		this.visits.markInbound(departing, this.writer, key());
		this.visits.arrive(new ArriveVisit(departing, "A1", ARRIVAL, null), this.writer, key());

		var departed = this.visits.depart(new VisitTransition(departing, DEPARTURE), this.writer, key()).value();
		long next = this.visits.create(new CreateVisit("N2", ARRIVAL, DEPARTURE, null), this.writer, key()).value()
				.visitId();
		this.visits.markInbound(next, this.writer, key());
		var arrived = this.visits.arrive(new ArriveVisit(next, "A1", DEPARTURE, null), this.writer, key()).value();

		assertThat(departed.parkingSpotCode()).isEqualTo("A1");
		assertThat(arrived.parkingSpotCode()).isEqualTo("A1");
		assertThat(status(next)).isEqualTo("ON_RAMP");
		assertThat(status(departing)).isEqualTo("DEPARTED");
		assertThat(spot(departing)).isEqualTo("A1");
	}

	@Test
	void aMoveToTheSpotAlreadyHeldChangesNothingAndWritesNoRecord() {
		long visit = createVisit();
		this.visits.markInbound(visit, this.writer, key());
		this.visits.arrive(new ArriveVisit(visit, "A1", ARRIVAL, null), this.writer, key());
		String row = row(visit);
		int recorded = events().size();

		var moved = this.visits.assignParking(new AssignParking(visit, "A1", null), this.writer, key()).value();

		assertThat(moved.parkingSpotCode()).isEqualTo("A1");
		assertThat(row(visit)).isEqualTo(row);
		assertThat(events()).hasSize(recorded);
	}

	@Test
	void theCancellationReasonIsKeptInTheAuditRecord() {
		long visit = createVisit();

		this.visits.cancel(new CancelVisit(visit, "  Trip called off  "), this.writer, key());

		assertThat(cancellationReasons()).containsExactly("Trip called off");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "   "})
	void aCancellationWithoutAReasonIsAccepted(String reason) {
		long visit = createVisit();
		IdempotencyKey cancelKey = key();

		this.visits.cancel(new CancelVisit(visit, reason), this.writer, cancelKey);
		this.visits.cancel(new CancelVisit(visit, null), this.writer, cancelKey);

		assertThat(status(visit)).isEqualTo("CANCELLED");
		assertThat(cancellationReasons()).containsExactly((Object) null);
	}

	@Test
	void aRepeatedCancellationWithAnotherReasonIsAReusedKey() {
		long visit = createVisit();
		IdempotencyKey cancelKey = key();
		this.visits.cancel(new CancelVisit(visit, "Weather"), this.writer, cancelKey);

		assertThatThrownBy(() -> this.visits.cancel(new CancelVisit(visit, "Maintenance"), this.writer, cancelKey))
				.isInstanceOfSatisfying(DomainException.class,
						failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));

		assertThat(cancellationReasons()).containsExactly("Weather");
	}

	@ParameterizedTest
	@ValueSource(strings = {"EXPECTED", "INBOUND", "ON_RAMP"})
	void anUpdateReplacesTheEstimatesAndNotesOfAnActiveVisitAndNothingElse(String state) {
		long visit = this.visits.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, "Old remark"), this.writer, key())
				.value().visitId();
		if (!state.equals("EXPECTED")) {
			this.visits.markInbound(visit, this.writer, key());
		}
		if (state.equals("ON_RAMP")) {
			this.visits.arrive(new ArriveVisit(visit, "A1", ARRIVAL, null), this.writer, key());
		}
		String untouched = untouched(visit);

		var updated = this.visits.update(
				new UpdateVisit(visit, ARRIVAL.plusSeconds(3600), DEPARTURE.plusSeconds(3600), "New remark"),
				this.writer);

		assertThat(updated.estimatedArrivalAt()).isEqualTo(ARRIVAL.plusSeconds(3600));
		assertThat(updated.estimatedDepartureAt()).isEqualTo(DEPARTURE.plusSeconds(3600));
		assertThat(updated.notes()).isEqualTo("New remark");
		assertThat(untouched(visit)).isEqualTo(untouched);
		assertThat(events()).last().satisfies(event -> {
			assertThat(event).containsEntry("action", "VISIT_UPDATE").containsEntry("outcome", "success")
					.containsEntry("changed", "estimatedArrivalAt,estimatedDepartureAt,notes");
			assertThat((String) event.get("before_text")).contains(ARRIVAL.toString(), DEPARTURE.toString())
					.doesNotContain("remark", "notes");
			assertThat((String) event.get("after_text"))
					.contains(ARRIVAL.plusSeconds(3600).toString(), DEPARTURE.plusSeconds(3600).toString())
					.doesNotContain("remark", "notes");
		});
	}

	@Test
	void anUpdateWithNullNotesClearsThem() {
		long visit = this.visits.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, "Old remark"), this.writer, key())
				.value().visitId();

		var updated = this.visits.update(new UpdateVisit(visit, ARRIVAL, DEPARTURE, null), this.writer);

		assertThat(updated.notes()).isNull();
		assertThat(events()).last().satisfies(event -> assertThat(event).containsEntry("changed", "notes"));
	}

	@Test
	void anUpdateThatChangesNothingWritesNoRecord() {
		long visit = createVisit();
		String row = row(visit);
		int recorded = events().size();

		this.visits.update(new UpdateVisit(visit, ARRIVAL, DEPARTURE, null), this.writer);

		assertThat(row(visit)).isEqualTo(row);
		assertThat(events()).hasSize(recorded);
	}

	@Test
	void anUpdateWithTheSameTimesFinerThanAMicrosecondWritesNoRecord() {
		// The last digit is one that PostgreSQL rounds up.
		Instant arrival = ARRIVAL.plusNanos(123_456_700);
		Instant departure = DEPARTURE.plusNanos(123_456_700);
		long visit = this.visits.create(new CreateVisit("N1", arrival, departure, null), this.writer, key()).value()
				.visitId();
		String row = row(visit);
		int recorded = events().size();

		this.visits.update(new UpdateVisit(visit, arrival, departure, null), this.writer);

		assertThat(row(visit)).isEqualTo(row);
		assertThat(events()).hasSize(recorded);
	}

	@Test
	void aDepartedOrCancelledVisitCannotBeUpdated() {
		long departed = createVisit();
		this.visits.markInbound(departed, this.writer, key());
		this.visits.arrive(new ArriveVisit(departed, "A1", ARRIVAL, null), this.writer, key());
		this.visits.depart(new VisitTransition(departed, DEPARTURE), this.writer, key());
		long cancelled = createVisit();
		this.visits.cancel(new CancelVisit(cancelled, null), this.writer, key());

		assertUpdateRefused(new UpdateVisit(departed, ARRIVAL, DEPARTURE, "Late"), "VISIT_STATE_CONFLICT");
		assertUpdateRefused(new UpdateVisit(cancelled, ARRIVAL, DEPARTURE, "Late"), "VISIT_STATE_CONFLICT");
	}

	@Test
	void anUpdateWhoseArrivalIsNotBeforeItsDepartureIsRefused() {
		long visit = createVisit();

		assertUpdateRefused(new UpdateVisit(visit, DEPARTURE, DEPARTURE, null), "VISIT_TIME_ORDER_INVALID");
		assertUpdateRefused(new UpdateVisit(visit, DEPARTURE, ARRIVAL, null), "VISIT_TIME_ORDER_INVALID");
		assertUpdateRefused(new UpdateVisit(visit, null, DEPARTURE, null), "VISIT_TIME_ORDER_INVALID");
		assertUpdateRefused(new UpdateVisit(visit, ARRIVAL, null, null), "VISIT_TIME_ORDER_INVALID");
	}

	@ParameterizedTest
	@MethodSource("commands")
	void aCommandWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<VisitService, ActorContext> command,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.VISITS_WRITE)));

		assertThatThrownBy(() -> command.accept(this.visits, outsider))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(events()).singleElement().satisfies(
				event -> assertThat(event).containsEntry("action", action).containsEntry("outcome", "denied"));
	}

	private static Stream<Arguments> commands() {
		return Stream.of(
				command("VISIT_CREATE",
						(service, actor) -> service.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, null), actor,
								key())),
				command("VISIT_UPDATE",
						(service, actor) -> service.update(new UpdateVisit(1L, ARRIVAL, DEPARTURE, null), actor)),
				command("VISIT_MARK_INBOUND", (service, actor) -> service.markInbound(1L, actor, key())),
				command("VISIT_ARRIVE",
						(service, actor) -> service.arrive(new ArriveVisit(1L, "A1", ARRIVAL, null), actor, key())),
				command("VISIT_ASSIGN_PARKING",
						(service, actor) -> service.assignParking(new AssignParking(1L, "A1", null), actor, key())),
				command("VISIT_DEPART",
						(service, actor) -> service.depart(new VisitTransition(1L, DEPARTURE), actor, key())),
				command("VISIT_CANCEL", (service, actor) -> service.cancel(new CancelVisit(1L, null), actor, key())));
	}

	private static Arguments command(String action, BiConsumer<VisitService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private long createVisit() {
		return this.visits.create(new CreateVisit("N1", ARRIVAL, DEPARTURE, null), this.writer, key()).value()
				.visitId();
	}

	private void assertCancelRefused(long visit) {
		String row = row(visit);
		int recorded = events().size();

		assertThatThrownBy(() -> this.visits.cancel(new CancelVisit(visit, null), this.writer, key()))
				.isInstanceOfSatisfying(DomainConflictException.class,
						failure -> assertThat(failure.code()).isEqualTo("VISIT_STATE_CONFLICT"));

		assertThat(row(visit)).isEqualTo(row);
		assertThat(events()).hasSize(recorded);
	}

	private void assertUpdateRefused(UpdateVisit command, String code) {
		String row = row(command.visitId());
		int recorded = events().size();

		assertThatThrownBy(() -> this.visits.update(command, this.writer)).isInstanceOfSatisfying(DomainException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));

		assertThat(row(command.visitId())).isEqualTo(row);
		assertThat(events()).hasSize(recorded);
	}

	// The columns an update must leave alone.
	private String untouched(long visit) {
		return this.jdbc.sql("""
				SELECT ROW(tail_number, parking_spot_code, status, actual_arrival_at, actual_departure_at)::text
				FROM aircraft_visits WHERE visit_id = :visit
				""").param("visit", visit).query(String.class).single();
	}

	private String row(long visit) {
		return this.jdbc.sql("SELECT v::text FROM aircraft_visits v WHERE visit_id = :visit").param("visit", visit)
				.query(String.class).single();
	}

	private String status(long visit) {
		return this.jdbc.sql("SELECT status::text FROM aircraft_visits WHERE visit_id = :visit").param("visit", visit)
				.query(String.class).single();
	}

	private String spot(long visit) {
		return this.jdbc.sql("SELECT parking_spot_code FROM aircraft_visits WHERE visit_id = :visit")
				.param("visit", visit).query(String.class).single();
	}

	private List<Object> cancellationReasons() {
		return events().stream().filter(event -> event.get("action").equals("VISIT_CANCEL"))
				.map(event -> event.get("reason")).toList();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_id, array_to_string(changed_fields, ',') AS changed,
				    before_values::text AS before_text, after_values::text AS after_text, reason
				FROM audit_events WHERE actor_subject = :subject AND target_type = 'AIRCRAFT_VISIT'
				ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}
}
