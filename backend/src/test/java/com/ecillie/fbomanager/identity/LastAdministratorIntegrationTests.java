package com.ecillie.fbomanager.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import com.ecillie.fbomanager.workforce.WorkforceService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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
class LastAdministratorIntegrationTests {

	private static final String ISSUER = "https://issuer.example.test/realms/fbo";
	private static final String ADMINISTRATOR = "ADMINISTRATOR";

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_administrator_test")
			.withPassword("administrator-test-password");

	@Autowired
	private IdentityService identities;

	@Autowired
	private WorkforceService workforce;

	@Autowired
	private WorkforceResourceAccess workers;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	enum Change {
		DEMOTE, DEACTIVATE, DISABLE
	}

	private record Administrator(Worker worker, Long linkId) {

		long id() {
			return this.worker.workerId();
		}
	}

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

	// Each test starts with no administrator that an earlier one left behind.
	@BeforeEach
	void removeAdministrators() {
		this.jdbc.sql("UPDATE workers SET is_active = FALSE WHERE role_name = 'ADMINISTRATOR'").update();
	}

	@ParameterizedTest
	@EnumSource(names = {"DEMOTE", "DEACTIVATE"})
	void theOnlyActiveAdministratorCannotBeRemoved(Change change) {
		Administrator only = unlinked();
		long session = session(only);

		assertRefused(() -> apply(change, only, system()));

		assertUnchanged(only, session);
	}

	@ParameterizedTest
	@EnumSource(names = {"DEMOTE", "DEACTIVATE"})
	void theOnlyAdministratorAbleToSignInCannotBeRemoved(Change change) {
		Administrator linked = linked();
		Administrator other = unlinked();
		long session = session(linked);

		assertRefused(() -> apply(change, linked, system()));

		assertUnchanged(linked, session);
		apply(change, other, system());
	}

	@Test
	void theLastLinkAbleToSignInCannotBeDisabled() {
		Administrator linked = linked();
		unlinked();
		long session = session(linked);

		assertRefused(() -> apply(Change.DISABLE, linked, system()));

		assertThat(enabledLinks(linked)).isOne();
		assertUnchanged(linked, session);
	}

	@Test
	void anAdministratorWithAnotherLinkMayLoseOne() {
		Administrator linked = linked();
		link(linked.worker());

		apply(Change.DISABLE, linked, system());

		assertThat(enabledLinks(linked)).isOne();
	}

	@ParameterizedTest
	@EnumSource
	void anAdministratorMayBeRemovedWhileAnotherCanSignIn(Change change) {
		Administrator first = linked();
		linked();

		apply(change, first, system());
	}

	@Test
	void beforeAnyLinkExistsAdministratorsCanBeChangedAndLinked() {
		Administrator first = unlinked();
		Administrator second = unlinked();

		apply(Change.DEMOTE, first, system());

		link(second.worker());
		assertThat(enabledLinks(second)).isOne();
	}

	// Each side locks its own target before either goes on, and each acts as the
	// other's target, which is the interleaving that could deadlock.
	@ParameterizedTest
	@CsvSource({"DEMOTE,DEMOTE", "DEMOTE,DEACTIVATE", "DEMOTE,DISABLE", "DEACTIVATE,DEACTIVATE", "DEACTIVATE,DISABLE",
			"DISABLE,DISABLE"})
	void concurrentRemovalsLeaveOneAdministratorAbleToSignIn(Change firstChange, Change secondChange) throws Exception {
		Administrator first = linked();
		Administrator second = linked();
		CyclicBarrier targetsLocked = new CyclicBarrier(2);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		List<Throwable> refusals = new ArrayList<>();
		try {
			List<Future<?>> attempts = List.of(
					executor.submit(() -> attempt(firstChange, first, actingAs(second), targetsLocked)),
					executor.submit(() -> attempt(secondChange, second, actingAs(first), targetsLocked)));
			for (Future<?> attempt : attempts) {
				try {
					attempt.get(20, TimeUnit.SECONDS);
				} catch (ExecutionException failure) {
					refusals.add(failure.getCause());
				}
			}
		} finally {
			executor.shutdownNow();
		}

		assertThat(refusals).singleElement().satisfies(LastAdministratorIntegrationTests::isLastAdministrator);
		assertThat(this.jdbc.sql("""
				SELECT count(DISTINCT w.worker_id) FROM workers w JOIN worker_identities i USING (worker_id)
				WHERE w.role_name = 'ADMINISTRATOR' AND w.is_active AND i.disabled_at IS NULL
				""").query(Long.class).single()).isOne();
	}

