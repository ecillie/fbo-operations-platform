package com.ecillie.fbomanager.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ecillie.fbomanager.audit.internal.JdbcAuditLog;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.web.internal.RequestCorrelationFilter;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class AuditLogIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");
	private static final ActorContext ACTOR = new ActorContext("server-subject", Set.of());
	private static final Instant OCCURRED_AT = Instant.parse("2026-01-02T03:04:05Z");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_audit_test").withPassword("audit-test-password");

	@Autowired
	private AuditLog auditLog;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private PersistenceExceptionMapper failures;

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
	void anEventAndItsBusinessChangeCommitTogether() {
		String id = UUID.randomUUID().toString();

		inTransaction(status -> {
			insertCustomer(id);
			this.auditLog.record(ACTOR, event(id));
		});

		assertThat(customers(id)).isOne();
		assertThat(events(id)).hasSize(1);
	}

	@Test
	void anEventAndItsBusinessChangeRollBackTogether() {
		String id = UUID.randomUUID().toString();

		inTransaction(status -> {
			insertCustomer(id);
			this.auditLog.record(ACTOR, event(id));
			assertThat(events(id)).hasSize(1);
			status.setRollbackOnly();
		});

		assertThat(customers(id)).isZero();
		assertThat(events(id)).isEmpty();
	}

	@Test
	void anEventThatCannotBeStoredDiscardsTheBusinessChange() {
		String id = UUID.randomUUID().toString();
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext unstorable = new ActorContext(" padded ", Set.of());

		assertThatThrownBy(() -> inTransaction(status -> {
			insertCustomer(id);
			this.auditLog.record(unstorable, event(id));
		})).isInstanceOfSatisfying(PersistenceFailure.class,
				failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.CHECK_VIOLATION));

		assertThat(customers(id)).isZero();
		assertThat(events(id)).isEmpty();
	}

	@Test
	void anEventWithoutASurroundingTransactionIsRefused() {
		String id = UUID.randomUUID().toString();

		assertThatThrownBy(() -> this.auditLog.record(ACTOR, event(id)))
				.isInstanceOf(IllegalTransactionStateException.class);

		assertThat(events(id)).isEmpty();
	}

	@Test
	void anEventWrittenDuringARequestCarriesItsRequestIdAndTheServerSubject() throws ServletException, IOException {
		String id = UUID.randomUUID().toString();
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/settings");
		request.addHeader("X-Request-Id", "request-" + id);
		AuditEvent namesAnotherActor = new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.SUCCESS,
				OCCURRED_AT, 42L, "https://issuer.example", "someone-else", "CUSTOMER", id, null, List.of(), Map.of(),
				Map.of(), "someone-else asked", null);

		new RequestCorrelationFilter().doFilter(request, new MockHttpServletResponse(), (servletRequest,
				servletResponse) -> inTransaction(status -> this.auditLog.record(ACTOR, namesAnotherActor)));

		assertThat(events(id)).singleElement().satisfies(row -> assertThat(row)
				.containsEntry("request_id", "request-" + id).containsEntry("actor_subject", "server-subject"));
	}

	@Test
	void storesEveryEventValueAndLeavesTheRequestIdNullOutsideARequest() {
		String id = UUID.randomUUID().toString();
		Map<String, String> before = new LinkedHashMap<>();
		before.put("name", null);
		AuditEvent full = new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.FAILURE, OCCURRED_AT, 7L,
				"https://issuer.example", "subject-hash", "CUSTOMER", id, "INTERNAL", List.of("name", "timezone"),
				before, Map.of("name", "Field, \"One\""), "correction", "NOT_ALLOWED");

		inTransaction(status -> this.auditLog.record(ACTOR, full));

		assertThat(events(id)).singleElement()
				.satisfies(row -> assertThat(row).containsEntry("occurred_at", Timestamp.from(OCCURRED_AT))
						.containsEntry("category", "CONFIGURATION").containsEntry("action", "CONFIGURATION_CHANGE")
						.containsEntry("outcome", "failure").containsEntry("request_id", null)
						.containsEntry("actor_subject", "server-subject").containsEntry("actor_worker_id", 7L)
						.containsEntry("provider_issuer", "https://issuer.example")
						.containsEntry("provider_subject_hash", "subject-hash").containsEntry("target_type", "CUSTOMER")
						.containsEntry("source_network_class", "INTERNAL").containsEntry("changed", "name,timezone")
						.containsEntry("before_text", "{\"name\": null}")
						.containsEntry("after_text", "{\"name\": \"Field, \\\"One\\\"\"}")
						.containsEntry("reason", "correction").containsEntry("error_code", "NOT_ALLOWED"));
	}

	@Test
	void aWorkerActorIsRecordedWhateverWorkerTheEventNames() {
		String id = UUID.randomUUID().toString();
		ActorContext worker = new ActorContext("worker:9", Set.of(), 9L);
		AuditEvent namesAnother = new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.SUCCESS, OCCURRED_AT,
				42L, null, null, "CUSTOMER", id, null, List.of(), Map.of(), Map.of(), null, null);

		inTransaction(status -> this.auditLog.record(worker, namesAnother));
		this.auditLog.recordDenial(worker, denial(id));

		assertThat(events(id)).hasSize(2).allSatisfy(row -> assertThat(row).containsEntry("actor_worker_id", 9L));
	}

	@ParameterizedTest
	@EnumSource(names = {"IDENTITY_LINK", "IDENTITY_DISABLE", "ADMINISTRATOR_BOOTSTRAP"})
	void storesEachSecurityActionUnderTheSecurityCategory(AuditAction action) {
		String id = UUID.randomUUID().toString();
		AuditEvent security = new AuditEvent(action, AuditOutcome.SUCCESS, OCCURRED_AT, null, null, null, "WORKER", id,
				null, List.of(), Map.of(), Map.of(), null, null);

		inTransaction(status -> this.auditLog.record(ACTOR, security));

		assertThat(events(id)).singleElement().satisfies(
				row -> assertThat(row).containsEntry("category", "SECURITY").containsEntry("action", action.name()));
	}

	@Test
	void aDenialStaysStoredWhenTheRefusedCommandRollsBack() throws ServletException, IOException {
		String id = UUID.randomUUID().toString();
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/settings");
		request.addHeader("X-Request-Id", "request-" + id);

		new RequestCorrelationFilter().doFilter(request, new MockHttpServletResponse(),
				(servletRequest, servletResponse) -> inTransaction(status -> {
					insertCustomer(id);
					this.auditLog.recordDenial(ACTOR, denial(id));
					status.setRollbackOnly();
				}));

		assertThat(customers(id)).isZero();
		assertThat(events(id)).singleElement().satisfies(row -> assertThat(row).containsEntry("outcome", "denied")
				.containsEntry("request_id", "request-" + id).containsEntry("actor_subject", "server-subject"));
	}

	@Test
	void aDenialThatCannotBeStoredIsLoggedWithoutValuesAndLeavesTheRefusalToTheCaller(CapturedOutput output) {
		String id = UUID.randomUUID().toString();
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext unstorable = new ActorContext(" padded ", Set.of());

		this.auditLog.recordDenial(unstorable, denial(id));

		assertThat(events(id)).isEmpty();
		assertUnstoredDenialLogged(output, "PersistenceFailure");
		assertThat(output.getAll()).doesNotContain("INSERT INTO", "padded", id);
	}

	@Test
	void aDenialWriteThatStallsIsAbandonedAfterTheTimeout(CapturedOutput output) throws SQLException {
		String id = UUID.randomUUID().toString();

		try (Connection blocker = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()); Statement statement = blocker.createStatement()) {
			blocker.setAutoCommit(false);
			statement.execute("LOCK TABLE audit_events IN EXCLUSIVE MODE");

			assertTimeoutPreemptively(Duration.ofSeconds(10), () -> this.auditLog.recordDenial(ACTOR, denial(id)));

			blocker.rollback();
		}

		assertThat(events(id)).isEmpty();
		assertUnstoredDenialLogged(output, "TimeoutException");
		assertThat(output.getAll()).doesNotContain("INSERT INTO", id);
	}

	@Test
	void aDenialForAnUnresponsiveDatabaseIsAbandonedAfterTheTimeout(CapturedOutput output) throws IOException {
		String id = UUID.randomUUID().toString();

		// Accepts the TCP connection through its backlog and never answers.
		try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
			DataSourceProperties unresponsive = new DataSourceProperties();
			unresponsive.setUrl("jdbc:postgresql://localhost:" + silent.getLocalPort() + "/fbo_manager_test");
			unresponsive.setUsername(POSTGRES.getUsername());
			unresponsive.setPassword(POSTGRES.getPassword());

			try (JdbcAuditLog unreachable = new JdbcAuditLog(this.jdbc, this.failures, unresponsive)) {
				assertTimeoutPreemptively(Duration.ofSeconds(10), () -> unreachable.recordDenial(ACTOR, denial(id)));
			}
		}

		assertThat(output.getAll()).contains("A denial audit event was not confirmed as stored")
				.doesNotContain("INSERT INTO", id);
	}

	@Test
	void denialsFromCommandsHoldingEveryApplicationConnectionAreAllStored(CapturedOutput output) throws Exception {
		String id = UUID.randomUUID().toString();
		int callers = this.dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
		CyclicBarrier everyConnectionHeld = new CyclicBarrier(callers);
		IllegalStateException refusal = new IllegalStateException("refused");
		// Customer names are unique, so each caller inserts its own under the id.
		Runnable refusedCommand = () -> inTransaction(status -> {
			insertCustomer(id + " " + UUID.randomUUID());
			await(everyConnectionHeld);
			this.auditLog.recordDenial(ACTOR, denial(id));
			throw refusal;
		});

		ExecutorService executor = Executors.newFixedThreadPool(callers);
		try {
			List<? extends Future<?>> commands = IntStream.range(0, callers)
					.mapToObj(caller -> executor.submit(refusedCommand)).toList();
			for (Future<?> command : commands) {
				assertThatThrownBy(() -> command.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
						.hasCause(refusal);
			}
		} finally {
			executor.shutdownNow();
		}

		assertThat(customers(id)).isZero();
		assertThat(output.getAll()).doesNotContain("INSERT INTO", id);
		assertThat(events(id)).hasSize(callers);
	}

	private static void assertUnstoredDenialLogged(CapturedOutput output, String exceptionType) {
		assertThat(output.getAll().lines())
				.anySatisfy(line -> assertThat(line).contains("A denial audit event was not confirmed as stored\"",
						"\"exceptionType\":\"" + exceptionType + "\""));
	}

	private static void await(CyclicBarrier barrier) {
		try {
			barrier.await(10, TimeUnit.SECONDS);
		} catch (Exception failure) {
			throw new AssertionError(failure);
		}
	}

	private void inTransaction(Consumer<TransactionStatus> work) {
		new TransactionTemplate(this.transactionManager).executeWithoutResult(work);
	}

	private void insertCustomer(String name) {
		this.jdbc.sql("INSERT INTO customers (name) VALUES (:name)").param("name", name).update();
	}

	private long customers(String name) {
		return this.jdbc.sql("SELECT count(*) FROM customers WHERE starts_with(name, :name)").param("name", name)
				.query(Long.class).single();
	}

	private List<Map<String, Object>> events(String targetId) {
		return this.jdbc.sql("""
				SELECT *, array_to_string(changed_fields, ',') AS changed, before_values::text AS before_text,
				    after_values::text AS after_text
				FROM audit_events WHERE target_id = :targetId
				""").param("targetId", targetId).query().listOfRows();
	}

	private static AuditEvent event(String targetId) {
		return event(targetId, AuditOutcome.SUCCESS);
	}

	private static AuditEvent denial(String targetId) {
		return event(targetId, AuditOutcome.DENIED);
	}

	private static AuditEvent event(String targetId, AuditOutcome outcome) {
		return new AuditEvent(AuditAction.CONFIGURATION_CHANGE, outcome, OCCURRED_AT, null, null, null, "CUSTOMER",
				targetId, null, List.of(), Map.of(), Map.of(), null, null);
	}
}
