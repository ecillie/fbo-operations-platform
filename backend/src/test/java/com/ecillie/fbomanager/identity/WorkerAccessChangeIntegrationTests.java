package com.ecillie.fbomanager.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SessionService.ActiveSession;
import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
class WorkerAccessChangeIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_access_test").withPassword("access-test-password");

	@Autowired
	private WorkforceService workforce;

	@Autowired
	private SessionService sessions;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	// Audit events cannot be deleted, so each test finds its own by actor.
	private final String admin = "admin-" + UUID.randomUUID();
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
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Line Technician'), ('Fueler') ON CONFLICT DO NOTHING")
				.update();
		this.worker = this.workforce.saveWorker(new Worker(null, "Line Technician", "Synthetic", "Worker", null,
				UUID.randomUUID() + "@example.test", true, null), "setup", writer());
	}

	@Test
	void deactivationRevokesTheSessionsForGood() {
		CreatedSession first = session();
		CreatedSession second = session();

		save("Line Technician", false, writer());

		assertThat(revocations()).extracting(event -> event.get("target_id"))
				.containsExactlyInAnyOrder(Long.toString(first.sessionId()), Long.toString(second.sessionId()));

		save("Line Technician", true, writer());

		assertThat(check(first)).isNull();
		assertThat(check(second)).isNull();
		assertThat(revocations()).hasSize(2);
	}

	@Test
	void aRoleChangeRotatesTheNextSessionCheck() {
		CreatedSession created = session();

		save("Fueler", true, writer());
		ActiveSession checked = check(created);

		assertThat(checked.roleName()).isEqualTo("Fueler");
		assertThat(checked.newValue()).isNotNull().isNotEqualTo(created.value());
		assertThat(check(created)).isNull();
		assertThat(this.sessions.check(checked.newValue(), null)).get().extracting(ActiveSession::newValue).isNull();
		assertThat(revocations()).isEmpty();
	}

	@Test
	void savingTheSameRoleAndStateTouchesNothing() {
		CreatedSession created = session();

		save("Line Technician", true, writer());

		assertThat(rotationRequired()).isFalse();
		assertThat(check(created).newValue()).isNull();
		assertThat(revocations()).isEmpty();
	}

	@Test
	void aRolledBackSaveChangesNeitherWorkerNorSessions() {
		CreatedSession created = session();
		TransactionTemplate transaction = new TransactionTemplate(this.transactions);

		for (boolean active : new boolean[]{false, true}) {
			transaction.executeWithoutResult(status -> {
				save("Fueler", active, writer());
				status.setRollbackOnly();
			});
		}

		assertUnchanged(created);
	}

	@Test
	void aRevocationThatCannotBeStoredChangesNothing() {
		CreatedSession created = session();
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext padded = new ActorContext(" " + this.admin + " ",
				Set.of(Capability.WORKFORCE_WRITE, Capability.SECURITY_WRITE));

		assertThatThrownBy(() -> save("Line Technician", false, padded)).isInstanceOf(DomainValidationException.class);

		assertUnchanged(created);
	}

	@Test
	void aRotationMarkThatCannotBeStoredChangesNothing() {
		CreatedSession created = session();
		this.jdbc.sql("""
				CREATE FUNCTION refuse_mark() RETURNS trigger LANGUAGE plpgsql
				AS $$ BEGIN RAISE EXCEPTION 'synthetic failure'; END $$
				""").update();
		this.jdbc.sql("""
				CREATE TRIGGER refuse_mark BEFORE UPDATE OF rotation_required ON application_sessions
				FOR EACH ROW EXECUTE FUNCTION refuse_mark()
				""").update();
		try {
			assertThatThrownBy(() -> save("Fueler", true, writer())).isInstanceOf(RuntimeException.class);
		} finally {
			this.jdbc.sql("DROP FUNCTION refuse_mark() CASCADE").update();
		}

		assertUnchanged(created);
	}

	private void assertUnchanged(CreatedSession created) {
		assertThat(this.jdbc.sql("SELECT role_name || ':' || is_active FROM workers WHERE worker_id = :id")
				.param("id", this.worker.workerId()).query(String.class).single()).isEqualTo("Line Technician:true");
		assertThat(rotationRequired()).isFalse();
		assertThat(check(created).newValue()).isNull();
		assertThat(revocations()).isEmpty();
	}

	private Worker save(String roleName, boolean active, ActorContext actor) {
		return this.workforce.saveWorker(new Worker(this.worker.workerId(), roleName, this.worker.firstName(),
				this.worker.lastName(), this.worker.phone(), this.worker.email(), active, null), "access change",
				actor);
	}

	private CreatedSession session() {
		return this.sessions.create(this.worker.workerId(), null);
	}

	private ActiveSession check(CreatedSession created) {
		return this.sessions.check(created.value(), null).orElse(null);
	}

	private ActorContext writer() {
		return new ActorContext(this.admin, Set.of(Capability.WORKFORCE_WRITE, Capability.SECURITY_WRITE));
	}

	private boolean rotationRequired() {
		return this.jdbc.sql("SELECT bool_or(rotation_required) FROM application_sessions WHERE worker_id = :id")
				.param("id", this.worker.workerId()).query(Boolean.class).single();
	}

	private List<Map<String, Object>> revocations() {
		return this.jdbc.sql("""
				SELECT target_id FROM audit_events
				WHERE action = 'SESSION_REVOKE' AND actor_subject = :subject
				""").param("subject", this.admin).query().listOfRows();
	}
}
