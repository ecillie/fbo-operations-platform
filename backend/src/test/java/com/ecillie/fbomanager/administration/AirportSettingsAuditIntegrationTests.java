package com.ecillie.fbomanager.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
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
class AirportSettingsAuditIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");
	private static final AirportSettings ORIGINAL = settings("Synthetic Field", "SYN", "America/New_York");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_settings_test")
			.withPassword("settings-test-password");

	@Autowired
	private AdministrationService administration;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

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
	void removeSettings() {
		this.jdbc.sql("DELETE FROM airport_settings").update();
	}

	@Test
	void aFirstSaveRecordsTheNewValuesAndNoOldOnes() {
		this.administration.saveAirportSettings(settings("Synthetic Field", null, "America/New_York"),
				"  initial setup \n", writer(this.subject));

		assertThat(events(this.subject)).singleElement().satisfies(event -> assertThat(event)
				.containsEntry("action", "CONFIGURATION_CHANGE").containsEntry("outcome", "success")
				.containsEntry("target_type", "AIRPORT_SETTINGS").containsEntry("target_id", "KSYN")
				.containsEntry("reason", "initial setup").containsEntry("changed", "icaoCode,name,timezone")
				.containsEntry("before_text", null).containsEntry("after_text",
						"{\"name\": \"Synthetic Field\", \"icaoCode\": \"KSYN\", \"timezone\": \"America/New_York\"}"));
	}

	@Test
	void aChangeRecordsOldAndNewValuesOfTheChangedFieldsOnly() {
		saveOriginal();

		this.administration.saveAirportSettings(settings("Renamed Field", null, "America/New_York"), "rename",
				writer(this.subject));

		assertThat(events(this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("changed", "name,iataCode")
						.containsEntry("before_text", "{\"name\": \"Synthetic Field\", \"iataCode\": \"SYN\"}")
						.containsEntry("after_text", "{\"name\": \"Renamed Field\", \"iataCode\": null}"));
	}

	@Test
	void aSaveThatChangesNothingIsRecordedWithNoChangedFields() {
		saveOriginal();

		this.administration.saveAirportSettings(ORIGINAL, "confirm", writer(this.subject));

		assertThat(events(this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("outcome", "success").containsEntry("changed", ""));
	}

	@Test
	void aSecondAirportIsRefusedAndChangesNothing() {
		saveOriginal();
		AirportSettings other = new AirportSettings("KOTH", "Other Field", "OTH", ZoneId.of("UTC"), null);

		assertThatThrownBy(() -> this.administration.saveAirportSettings(other, "move", writer(this.subject)))
				.isInstanceOfSatisfying(DomainConflictException.class,
						failure -> assertThat(failure.code()).isEqualTo("AIRPORT_ALREADY_CONFIGURED"));

		assertThat(storedName()).isEqualTo("Synthetic Field");
		assertThat(events(this.subject)).isEmpty();
	}

	@Test
	void aReasonOfTheMaximumLengthIsStoredWhole() {
		String reason = "r".repeat(500);

		this.administration.saveAirportSettings(ORIGINAL, " " + reason + " ", writer(this.subject));

		assertThat(events(this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("reason", reason));
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "  \t\n", "nul\0character"})
	void aMissingOrUnstorableReasonSavesNothing(String reason) {
		assertRejected(reason);
	}

	@Test
	void anOverLongReasonSavesNothing() {
		assertRejected("r".repeat(501));
	}

	@Test
	void anActorWithoutTheWriteCapabilityIsRecordedAsDeniedAndChangesNothing() {
		saveOriginal();
		ActorContext reader = new ActorContext(this.subject, Set.of(Capability.ADMINISTRATION_READ));

		assertThatThrownBy(() -> this.administration.saveAirportSettings(settings("Renamed Field", "SYN", "UTC"),
				"rename", reader)).isInstanceOf(DomainAuthorizationException.class);

		assertThat(storedName()).isEqualTo("Synthetic Field");
		assertThat(events(this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "CONFIGURATION_CHANGE")
						.containsEntry("outcome", "denied").containsEntry("error_code", "CAPABILITY_REQUIRED")
						.containsEntry("target_type", "AIRPORT_SETTINGS").containsEntry("target_id", null)
						.containsEntry("after_text", null));
	}

	@Test
	void aSaveWhoseAuditEventCannotBeStoredLeavesTheSettingsUnchanged() {
		saveOriginal();
		// ActorContext accepts surrounding space; the audit_events table does not.
		String padded = " " + this.subject + " ";

		assertThatThrownBy(() -> this.administration.saveAirportSettings(settings("Renamed Field", "SYN", "UTC"),
				"rename", writer(padded))).isInstanceOf(DomainValidationException.class);

		assertThat(storedName()).isEqualTo("Synthetic Field");
		assertThat(events(padded)).isEmpty();
	}

	@Test
	void concurrentFirstSavesEachRecordTheValuesTheyReplaced() throws Exception {
		saveConcurrently();

		assertThat(events("second-" + this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("changed", "name")
						.containsEntry("before_text", "{\"name\": \"First Field\"}")
						.containsEntry("after_text", "{\"name\": \"Second Field\"}"));
	}

	@Test
	void concurrentChangesEachRecordTheValuesTheyReplaced() throws Exception {
		saveOriginal();

		saveConcurrently();

		assertThat(events("second-" + this.subject)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("changed", "name")
						.containsEntry("before_text", "{\"name\": \"First Field\"}")
						.containsEntry("after_text", "{\"name\": \"Second Field\"}"));
	}

	// Holds the first save uncommitted until the second is waiting on it.
	private void saveConcurrently() throws Exception {
		CountDownLatch firstSaved = new CountDownLatch(1);
		CountDownLatch commitFirst = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> first = executor
					.submit(() -> new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
						this.administration.saveAirportSettings(settings("First Field", "SYN", "America/New_York"),
								"first", writer("first-" + this.subject));
						firstSaved.countDown();
						await(commitFirst);
					}));
			await(firstSaved);
			Future<?> second = executor.submit(() -> this.administration.saveAirportSettings(
					settings("Second Field", "SYN", "America/New_York"), "second", writer("second-" + this.subject)));
			awaitBlockedSession(second);
			commitFirst.countDown();
			first.get(10, TimeUnit.SECONDS);
			second.get(10, TimeUnit.SECONDS);
		} finally {
			commitFirst.countDown();
			executor.shutdownNow();
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitBlockedSession(Future<?> save) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(save.isDone()).as("second save finished without waiting").isFalse();
			assertThat(Instant.now()).as("second save never waited on a lock").isBefore(deadline);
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

	private void assertRejected(String reason) {
		saveOriginal();

		assertThatThrownBy(() -> this.administration.saveAirportSettings(settings("Renamed Field", "SYN", "UTC"),
				reason, writer(this.subject))).isInstanceOfSatisfying(DomainValidationException.class,
						failure -> assertThat(failure.code()).isEqualTo("CHANGE_REASON_INVALID"));

		assertThat(storedName()).isEqualTo("Synthetic Field");
		assertThat(events(this.subject)).isEmpty();
	}

	private void saveOriginal() {
		this.administration.saveAirportSettings(ORIGINAL, "setup", writer("setup-" + this.subject));
	}

	private String storedName() {
		return this.jdbc.sql("SELECT name FROM airport_settings").query(String.class).single();
	}

	private List<Map<String, Object>> events(String actorSubject) {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, reason, error_code,
				    array_to_string(changed_fields, ',') AS changed, before_values::text AS before_text,
				    after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject
				""").param("subject", actorSubject).query().listOfRows();
	}

	private static ActorContext writer(String subject) {
		return new ActorContext(subject, Set.of(Capability.ADMINISTRATION_WRITE));
	}

	private static AirportSettings settings(String name, String iataCode, String timezone) {
		return new AirportSettings("KSYN", name, iataCode, ZoneId.of(timezone), null);
	}
}
