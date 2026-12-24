package com.ecillie.fbomanager.workforce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.workforce.WorkforceModels.Role;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class WorkforceSecurityIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_security_test")
			.withPassword("security-test-password");

	@Autowired
	private WorkforceService workforce;

	@Autowired
	private JdbcClient jdbc;

	private Worker worker;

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
		this.worker = this.workforce.saveWorker(newWorker(), "setup", securityAdministrator());
	}

	@Test
	void aWorkforceWriterCannotCreateAWorker() {
		Worker created = newWorker();

		assertThatThrownBy(() -> this.workforce.saveWorker(created, "new hire", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(count("workers WHERE email = :value", created.email())).isZero();
	}

	@Test
	void aWorkforceWriterCannotCreateOrChangeARole() {
		String name = "Role " + UUID.randomUUID();

		assertThatThrownBy(() -> this.workforce.saveRole(new Role(name, "new", null), "x", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThat(count("roles WHERE name = :value", name)).isZero();

		this.workforce.saveRole(new Role(name, "original", null), "x", securityAdministrator());
		assertThatThrownBy(() -> this.workforce.saveRole(new Role(name, "changed", null), "x", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThat(description(name)).isEqualTo("original");
	}

	@Test
	void aWorkforceWriterCannotChangeARoleOrActiveState() {
		assertThatThrownBy(() -> save("ADMINISTRATOR", true, "Synthetic", "promotion", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> save("OPERATOR", false, "Synthetic", "leaver", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThat(stored()).isEqualTo("OPERATOR:true:Synthetic");

		save("OPERATOR", false, "Synthetic", "leaver", securityAdministrator());
		assertThatThrownBy(() -> save("OPERATOR", true, "Synthetic", "returner", workforceWriter()))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThat(stored()).isEqualTo("OPERATOR:false:Synthetic");
	}

	@Test
	void aWorkforceWriterEditsProfileFieldsWithoutAReason() {
		save("OPERATOR", true, "Renamed", null, workforceWriter());

		assertThat(stored()).isEqualTo("OPERATOR:true:Renamed");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "  \t\n"})
	void aMissingReasonChangesNothing(String reason) {
		Worker created = newWorker();
		String name = "Role " + UUID.randomUUID();
		ActorContext actor = securityAdministrator();

		assertThatThrownBy(() -> this.workforce.saveWorker(created, reason, actor))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> this.workforce.saveRole(new Role(name, "new", null), reason, actor))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> save("DISPATCHER", true, "Synthetic", reason, actor))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> save("OPERATOR", false, "Synthetic", reason, actor))
				.isInstanceOf(DomainValidationException.class);
		this.workforce.saveRole(new Role(name, "original", null), "x", actor);
		assertThatThrownBy(() -> this.workforce.saveRole(new Role(name, "changed", null), reason, actor))
				.isInstanceOf(DomainValidationException.class);

		assertThat(count("workers WHERE email = :value", created.email())).isZero();
		assertThat(description(name)).isEqualTo("original");
		assertThat(stored()).isEqualTo("OPERATOR:true:Synthetic");
	}

	@Test
	void eachAdministrationChangeLeavesASecurityRecord() {
		ActorContext actor = securityAdministrator("auditor-" + UUID.randomUUID());
		String name = "Role " + UUID.randomUUID();

		this.workforce.saveRole(new Role(name, null, null), "new role", actor);
		this.workforce.saveRole(new Role(name, "changed", null), "  reword  ", actor);
		Worker created = this.workforce.saveWorker(newWorker(), "new hire", actor);
		this.worker = created;
		save("DISPATCHER", true, "Synthetic", "promotion", actor);
		save("DISPATCHER", false, "Synthetic", "leaver", actor);
		save("OPERATOR", true, "Synthetic", "returner", actor);

		String id = Long.toString(created.workerId());
		String active = "{\"active\": \"true\"}";
		String inactive = "{\"active\": \"false\"}";
		String operator = "{\"roleName\": \"OPERATOR\"}";
		String dispatcher = "{\"roleName\": \"DISPATCHER\"}";
		assertThat(events(actor)).allSatisfy(
				event -> assertThat(event).containsEntry("category", "SECURITY").containsEntry("outcome", "success"))
				.extracting(event -> event.get("action"), event -> event.get("target_type"),
						event -> event.get("target_id"), event -> event.get("reason"), event -> event.get("before"),
						event -> event.get("after"))
				.containsExactly(
						tuple("ROLE_CREATE", "ROLE", name, "new role", null,
								"{\"roleName\": \"" + name + "\", \"description\": null}"),
						tuple("ROLE_CHANGE", "ROLE", name, "reword",
								"{\"roleName\": \"" + name + "\", \"description\": null}",
								"{\"roleName\": \"" + name + "\", \"description\": \"changed\"}"),
						tuple("WORKER_CREATE", "WORKER", id, "new hire", null,
								"{\"active\": \"true\", \"roleName\": \"OPERATOR\"}"),
						tuple("WORKER_ROLE_CHANGE", "WORKER", id, "promotion", operator, dispatcher),
						tuple("WORKER_DEACTIVATE", "WORKER", id, "leaver", active, inactive),
						tuple("WORKER_ROLE_CHANGE", "WORKER", id, "returner", dispatcher, operator),
						tuple("WORKER_ACTIVATE", "WORKER", id, "returner", inactive, active));
	}

	@Test
	void anOrdinaryProfileEditWritesNoSecurityRecord() {
		ActorContext actor = securityAdministrator("editor-" + UUID.randomUUID());

		save("OPERATOR", true, "Renamed", "typo", actor);

		assertThat(events(actor)).isEmpty();
	}

	@Test
	void aChangeWhoseAuditRecordCannotBeStoredDoesNotHappen() {
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext padded = securityAdministrator(" padded ");
		Worker created = newWorker();
		String name = "Role " + UUID.randomUUID();
		String unstored = "Role " + UUID.randomUUID();
		this.workforce.saveRole(new Role(name, "original", null), "x", securityAdministrator());

		assertThatThrownBy(() -> this.workforce.saveWorker(created, "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> this.workforce.saveRole(new Role(unstored, "new", null), "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> this.workforce.saveRole(new Role(name, "changed", null), "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> save("DISPATCHER", true, "Synthetic", "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThatThrownBy(() -> save("OPERATOR", false, "Synthetic", "x", padded))
				.isInstanceOf(DomainValidationException.class);
		assertThat(stored()).isEqualTo("OPERATOR:true:Synthetic");

		save("OPERATOR", false, "Synthetic", "leaver", securityAdministrator());
		assertThatThrownBy(() -> save("OPERATOR", true, "Synthetic", "x", padded))
				.isInstanceOf(DomainValidationException.class);

		assertThat(stored()).isEqualTo("OPERATOR:false:Synthetic");
		assertThat(count("workers WHERE email = :value", created.email())).isZero();
		assertThat(count("roles WHERE name = :value", unstored)).isZero();
		assertThat(description(name)).isEqualTo("original");
	}

	private List<Map<String, Object>> events(ActorContext actor) {
		return this.jdbc.sql("""
				SELECT category, action, outcome, target_type, target_id, reason,
				    before_values::text AS before, after_values::text AS after
				FROM audit_events WHERE actor_subject = :subject ORDER BY audit_event_id
				""").param("subject", actor.subject()).query().listOfRows();
	}

	private static Worker newWorker() {
		return new Worker(null, "OPERATOR", "Synthetic", "Worker", null, UUID.randomUUID() + "@example.test", true,
				null);
	}

	private Worker save(String roleName, boolean active, String firstName, String reason, ActorContext actor) {
		return this.workforce.saveWorker(new Worker(this.worker.workerId(), roleName, firstName, this.worker.lastName(),
				this.worker.phone(), this.worker.email(), active, null), reason, actor);
	}

	private static ActorContext workforceWriter() {
		return new ActorContext("workforce-writer", Set.of(Capability.WORKFORCE_WRITE));
	}

	private static ActorContext securityAdministrator() {
		return securityAdministrator("security-administrator");
	}

	private static ActorContext securityAdministrator(String subject) {
		return new ActorContext(subject, Set.of(Capability.WORKFORCE_WRITE, Capability.SECURITY_WRITE));
	}

	private String stored() {
		return this.jdbc
				.sql("SELECT role_name || ':' || is_active || ':' || first_name FROM workers WHERE worker_id = :id")
				.param("id", this.worker.workerId()).query(String.class).single();
	}

	private String description(String roleName) {
		return this.jdbc.sql("SELECT description FROM roles WHERE name = :name").param("name", roleName)
				.query(String.class).single();
	}

	private long count(String from, String value) {
		return this.jdbc.sql("SELECT count(*) FROM " + from).param("value", value).query(Long.class).single();
	}
}