	private void attempt(Change change, Administrator target, ActorContext actor, CyclicBarrier targetsLocked) {
		new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
			this.workers.lockWorkerIfPresent(target.id());
			try {
				targetsLocked.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
				throw new IllegalStateException(failure);
			}
			apply(change, target, actor);
		});
	}

	private void apply(Change change, Administrator target, ActorContext actor) {
		Worker worker = target.worker();
		if (change == Change.DISABLE) {
			this.identities.disable(target.linkId(), "leaver", actor);
			return;
		}
		this.workforce.saveWorker(
				new Worker(worker.workerId(), change == Change.DEMOTE ? "OPERATOR" : ADMINISTRATOR, worker.firstName(),
						worker.lastName(), worker.phone(), worker.email(), change != Change.DEACTIVATE, null),
				"leaver", actor);
	}

	private Administrator unlinked() {
		return new Administrator(this.workforce.saveWorker(new Worker(null, ADMINISTRATOR, "Synthetic", "Administrator",
				null, UUID.randomUUID() + "@example.test", true, null), "setup", system()), null);
	}

	private Administrator linked() {
		Worker worker = unlinked().worker();
		return new Administrator(worker, link(worker));
	}

	private long link(Worker worker) {
		return this.identities.link(ISSUER, "Subject-" + UUID.randomUUID(), worker.workerId(), "setup", system())
				.workerIdentityId();
	}

	private long session(Administrator administrator) {
		return this.jdbc.sql("""
				INSERT INTO application_sessions (worker_id, session_hash, csrf_hash, absolute_expires_at)
				VALUES (:worker, :hash, 'synthetic-csrf-hash', CURRENT_TIMESTAMP + INTERVAL '12 hours')
				RETURNING application_session_id
				""").param("worker", administrator.id()).param("hash", UUID.randomUUID().toString()).query(Long.class)
				.single();
	}

	private long enabledLinks(Administrator administrator) {
		return this.jdbc.sql("SELECT count(*) FROM worker_identities WHERE worker_id = :id AND disabled_at IS NULL")
				.param("id", administrator.id()).query(Long.class).single();
	}

	private void assertUnchanged(Administrator administrator, long session) {
		assertThat(this.jdbc.sql("SELECT role_name || ':' || is_active FROM workers WHERE worker_id = :id")
				.param("id", administrator.id()).query(String.class).single()).isEqualTo("ADMINISTRATOR:true");
		assertThat(this.jdbc.sql("""
				SELECT revoked_at IS NULL AND NOT rotation_required FROM application_sessions
				WHERE application_session_id = :id
				""").param("id", session).query(Boolean.class).single()).isTrue();
	}

	private static void assertRefused(Runnable change) {
		assertThatThrownBy(change::run).satisfies(LastAdministratorIntegrationTests::isLastAdministrator);
	}

	private static void isLastAdministrator(Throwable refusal) {
		assertThat(refusal).isInstanceOfSatisfying(DomainConflictException.class,
				conflict -> assertThat(conflict.code()).isEqualTo("LAST_ADMINISTRATOR"));
	}

	private static ActorContext system() {
		return new ActorContext("system:test", Set.of(Capability.WORKFORCE_WRITE, Capability.SECURITY_WRITE));
	}

	private static ActorContext actingAs(Administrator administrator) {
		return new ActorContext("administrator-" + administrator.id(),
				Set.of(Capability.WORKFORCE_WRITE, Capability.SECURITY_WRITE), administrator.id());
	}
}
