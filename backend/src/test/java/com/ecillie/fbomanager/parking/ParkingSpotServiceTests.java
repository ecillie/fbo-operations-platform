package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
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
class ParkingSpotServiceTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_parking_test")
			.withPassword("parking-test-password");

	@Autowired
	private ParkingSpotService spots;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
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

	@BeforeEach
	void seedAreas() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		area("OPEN", null, true);
		area("OTHER", null, true);
		area("CLOSED", null, false);
		area("UNDER_CLOSED", "CLOSED", true);
	}

	@Test
	void readingGivesStatusOccupancyAndAvailability() {
		create("A1", "OPEN");
		create("A2", "OPEN");
		create("A3", "OTHER");
		arrive("N1", "A2");
		this.spots.takeOutOfService("A3", null, this.writer);

		assertThat(this.spots.spot("a2", this.writer))
				.extracting(view -> view.spot().status(), SpotView::occupied, SpotView::available)
				.containsExactly(OperationalStatus.AVAILABLE, true, false);
		assertThat(this.spots.spots(filter(null, null), page(), this.writer).items())
				.extracting(view -> view.spot().spotCode(), view -> view.spot().status(), SpotView::occupied,
						SpotView::available)
				.containsExactly(tuple("A1", OperationalStatus.AVAILABLE, false, true),
						tuple("A2", OperationalStatus.AVAILABLE, true, false),
						tuple("A3", OperationalStatus.OUT_OF_SERVICE, false, false));
		assertThat(this.spots.spots(filter("other", null), page(), this.writer).items())
				.extracting(view -> view.spot().spotCode()).containsExactly("A3");
		assertThat(this.spots.spots(filter(null, "NO_SUCH_CATEGORY"), page(), this.writer).items()).isEmpty();
	}

	@Test
	void anUnknownSpotOrAreaIsNotFoundAndNothingIsRecorded() {
		assertFailure(() -> this.spots.spot("NONE", this.writer), DomainNotFoundException.class,
				"PARKING_SPOT_NOT_FOUND");
		assertFailure(() -> this.spots.updateSpot(spot("NONE", "OPEN", "None"), this.writer),
				DomainNotFoundException.class, "PARKING_SPOT_NOT_FOUND");
		assertFailure(() -> this.spots.takeOutOfService("NONE", null, this.writer), DomainNotFoundException.class,
				"PARKING_SPOT_NOT_FOUND");
		assertFailure(() -> this.spots.returnToService("NONE", this.writer), DomainNotFoundException.class,
				"PARKING_SPOT_NOT_FOUND");
		assertFailure(() -> this.spots.spots(filter("NONE", null), page(), this.writer), DomainNotFoundException.class,
				"PARKING_AREA_NOT_FOUND");
		assertFailure(() -> this.spots.createSpot(spot("A1", "NONE", "A1"), this.writer), DomainNotFoundException.class,
				"PARKING_AREA_NOT_FOUND");
		assertThat(events()).isEmpty();

		create("A1", "OPEN");
		assertFailure(() -> this.spots.updateSpot(spot("A1", "NONE", "A1"), this.writer), DomainNotFoundException.class,
				"PARKING_AREA_NOT_FOUND");
		assertThat(events()).hasSize(1);
	}

	@Test
	void aSpotStartsInServiceEvenInAClosedAreaAndATakenCodeIsAConflict() {
		SpotView created = this.spots.createSpot(
				new ParkingSpot("a1", "under_closed", "First", OperationalStatus.OUT_OF_SERVICE, "Note", null),
				this.writer);

		assertThat(created).extracting(view -> view.spot().spotCode(), view -> view.spot().status(), SpotView::occupied,
				SpotView::available).containsExactly("A1", OperationalStatus.AVAILABLE, false, false);
		assertFailure(() -> this.spots.createSpot(spot("A1", "OPEN", "Second"), this.writer),
				DomainConflictException.class, "PARKING_CONFLICT");
		assertThat(events()).hasSize(1);
	}

	@Test
	void replacingChangesTheAreaNameAndNotesButNotTheStatus() {
		create("A1", "OPEN");
		this.spots.takeOutOfService("A1", null, this.writer);

		SpotView updated = this.spots.updateSpot(
				new ParkingSpot("a1", "OTHER", "Renamed", OperationalStatus.AVAILABLE, "New note", null), this.writer);

		assertThat(updated.spot())
				.extracting(ParkingSpot::parkingAreaCode, ParkingSpot::name, ParkingSpot::notes, ParkingSpot::status)
				.containsExactly("OTHER", "Renamed", "New note", OperationalStatus.OUT_OF_SERVICE);
	}

	@Test
	void anOccupiedSpotCannotMoveFromAnOpenAreaIntoAClosedOne() {
		create("A1", "OPEN");
		create("A2", "OPEN");
		arrive("N1", "A1");

		assertFailure(() -> this.spots.updateSpot(spot("A1", "UNDER_CLOSED", "A1"), this.writer),
				DomainConflictException.class, "PARKING_SPOT_OCCUPIED");
		assertThat(this.spots.spot("A1", this.writer).spot().parkingAreaCode()).isEqualTo("OPEN");

		assertThat(this.spots.updateSpot(spot("A1", "OTHER", "A1"), this.writer).occupied()).isTrue();
		assertThat(this.spots.updateSpot(spot("A2", "CLOSED", "A2"), this.writer).available()).isFalse();
	}

	@Test
	void anOccupiedSpotInAClosedAreaChangesInPlaceButCannotMoveIntoAnotherClosedArea() {
		create("A1", "CLOSED");
		create("A2", "CLOSED");
		arrive("N1", "A1");

		assertFailure(() -> this.spots.updateSpot(spot("A1", "UNDER_CLOSED", "A1"), this.writer),
				DomainConflictException.class, "PARKING_SPOT_OCCUPIED");
		assertThat(this.spots.spot("A1", this.writer).spot().parkingAreaCode()).isEqualTo("CLOSED");

		SpotView renamed = this.spots.updateSpot(
				new ParkingSpot("a1", "closed", "Renamed", OperationalStatus.AVAILABLE, "New note", null), this.writer);
		assertThat(renamed.occupied()).isTrue();
		assertThat(renamed.spot()).extracting(ParkingSpot::parkingAreaCode, ParkingSpot::name, ParkingSpot::notes)
				.containsExactly("CLOSED", "Renamed", "New note");
		assertThat(this.spots.updateSpot(spot("A1", "OPEN", "A1"), this.writer).occupied()).isTrue();
		assertThat(this.spots.updateSpot(spot("A2", "UNDER_CLOSED", "A2"), this.writer).spot().parkingAreaCode())
				.isEqualTo("UNDER_CLOSED");
	}

	@Test
	void anArrivalAheadOfAMoveIntoAClosedAreaMakesTheMoveRefused() throws Exception {
		create("A1", "OPEN");
		long visit = inboundVisit("N1");

		Future<?> move = race(() -> arrive(visit, "A1"),
				() -> this.spots.updateSpot(spot("A1", "CLOSED", "A1"), this.writer));

		assertRefused(move, DomainConflictException.class, "PARKING_SPOT_OCCUPIED");
		assertThat(this.spots.spot("A1", this.writer))
				.extracting(view -> view.spot().parkingAreaCode(), SpotView::occupied).containsExactly("OPEN", true);
	}

	@Test
	void aMoveIntoAClosedAreaAheadOfAnArrivalMakesTheArrivalRefused() throws Exception {
		create("A1", "OPEN");
		long visit = inboundVisit("N1");

		Future<?> arrival = race(() -> this.spots.updateSpot(spot("A1", "CLOSED", "A1"), this.writer),
				() -> arrive(visit, "A1"));

		assertRefused(arrival, DomainValidationException.class, "PARKING_AREA_CLOSED");
		assertThat(this.spots.spot("A1", this.writer))
				.extracting(view -> view.spot().parkingAreaCode(), SpotView::occupied).containsExactly("CLOSED", false);
	}

	@Test
	void onlyAnEmptySpotGoesOutOfServiceAndItCanBeReturned() {
		create("A1", "OPEN");
		create("A2", "OPEN");
		arrive("N1", "A1");

		assertFailure(() -> this.spots.takeOutOfService("A1", "Repairs", this.writer), DomainConflictException.class,
				"PARKING_SPOT_OCCUPIED");
		assertThat(this.spots.spot("A1", this.writer).spot().status()).isEqualTo(OperationalStatus.AVAILABLE);
		assertThat(events()).hasSize(2);

		assertThat(this.spots.takeOutOfService("a2", "Repairs", this.writer))
				.extracting(view -> view.spot().status(), SpotView::available)
				.containsExactly(OperationalStatus.OUT_OF_SERVICE, false);
		assertThat(this.spots.returnToService("a2", this.writer))
				.extracting(view -> view.spot().status(), SpotView::available)
				.containsExactly(OperationalStatus.AVAILABLE, true);
	}

	@Test
	void anArrivalThatLocksTheSpotFirstStopsItGoingOutOfService() throws Exception {
		create("A1", "OPEN");
		long visit = inboundVisit("N1");

		Future<?> shutdown = race(() -> arrive(visit, "A1"),
				() -> this.spots.takeOutOfService("A1", null, this.writer));

		assertRefused(shutdown, DomainConflictException.class, "PARKING_SPOT_OCCUPIED");
		assertThat(this.spots.spot("A1", this.writer).spot().status()).isEqualTo(OperationalStatus.AVAILABLE);
	}

	@Test
	void eachAcceptedWriteIsAuditedWithItsReasonAndWithoutNotes() {
		this.spots.createSpot(
				new ParkingSpot("A1", "OPEN", "First", OperationalStatus.AVAILABLE, "Private remark", null),
				this.writer);
		this.spots.updateSpot(new ParkingSpot("A1", "OPEN", "First", OperationalStatus.AVAILABLE, "Other remark", null),
				this.writer);
		this.spots.takeOutOfService("A1", "  Resurfacing  ", this.writer);
		this.spots.returnToService("A1", this.writer);
		this.spots.takeOutOfService("A1", null, this.writer);
		this.spots.takeOutOfService("A1", "  ", this.writer);

		assertThat(events()).extracting("action", "outcome", "target_id", "changed", "reason").containsExactly(
				tuple("PARKING_SPOT_CREATE", "success", "A1", "spotCode,parkingAreaCode,name,status,notes", null),
				tuple("PARKING_SPOT_UPDATE", "success", "A1", "notes", null),
				tuple("PARKING_SPOT_TAKE_OUT_OF_SERVICE", "success", "A1", "status", "Resurfacing"),
				tuple("PARKING_SPOT_RETURN_TO_SERVICE", "success", "A1", "status", null),
				tuple("PARKING_SPOT_TAKE_OUT_OF_SERVICE", "success", "A1", "status", null),
				tuple("PARKING_SPOT_TAKE_OUT_OF_SERVICE", "success", "A1", "", null));
		assertThat(events()).allSatisfy(event -> assertThat(event.get("before_text") + " " + event.get("after_text"))
				.doesNotContain("remark", "notes"));
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<ParkingSpotService, ActorContext> write,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_WRITE)));

		assertThatThrownBy(() -> write.accept(this.spots, outsider)).isInstanceOf(DomainAuthorizationException.class);

		assertThat(this.jdbc.sql("SELECT count(*) FROM parking_spots").query(Long.class).single()).isZero();
		assertThat(events()).singleElement().satisfies(
				event -> assertThat(event).containsEntry("action", action).containsEntry("outcome", "denied"));
	}

	@Test
	void aReadWithoutTheReadCapabilityIsRefused() {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_READ)));

		assertThatThrownBy(() -> this.spots.spot("A1", outsider)).isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> this.spots.spots(filter(null, null), page(), outsider))
				.isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		return Stream.of(
				write("PARKING_SPOT_CREATE", (service, actor) -> service.createSpot(spot("A1", "OPEN", "A1"), actor)),
				write("PARKING_SPOT_UPDATE", (service, actor) -> service.updateSpot(spot("A1", "OPEN", "A1"), actor)),
				write("PARKING_SPOT_TAKE_OUT_OF_SERVICE",
						(service, actor) -> service.takeOutOfService("A1", null, actor)),
				write("PARKING_SPOT_RETURN_TO_SERVICE", (service, actor) -> service.returnToService("A1", actor)));
	}

	private static Arguments write(String action, BiConsumer<ParkingSpotService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private static <T extends DomainException> void assertFailure(ThrowingCallable operation, Class<T> type,
			String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(type,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	// A deadlock would be reported as a concurrent modification instead.
	private static <T extends DomainException> void assertRefused(Future<?> operation, Class<T> type, String code) {
		assertThatThrownBy(() -> operation.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
				.isInstanceOfSatisfying(type, failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private static ParkingSpot spot(String code, String areaCode, String name) {
		return new ParkingSpot(code, areaCode, name, OperationalStatus.AVAILABLE, null, null);
	}

	private static SpotViewFilter filter(String areaCode, String category) {
		return new SpotViewFilter(areaCode, null, null, null, category);
	}

	private static RepositoryPageRequest page() {
		return new RepositoryPageRequest(0, 10, "spotCode", Direction.ASC);
	}

	private void create(String code, String areaCode) {
		this.spots.createSpot(spot(code, areaCode, code), this.writer);
	}

	private void area(String code, String parent, boolean active) {
		this.jdbc.sql("""
				INSERT INTO parking_areas (area_code, parent_area_code, name, is_active)
				VALUES (:code, :parent, :code, :active)
				""").param("code", code).param("parent", parent).param("active", active).update();
	}

	// Stores the visit directly, so the spot may lie in a closed area.
	private void arrive(String tail, String spotCode) {
		aircraft(tail);
		this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES (:tail, :spot, 'ON_RAMP', CURRENT_TIMESTAMP)
				""").param("tail", tail).param("spot", spotCode).update();
	}

	private void arrive(long visitId, String spotCode) {
		this.visits.arrive(new ArriveVisit(visitId, spotCode, Instant.now()), this.writer,
				new IdempotencyKey(UUID.randomUUID().toString()));
	}

	private long inboundVisit(String tail) {
		aircraft(tail);
		return this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, status) VALUES (:tail, 'INBOUND') RETURNING visit_id
				""").param("tail", tail).query(Long.class).single();
	}

	private void aircraft(String tail) {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
	}

	// Holds the first operation uncommitted until the second is waiting on it,
	// then commits the first and returns the second.
	private Future<?> race(Runnable first, Runnable second) throws Exception {
		CountDownLatch firstDone = new CountDownLatch(1);
		CountDownLatch commitFirst = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> holder = executor
					.submit(() -> new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
						first.run();
						firstDone.countDown();
						await(commitFirst);
					}));
			await(firstDone);
			Future<?> waiter = executor.submit(second);
			awaitBlockedSession(waiter);
			commitFirst.countDown();
			holder.get(10, TimeUnit.SECONDS);
			return waiter;
		} finally {
			commitFirst.countDown();
			executor.shutdown();
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitBlockedSession(Future<?> write) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(write.isDone()).as("second write finished without waiting").isFalse();
			assertThat(Instant.now()).as("second write never waited on a lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(interrupted);
		}
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed,
				    reason, before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject AND target_type = 'PARKING_SPOT' ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}
}
