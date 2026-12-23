package com.ecillie.fbomanager.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.web.internal.RequestCorrelationFilter;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

	private void inTransaction(Consumer<TransactionStatus> work) {
		new TransactionTemplate(this.transactionManager).executeWithoutResult(work);
	}

	private void insertCustomer(String name) {
		this.jdbc.sql("INSERT INTO customers (name) VALUES (:name)").param("name", name).update();
	}

	private long customers(String name) {
		return this.jdbc.sql("SELECT count(*) FROM customers WHERE name = :name").param("name", name).query(Long.class)
				.single();
	}

	private List<Map<String, Object>> events(String targetId) {
		return this.jdbc.sql("""
				SELECT *, array_to_string(changed_fields, ',') AS changed, before_values::text AS before_text,
				    after_values::text AS after_text
				FROM audit_events WHERE target_id = :targetId
				""").param("targetId", targetId).query().listOfRows();
	}

	private static AuditEvent event(String targetId) {
		return new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.SUCCESS, OCCURRED_AT, null, null, null,
				"CUSTOMER", targetId, null, List.of(), Map.of(), Map.of(), null, null);
	}
}
