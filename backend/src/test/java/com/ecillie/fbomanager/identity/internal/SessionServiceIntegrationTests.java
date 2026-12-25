package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.identity.internal.SessionService.ActiveSession;
import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.shared.AuthenticationProperties;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
@Import(SessionServiceIntegrationTests.TestTime.class)
class SessionServiceIntegrationTests {

	private static final String CURRENT_KEY = key(1);
	private static final String PREVIOUS_KEY = key(2);
	private static final Instant START = Instant.parse("2026-03-01T08:00:00Z");

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_session_test")
			.withPassword("session-test-password");

	@Autowired
	private SessionService sessions;

	@Autowired
	private IdentityRepository repository;

	@Autowired
	private WorkforceResourceAccess workers;

	@Autowired
	private AuditLog auditLog;

	@Autowired
	private MutableClock clock;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	private long workerId;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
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
		registry.add("fbo.auth.session.current-key", () -> CURRENT_KEY);
		registry.add("fbo.auth.session.previous-key", () -> PREVIOUS_KEY);
	}

	@BeforeEach
	void createWorker() {
		this.clock.now = START;
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Line Technician') ON CONFLICT DO NOTHING").update();
		this.workerId = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name, email)
				VALUES ('Line Technician', 'Synthetic', 'Worker', :email) RETURNING worker_id
				""").param("email", UUID.randomUUID() + "@example.test").query(Long.class).single();
	}

	@Test
	void onlyKeyedHashesOfARandomValueAreStored() {
		CreatedSession first = create();
		CreatedSession second = create();

		assertThat(Base64.getUrlDecoder().decode(first.value())).hasSize(32);
		assertThat(second.value()).isNotEqualTo(first.value());
		assertThat(first.toString()).doesNotContain(first.value());
		String stored = this.jdbc.sql("""
				SELECT concat_ws(' ', session_hash, csrf_hash) FROM application_sessions
				WHERE application_session_id = :id
				""").param("id", first.sessionId()).query(String.class).single();
		assertThat(stored).matches("[0-9a-f]{64} [0-9a-f]{64}").doesNotContain(first.value());
		assertThat(check(first.value()))
				.contains(new ActiveSession(first.sessionId(), this.workerId, "Line Technician", Set.of(), null));
	}

	@Test
	void thePreviousKeyIsAcceptedAndAnyOtherKeyIsRefused() {
		CreatedSession previous = inTransaction(() -> serviceWithKey(PREVIOUS_KEY).create(this.workerId, null));
		CreatedSession other = inTransaction(() -> serviceWithKey(key(3)).create(this.workerId, null));

		assertThat(check(previous.value())).isPresent();
		assertThat(check(other.value())).isEmpty();
		assertThat(check(null)).isEmpty();
		assertThat(check("never-issued")).isEmpty();
	}

	@Test
	void aSessionIdleForEightHoursIsRefused() {
		String used = create().value();
		String idle = create().value();
		// Rotation would replace a value this old, so hold it back.
		postponeRotation();

		after(Duration.ofHours(8).minusSeconds(1));
		assertThat(check(used)).isPresent();
		after(Duration.ofHours(8));
		assertThat(check(idle)).isEmpty();
	}

	@Test
	void activityIsRecordedAtMostEveryFiveMinutes() {
		CreatedSession session = create();

		after(Duration.ofMinutes(5).minusSeconds(1));
		check(session.value());
		assertThat(time("last_used_at", session)).isEqualTo(START);

		after(Duration.ofMinutes(5));
		check(session.value());
		assertThat(time("last_used_at", session)).isEqualTo(START.plus(Duration.ofMinutes(5)));
	}

	@Test
	void activityNeverExtendsASessionPastTwelveHours() {
		CreatedSession session = create();
		after(Duration.ofHours(3));
		check(session.value());
		after(Duration.ofHours(7));
		String value = check(session.value()).orElseThrow().newValue();

		after(Duration.ofHours(12).minusSeconds(1));
		String last = check(value).map(ActiveSession::newValue).orElse(value);
		assertThat(time("absolute_expires_at", session)).isEqualTo(START.plus(Duration.ofHours(12)));
		after(Duration.ofHours(12));
		assertThat(check(last)).isEmpty();
	}

	@Test
	void aValueFourHoursOldIsReplaced() {
		CreatedSession session = create();

		after(Duration.ofHours(4).minusSeconds(1));
		assertThat(check(session.value()).orElseThrow().newValue()).isNull();

		after(Duration.ofHours(4));
		ActiveSession rotated = check(session.value()).orElseThrow();

		assertThat(rotated.newValue()).isNotNull().isNotEqualTo(session.value());
		assertThat(rotated.toString()).doesNotContain(rotated.newValue());
		assertThat(check(session.value())).isEmpty();
		assertThat(check(rotated.newValue()))
				.contains(new ActiveSession(session.sessionId(), this.workerId, "Line Technician", Set.of(), null));
		assertThat(time("absolute_expires_at", session)).isEqualTo(START.plus(Duration.ofHours(12)));
		assertThat(actions()).containsExactly("SESSION_CREATE", "SESSION_ROTATE");
	}

	@Test
	void aMarkedSessionIsReplacedOnce() {
		CreatedSession session = create();
		this.jdbc.sql("UPDATE application_sessions SET rotation_required = TRUE WHERE application_session_id = :id")
				.param("id", session.sessionId()).update();

		String replacement = check(session.value()).orElseThrow().newValue();

		assertThat(replacement).isNotNull();
		assertThat(check(session.value())).isEmpty();
		assertThat(check(replacement).orElseThrow().newValue()).isNull();
	}

	@Test
	void aRequestWaitingOnARotationIsRefused() throws Exception {
		String value = create().value();
		after(Duration.ofHours(4));

		List<Optional<ActiveSession>> results = whileUncommitted(() -> check(value), () -> check(value));

		assertThat(results.get(0)).isPresent();
		assertThat(results.get(1)).isEmpty();
	}

	@Test
	void aRevokedSessionIsRefused() {
		CreatedSession session = create();

		this.sessions.revoke(session.sessionId(), "LOOPBACK");
		this.sessions.revoke(session.sessionId(), "LOOPBACK");

		assertThat(check(session.value())).isEmpty();
		assertThat(actions()).containsExactly("SESSION_CREATE", "SESSION_REVOKE");
		assertThat(events()).allSatisfy(event -> assertThat(event).containsEntry("source_network_class", "LOOPBACK"));
	}

	@Test
	void anInactiveWorkerHasNoSession() {
		String value = create().value();
		this.jdbc.sql("UPDATE workers SET is_active = FALSE WHERE worker_id = :id").param("id", this.workerId).update();

		assertThat(check(value)).isEmpty();
		assertThatThrownBy(() -> create()).isInstanceOf(DomainValidationException.class);
	}

	@Test
	void aSixthSessionRevokesTheOldest() {
		List<CreatedSession> created = createFiveASecondApart();
		CreatedSession sixth = create();

		assertThat(check(created.get(0).value())).isEmpty();
		assertThat(created.subList(1, 5)).allSatisfy(session -> assertThat(check(session.value())).isPresent());
		assertThat(check(sixth.value())).isPresent();
		assertThat(events()).filteredOn(event -> "SESSION_REVOKE".equals(event.get("action"))).singleElement()
				.satisfies(
						event -> assertThat(event).containsEntry("target_id", Long.toString(created.get(0).sessionId()))
								.containsEntry("reason", "session limit"));
	}

	@Test
	void concurrentCreationKeepsFiveLiveSessions() throws Exception {
		createFiveASecondApart();

		whileUncommitted(this::create, this::create);

		assertThat(this.jdbc
				.sql("SELECT count(*) FROM application_sessions WHERE worker_id = :worker AND revoked_at IS NULL")
				.param("worker", this.workerId).query(Long.class).single()).isEqualTo(5);
	}

	@Test
	void auditRowsHoldNeitherValuesNorHashes() {
		CreatedSession session = create();
		List<String> secrets = new ArrayList<>(List.of(session.value()));
		secrets.addAll(hashes(session));
		after(Duration.ofHours(4));
		secrets.add(check(session.value()).orElseThrow().newValue());
		secrets.addAll(hashes(session));
		after(Duration.ofHours(5));
		this.sessions.revoke(session.sessionId(), null);

		assertThat(actions()).containsExactly("SESSION_CREATE", "SESSION_ROTATE", "SESSION_REVOKE");
		String rows = this.jdbc.sql("SELECT string_agg(a::text, ' ') FROM audit_events a WHERE actor_worker_id = :id")
				.param("id", this.workerId).query(String.class).single();
		assertThat(rows).doesNotContain(secrets);
	}

	@Test
	void aChangeWhoseAuditRowCannotBeStoredChangesNothing() {
		CreatedSession session = create();
		after(Duration.ofHours(4));
		List<String> before = hashes(session);
		// Lower case is not an accepted network class.
		assertThatThrownBy(() -> this.sessions.create(this.workerId, "bad")).isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> this.sessions.check(session.value(), "bad")).isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> this.sessions.revoke(session.sessionId(), "bad")).isInstanceOf(RuntimeException.class);

		assertThat(hashes(session)).isEqualTo(before);
		assertThat(this.jdbc
				.sql("SELECT count(*) FROM application_sessions WHERE worker_id = :worker AND revoked_at IS NULL")
				.param("worker", this.workerId).query(Long.class).single()).isEqualTo(1);
		assertThat(actions()).containsExactly("SESSION_CREATE");
	}

	@Test
	void aRunWithoutAWebServerHasNoSessionService() {
		new ApplicationContextRunner().withUserConfiguration(SessionService.class)
				.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SessionService.class));
	}

	private CreatedSession create() {
		return this.sessions.create(this.workerId, "LOOPBACK");
	}

	private Optional<ActiveSession> check(String value) {
		return this.sessions.check(value, "LOOPBACK");
	}

	private List<CreatedSession> createFiveASecondApart() {
		List<CreatedSession> created = new ArrayList<>();
		for (int second = 0; second < 5; second++) {
			after(Duration.ofSeconds(second));
			created.add(create());
		}
		after(Duration.ofSeconds(5));
		return created;
	}

	private void after(Duration sinceStart) {
		this.clock.now = START.plus(sinceStart);
	}

	private void postponeRotation() {
		this.jdbc.sql("UPDATE application_sessions SET issued_at = :at WHERE worker_id = :worker")
				.param("at", START.plus(Duration.ofHours(8)).atOffset(ZoneOffset.UTC)).param("worker", this.workerId)
				.update();
	}

	private Instant time(String column, CreatedSession session) {
		return this.jdbc.sql("SELECT " + column + " FROM application_sessions WHERE application_session_id = :id")
				.param("id", session.sessionId()).query((row, ignored) -> row.getTimestamp(1).toInstant()).single();
	}

	private List<String> hashes(CreatedSession session) {
		Map<String, Object> row = this.jdbc
				.sql("SELECT session_hash, csrf_hash FROM application_sessions WHERE application_session_id = :id")
				.param("id", session.sessionId()).query().singleRow();
		return List.of((String) row.get("session_hash"), (String) row.get("csrf_hash"));
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, target_id, reason, source_network_class
				FROM audit_events WHERE actor_worker_id = :worker ORDER BY occurred_at, action
				""").param("worker", this.workerId).query().listOfRows();
	}

	private List<Object> actions() {
		return events().stream().map(event -> event.get("action")).toList();
	}

	private SessionService serviceWithKey(String key) {
		return new SessionService(this.repository, this.workers, this.auditLog, this.clock,
				new AuthenticationProperties(null, new AuthenticationProperties.Session(key, null)));
	}

	private <T> T inTransaction(Supplier<T> work) {
		return new TransactionTemplate(this.transactions).execute(status -> work.get());
	}

	// Starts the second call while the first one's transaction is still open.
	private <T> List<T> whileUncommitted(Supplier<T> first, Supplier<T> second) throws Exception {
		CountDownLatch done = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<T> holder = executor.submit(() -> inTransaction(() -> {
				T result = first.get();
				done.countDown();
				await(commit);
				return result;
			}));
			await(done);
			Future<T> waiter = executor.submit(second::get);
			awaitLockWait(waiter);
			commit.countDown();
			return List.of(holder.get(10, TimeUnit.SECONDS), waiter.get(10, TimeUnit.SECONDS));
		} finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitLockWait(Future<?> blocked) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(blocked.isDone()).as("the second call finished without waiting").isFalse();
			assertThat(Instant.now()).as("the second call never waited on a lock").isBefore(deadline);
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

	private static String key(int fill) {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, (byte) fill);
		return Base64.getEncoder().encodeToString(bytes);
	}

	private static final class MutableClock extends Clock {

		private volatile Instant now = START;

		@Override
		public Instant instant() {
			return this.now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestTime {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock();
		}
	}
}
