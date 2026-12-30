package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ParkingPreferenceServiceTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_preference_test")
			.withPassword("preference-test-password");

	@Autowired
	private ParkingPreferenceService preferences;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	private final String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
	private final String area = "A-" + this.suffix;
	private final String spot = "S-" + this.suffix;
	private final String alpha = "ALPHA_" + this.suffix;
	private final String bravo = "BRAVO_" + this.suffix;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + this.suffix;

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.PARKING_READ, Capability.PARKING_WRITE));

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
	void createParents() {
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES (:code, :code)").param("code", this.area)
				.update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", this.spot).param("area", this.area).update();
		for (String category : new String[]{this.alpha, this.bravo}) {
			this.jdbc.sql("INSERT INTO aircraft_categories (code, name) VALUES (:code, :code)").param("code", category)
					.update();
		}
	}

	@Test
	void anAreaPreferenceIsCreatedReRankedListedAndRemovedWithAnAuditEventEach() {
		saveArea(this.area, this.alpha, 3);
		saveArea(this.area, this.bravo, 2);
		assertThat(saveArea(this.area, this.alpha, 1).preferenceRank()).isEqualTo((short) 1);

		assertThat(this.preferences.areaPreferences(this.area.toLowerCase(Locale.ROOT), this.writer))
				.extracting(ParkingAreaPreference::aircraftCategoryCode, ParkingAreaPreference::preferenceRank)
				.containsExactly(tuple(this.alpha, (short) 1), tuple(this.bravo, (short) 2));

		this.preferences.removeAreaPreference(this.area.toLowerCase(Locale.ROOT), this.alpha.toLowerCase(Locale.ROOT),
				this.writer);

		assertThat(this.preferences.areaPreferences(this.area, this.writer))
				.extracting(ParkingAreaPreference::aircraftCategoryCode).containsExactly(this.bravo);
		assertAudited("PARKING_AREA_PREFERENCE", this.area);
	}

	@Test
	void aSpotPreferenceIsCreatedReRankedListedAndRemovedWithAnAuditEventEach() {
		saveSpot(this.spot, this.alpha, 3);
		saveSpot(this.spot, this.bravo, 2);
		assertThat(saveSpot(this.spot, this.alpha, 1).preferenceRank()).isEqualTo((short) 1);

		assertThat(this.preferences.spotPreferences(this.spot.toLowerCase(Locale.ROOT), this.writer))
				.extracting(ParkingSpotPreference::aircraftCategoryCode, ParkingSpotPreference::preferenceRank)
				.containsExactly(tuple(this.alpha, (short) 1), tuple(this.bravo, (short) 2));

		this.preferences.removeSpotPreference(this.spot.toLowerCase(Locale.ROOT), this.alpha.toLowerCase(Locale.ROOT),
				this.writer);

		assertThat(this.preferences.spotPreferences(this.spot, this.writer))
				.extracting(ParkingSpotPreference::aircraftCategoryCode).containsExactly(this.bravo);
		assertAudited("PARKING_SPOT_PREFERENCE", this.spot);
	}

	@Test
	void savingTheRankAPreferenceAlreadyHasIsAuditedWithNoChangedField() {
		saveArea(this.area, this.alpha, 2);
		saveArea(this.area, this.alpha, 2);
		saveSpot(this.spot, this.alpha, 2);
		saveSpot(this.spot, this.alpha, 2);

		assertThat(events()).extracting("action", "changed", "before_rank", "after_rank").containsExactly(
				tuple("PARKING_AREA_PREFERENCE_SAVE", "preferenceRank", null, "2"),
				tuple("PARKING_AREA_PREFERENCE_SAVE", "", "2", "2"),
				tuple("PARKING_SPOT_PREFERENCE_SAVE", "preferenceRank", null, "2"),
				tuple("PARKING_SPOT_PREFERENCE_SAVE", "", "2", "2"));
	}

	@Test
	void theSecondOfTwoFirstSavesOfAnAreaPreferenceRecordsTheRankOfTheFirst() throws Exception {
		race(() -> saveArea(this.area, this.alpha, 3), () -> saveArea(this.area, this.alpha, 1));

		assertThat(this.preferences.areaPreferences(this.area, this.writer))
				.extracting(ParkingAreaPreference::preferenceRank).containsExactly((short) 1);
		assertSecondSaveFollowsFirst();
	}

	@Test
	void theSecondOfTwoFirstSavesOfASpotPreferenceRecordsTheRankOfTheFirst() throws Exception {
		race(() -> saveSpot(this.spot, this.alpha, 3), () -> saveSpot(this.spot, this.alpha, 1));

		assertThat(this.preferences.spotPreferences(this.spot, this.writer))
				.extracting(ParkingSpotPreference::preferenceRank).containsExactly((short) 1);
		assertSecondSaveFollowsFirst();
	}

	// The area and the spot are locked before the save, the category by its foreign
	// key during the save.
	@Test
	void aSaveThatCannotGetALockIsAConcurrentModification() {
		String areaRow = "SELECT area_code FROM parking_areas WHERE area_code = :code FOR UPDATE";
		String spotRow = "SELECT spot_code FROM parking_spots WHERE spot_code = :code FOR UPDATE";
		String categoryRow = "SELECT code FROM aircraft_categories WHERE code = :code FOR UPDATE";

		assertConcurrentModification(areaRow, this.area, () -> saveArea(this.area, this.alpha, 1));
		assertConcurrentModification(categoryRow, this.alpha, () -> saveArea(this.area, this.alpha, 1));
		assertConcurrentModification(spotRow, this.spot, () -> saveSpot(this.spot, this.alpha, 1));
		assertConcurrentModification(categoryRow, this.alpha, () -> saveSpot(this.spot, this.alpha, 1));
		assertThat(events()).isEmpty();
	}

	@Test
	void anUnknownAreaSpotOrCategoryIsNamed() {
		String missing = "MISSING_" + this.suffix;

		assertNotFound(() -> saveArea(missing, this.alpha, 1), "PARKING_AREA_NOT_FOUND", "parkingAreaCode", missing);
		assertNotFound(() -> this.preferences.areaPreferences(missing, this.writer), "PARKING_AREA_NOT_FOUND",
				"parkingAreaCode", missing);
		assertNotFound(() -> saveSpot(missing, this.alpha, 1), "PARKING_SPOT_NOT_FOUND", "parkingSpotCode", missing);
		assertNotFound(() -> this.preferences.spotPreferences(missing, this.writer), "PARKING_SPOT_NOT_FOUND",
				"parkingSpotCode", missing);
		assertNotFound(() -> saveArea(this.area, missing, 1), "AIRCRAFT_CATEGORY_NOT_FOUND", "code", missing);
		assertNotFound(() -> saveSpot(this.spot, missing, 1), "AIRCRAFT_CATEGORY_NOT_FOUND", "code", missing);
		assertThat(events()).isEmpty();
	}

	@Test
	void removingAPreferenceThatIsNotThereIsNotFound() {
		assertNotFound(() -> this.preferences.removeAreaPreference(this.area, this.alpha, this.writer),
				"PARKING_PREFERENCE_NOT_FOUND", "parkingAreaCode", this.area);
		assertNotFound(() -> this.preferences.removeSpotPreference(this.spot, this.alpha, this.writer),
				"PARKING_PREFERENCE_NOT_FOUND", "parkingSpotCode", this.spot);
		assertThat(events()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<ParkingPreferenceService, ActorContext> write,
			String action, String targetType) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_WRITE)));

		assertThatThrownBy(() -> write.accept(this.preferences, outsider))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(events()).singleElement().satisfies(event -> assertThat(event).containsEntry("action", action)
				.containsEntry("outcome", "denied").containsEntry("target_type", targetType));
	}

	@Test
	void aReadWithoutTheReadCapabilityIsRefused() {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_READ)));

		assertThatThrownBy(() -> this.preferences.areaPreferences(this.area, outsider))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> this.preferences.spotPreferences(this.spot, outsider))
				.isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		return Stream.of(
				write("PARKING_AREA_PREFERENCE_SAVE", "PARKING_AREA_PREFERENCE",
						(service, actor) -> service
								.saveAreaPreference(new ParkingAreaPreference("A", "B", (short) 1, null), actor)),
				write("PARKING_AREA_PREFERENCE_REMOVE", "PARKING_AREA_PREFERENCE",
						(service, actor) -> service.removeAreaPreference("A", "B", actor)),
				write("PARKING_SPOT_PREFERENCE_SAVE", "PARKING_SPOT_PREFERENCE",
						(service, actor) -> service
								.saveSpotPreference(new ParkingSpotPreference("S", "B", (short) 1, null), actor)),
				write("PARKING_SPOT_PREFERENCE_REMOVE", "PARKING_SPOT_PREFERENCE",
						(service, actor) -> service.removeSpotPreference("S", "B", actor)));
	}

	private static Arguments write(String action, String targetType,
			BiConsumer<ParkingPreferenceService, ActorContext> call) {
		return Arguments.of(call, action, targetType);
	}

	private ParkingAreaPreference saveArea(String areaCode, String category, int rank) {
		return this.preferences.saveAreaPreference(new ParkingAreaPreference(areaCode, category, (short) rank, null),
				this.writer);
	}

	private ParkingSpotPreference saveSpot(String spotCode, String category, int rank) {
		return this.preferences.saveSpotPreference(new ParkingSpotPreference(spotCode, category, (short) rank, null),
				this.writer);
	}

	/** The events of creating two preferences, re-ranking one and removing it. */
	private void assertAudited(String targetType, String ownerCode) {
		String save = targetType + "_SAVE";
		String alphaId = ownerCode + "/" + this.alpha;

		assertThat(events())
				.extracting("action", "outcome", "target_type", "target_id", "changed", "before_rank", "after_rank")
				.containsExactly(tuple(save, "success", targetType, alphaId, "preferenceRank", null, "3"),
						tuple(save, "success", targetType, ownerCode + "/" + this.bravo, "preferenceRank", null, "2"),
						tuple(save, "success", targetType, alphaId, "preferenceRank", "3", "1"),
						tuple(targetType + "_REMOVE", "success", targetType, alphaId, "preferenceRank", "1", null));
	}

	private void assertSecondSaveFollowsFirst() {
		assertThat(events()).extracting("changed", "before_rank", "after_rank")
				.containsExactly(tuple("preferenceRank", null, "3"), tuple("preferenceRank", "3", "1"));
	}

	// Holds the row in one transaction while the save runs in another, which gives
	// up waiting for it.
	private void assertConcurrentModification(String lockRow, String code, Runnable save) {
		TransactionTemplate saving = new TransactionTemplate(this.transactions);
		saving.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		new TransactionTemplate(this.transactions).executeWithoutResult(holding -> {
			this.jdbc.sql(lockRow).param("code", code).query(String.class).single();
			assertThatThrownBy(() -> saving.executeWithoutResult(status -> {
				this.jdbc.sql("SET LOCAL lock_timeout = 50").update();
				save.run();
			})).isInstanceOfSatisfying(DomainConflictException.class,
					failure -> assertThat(failure.code()).isEqualTo("CONCURRENT_MODIFICATION"));
		});
	}

	// Holds the first operation uncommitted until the second is waiting on it,
	// then commits the first and lets the second finish.
	private void race(Runnable first, Runnable second) throws Exception {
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
			waiter.get(10, TimeUnit.SECONDS);
		} finally {
			commitFirst.countDown();
			executor.shutdown();
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitBlockedSession(Future<?> operation) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(operation.isDone()).as("second operation finished without waiting").isFalse();
			assertThat(Instant.now()).as("second operation never waited on a lock").isBefore(deadline);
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

	private static void assertNotFound(ThrowingCallable operation, String code, String detail, String value) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(DomainNotFoundException.class, failure -> {
			assertThat(failure.code()).isEqualTo(code);
			assertThat(failure.details()).containsEntry(detail, value);
		});
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed,
				    before_values ->> 'preferenceRank' AS before_rank, after_values ->> 'preferenceRank' AS after_rank
				FROM audit_events WHERE actor_subject = :subject ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}
}
