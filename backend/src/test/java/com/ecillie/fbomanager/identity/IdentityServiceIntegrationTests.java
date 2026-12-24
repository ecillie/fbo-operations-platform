package com.ecillie.fbomanager.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.identity.IdentityModels.ResolvedIdentity;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.time.Duration;
import java.time.Instant;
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
class IdentityServiceIntegrationTests {

	private static final String ISSUER = "https://issuer.example.test/realms/fbo";

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_identity_test")
			.withPassword("identity-test-password");

	@Autowired
	private IdentityService identities;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	// Audit events cannot be deleted, so each test finds its own by actor.
	private final String admin = "admin-" + UUID.randomUUID();
	private final String subject = "Subject-" + UUID.randomUUID();
	private final String email = UUID.randomUUID() + "@example.test";
	private long workerId;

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
	void createWorker() {
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Line Technician') ON CONFLICT DO NOTHING").update();
		this.workerId = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name, email)
				VALUES ('Line Technician', 'Synthetic', 'Worker', :email) RETURNING worker_id
				""").param("email", this.email).query(Long.class).single();
	}

	@Test
	void onlyTheExactIssuerAndSubjectResolve() {
		link();

		assertThat(this.identities.resolve(ISSUER, this.subject))
				.contains(new ResolvedIdentity(this.workerId, "Line Technician"));
		assertThat(this.identities.resolve(ISSUER, this.subject.toLowerCase(Locale.ROOT))).isEmpty();
		assertThat(this.identities.resolve(ISSUER.replace("issuer", "Issuer"), this.subject)).isEmpty();
		assertThat(this.identities.resolve("https://other.example.test/realms/fbo", this.subject)).isEmpty();
		assertThat(this.identities.resolve(ISSUER, this.email)).isEmpty();
		assertThat(this.identities.resolve(ISSUER, this.subject + "\0")).isEmpty();
	}

	@Test
	void anInactiveWorkerResolvesNothing() {
		link();
		this.jdbc.sql("UPDATE workers SET is_active = FALSE WHERE worker_id = :id").param("id", this.workerId).update();

		assertThat(this.identities.resolve(ISSUER, this.subject)).isEmpty();
	}

	@Test
	void linkingRecordsOneAuditRow() {
		IdentityLink link = this.identities.link(ISSUER, this.subject, this.workerId, "  new hire \n", writer());

		assertThat(events(this.admin)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "IDENTITY_LINK")
						.containsEntry("outcome", "success").containsEntry("target_type", "WORKER_IDENTITY")
						.containsEntry("target_id", Long.toString(link.workerIdentityId()))
						.containsEntry("reason", "new hire"));
	}

	@Test
	void aSecondLinkForTheSameIssuerAndSubjectIsAConflict() {
		link();

		assertThatThrownBy(() -> link()).isInstanceOf(DomainConflictException.class);
		assertThat(events(this.admin)).hasSize(1);
	}

	@Test
	void recordingAuthenticationSetsTheTimeOfTheLink() {
		link();

		this.identities.recordAuthentication(ISSUER, this.subject);

		assertThat(stored("last_authenticated_at IS NOT NULL")).isTrue();
	}

	@Test
	void disablingEndsTheLinkAndTheWorkersSessions() {
		long linkId = link().workerIdentityId();
		long first = session(false);
		long second = session(false);
		session(true);

		this.identities.disable(linkId, "left the company", writer());

		assertThat(this.identities.resolve(ISSUER, this.subject)).isEmpty();
		assertThat(liveSessions()).isZero();
		assertThat(events(this.admin)).filteredOn(event -> "IDENTITY_DISABLE".equals(event.get("action")))
				.singleElement().satisfies(event -> assertThat(event).containsEntry("reason", "left the company"));
		assertThat(events(this.admin)).filteredOn(event -> "SESSION_REVOKE".equals(event.get("action")))
				.extracting(event -> event.get("target_id"))
				.containsExactlyInAnyOrder(Long.toString(first), Long.toString(second));
		assertThatThrownBy(() -> this.identities.disable(linkId, "again", writer()))
				.isInstanceOf(DomainConflictException.class);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "  \t\n"})
	void aMissingReasonChangesNothing(String reason) {
		assertThatThrownBy(() -> this.identities.link(ISSUER, this.subject, this.workerId, reason, writer()))
				.isInstanceOf(DomainValidationException.class);
		assertThat(this.identities.resolve(ISSUER, this.subject)).isEmpty();

		long linkId = link().workerIdentityId();
		assertThatThrownBy(() -> this.identities.disable(linkId, reason, writer()))
				.isInstanceOf(DomainValidationException.class);
		assertThat(this.identities.resolve(ISSUER, this.subject)).isPresent();
	}

	@Test
	void anActorWithoutTheWriteCapabilityIsRecordedAsDenied() {
		long linkId = link().workerIdentityId();
		String unprivileged = "unprivileged-" + this.admin;
		ActorContext actor = new ActorContext(unprivileged,
				Set.of(Capability.ADMINISTRATION_WRITE, Capability.WORKFORCE_WRITE));

		assertThatThrownBy(() -> this.identities.link(ISSUER, "other-" + this.subject, this.workerId, "x", actor))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> this.identities.disable(linkId, "x", actor))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(this.identities.resolve(ISSUER, "other-" + this.subject)).isEmpty();
		assertThat(this.identities.resolve(ISSUER, this.subject)).isPresent();
		assertThat(events(unprivileged)).extracting(event -> event.get("action"), event -> event.get("outcome"))
				.containsExactlyInAnyOrder(tuple("IDENTITY_LINK", "denied"), tuple("IDENTITY_DISABLE", "denied"));
	}

	@Test
	void aChangeWhoseAuditRowCannotBeStoredChangesNothing() {
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext padded = new ActorContext(" " + this.admin + " ", Set.of(Capability.SECURITY_WRITE));
		assertThatThrownBy(() -> this.identities.link(ISSUER, this.subject, this.workerId, "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThat(this.identities.resolve(ISSUER, this.subject)).isEmpty();

		long linkId = link().workerIdentityId();
		session(false);
		assertThatThrownBy(() -> this.identities.disable(linkId, "x", padded))
				.isInstanceOf(DomainValidationException.class);

		assertThat(this.identities.resolve(ISSUER, this.subject)).isPresent();
		assertThat(liveSessions()).isEqualTo(1);
	}

	@Test
	void disablingWaitsForASignInAndRevokesItsSession() throws Exception {
		long linkId = link().workerIdentityId();
		CountDownLatch resolved = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> signIn = executor
					.submit(() -> new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
						this.identities.resolve(ISSUER, this.subject);
						session(false);
						resolved.countDown();
						await(commit);
					}));
			await(resolved);
			Future<?> disable = executor.submit(() -> this.identities.disable(linkId, "x", writer()));
			awaitBlockedSession(disable);
			commit.countDown();
			signIn.get(10, TimeUnit.SECONDS);
			disable.get(10, TimeUnit.SECONDS);
		} finally {
			commit.countDown();
			executor.shutdownNow();
		}

		assertThat(liveSessions()).isZero();
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitBlockedSession(Future<?> blocked) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(blocked.isDone()).as("disable finished without waiting").isFalse();
			assertThat(Instant.now()).as("disable never waited on a lock").isBefore(deadline);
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

	private IdentityLink link() {
		return this.identities.link(ISSUER, this.subject, this.workerId, "setup", writer());
	}

	private ActorContext writer() {
		return new ActorContext(this.admin, Set.of(Capability.SECURITY_WRITE));
	}

	private long session(boolean revoked) {
		return this.jdbc.sql("""
				INSERT INTO application_sessions (worker_id, session_hash, csrf_hash, absolute_expires_at, revoked_at)
				VALUES (:worker, :hash, 'synthetic-csrf-hash', CURRENT_TIMESTAMP + INTERVAL '12 hours',
				    CASE WHEN :revoked THEN CURRENT_TIMESTAMP END)
				RETURNING application_session_id
				""").param("worker", this.workerId).param("hash", UUID.randomUUID().toString())
				.param("revoked", revoked).query(Long.class).single();
	}

	private long liveSessions() {
		return this.jdbc
				.sql("SELECT count(*) FROM application_sessions WHERE worker_id = :worker AND revoked_at IS NULL")
				.param("worker", this.workerId).query(Long.class).single();
	}

	private boolean stored(String predicate) {
		return this.jdbc.sql("SELECT " + predicate + " FROM worker_identities WHERE worker_id = :worker")
				.param("worker", this.workerId).query(Boolean.class).single();
	}

	private List<Map<String, Object>> events(String actorSubject) {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, reason
				FROM audit_events WHERE actor_subject = :subject
				""").param("subject", actorSubject).query().listOfRows();
	}
}
