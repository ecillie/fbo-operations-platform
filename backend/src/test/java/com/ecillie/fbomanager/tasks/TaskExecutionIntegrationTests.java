package com.ecillie.fbomanager.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.tasks.TaskModels.TaskStatus;
import com.ecillie.fbomanager.tasks.TaskService.CompleteTask;
import com.ecillie.fbomanager.tasks.TaskService.CreateTask;
import com.ecillie.fbomanager.tasks.TaskService.DispatchTask;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
class TaskExecutionIntegrationTests {

	private static final Instant STARTED = Instant.parse("2026-08-13T18:00:00Z");
	private static final Instant COMPLETED = STARTED.plusSeconds(600);

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_tasks_test").withPassword("tasks-test-password");

	@Autowired
	private TaskService tasks;

	@Autowired
	private ServiceRequestService serviceRequests;

	@Autowired
	private JdbcClient jdbc;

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

	// An aircraft can have only one active visit.
	@BeforeEach
	void removeAircraft() {
		this.jdbc.sql("TRUNCATE aircraft CASCADE").update();
	}

	@Test
	void theAssigneeCompletesTheirTaskAndItsServiceRequestWithoutSharingTheStoredResult() {
		long assignee = worker();
		long serviceRequestId = startedServiceRequest(assignee);
		long taskId = taskOf(serviceRequestId);
		ActorContext actor = actor(assignee, Capability.TASKS_EXECUTE);
		CompleteTask command = new CompleteTask(taskId, COMPLETED);
		IdempotencyKey key = key();

		var completed = this.tasks.complete(command, actor, key);

		assertThat(completed.value().status()).isEqualTo(TaskStatus.COMPLETED);
		assertThat(serviceStatus(serviceRequestId)).isEqualTo("COMPLETED");
		assertThat(this.tasks.complete(command, actor, key).replayed()).isTrue();
		ActorContext other = actor(worker(), Capability.TASKS_EXECUTE);
		assertThatThrownBy(() -> this.tasks.complete(command, other, key)).isInstanceOfSatisfying(
				DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
		assertRefused(() -> this.tasks.complete(command, other, key()));
	}

	@Test
	void aCompletionMoreThanFiveMinutesAheadChangesNeitherTheTaskNorItsServiceRequest() {
		long assignee = worker();
		long serviceRequestId = startedServiceRequest(assignee);
		long taskId = taskOf(serviceRequestId);
		ActorContext actor = actor(assignee, Capability.TASKS_EXECUTE);
		Map<String, Object> task = row(taskId);
		Map<String, Object> serviceRequest = serviceRequestRow(serviceRequestId);
		CompleteTask tooLate = new CompleteTask(taskId, Instant.now().plus(Duration.ofMinutes(6)));
		IdempotencyKey key = key();

		assertThatThrownBy(() -> this.tasks.complete(tooLate, actor, key)).isInstanceOfSatisfying(
				DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("ACTUAL_TIME_IN_FUTURE"));

		assertThat(row(taskId)).isEqualTo(task);
		assertThat(serviceRequestRow(serviceRequestId)).isEqualTo(serviceRequest);
		assertThat(idempotencyRecords(key)).isZero();

		this.tasks.complete(new CompleteTask(taskId, Instant.now().plus(Duration.ofMinutes(4))), actor, key());

		assertThat(serviceStatus(serviceRequestId)).isEqualTo("COMPLETED");
	}

	@Test
	void anExecuteOnlyActorCannotCompleteATaskThatIsNotTheirs() {
		long assignee = worker();
		long assigned = task();
		start(assigned, assignee);
		long unassigned = task();
		ActorContext other = actor(worker(), Capability.TASKS_EXECUTE);
		ActorContext notAWorker = actor(null, Capability.TASKS_EXECUTE);

		for (long taskId : new long[]{assigned, unassigned}) {
			for (ActorContext actor : new ActorContext[]{other, notAWorker}) {
				Map<String, Object> before = row(taskId);
				IdempotencyKey key = key();

				assertRefused(() -> this.tasks.complete(new CompleteTask(taskId, COMPLETED), actor, key));

				assertThat(row(taskId)).isEqualTo(before);
				assertThat(idempotencyRecords(key)).isZero();
			}
		}
	}

	@Test
	void aTaskWriterCompletesAnotherWorkersTask() {
		long taskId = task();
		start(taskId, worker());

		var completed = this.tasks.complete(new CompleteTask(taskId, COMPLETED), actor(null, Capability.TASKS_WRITE),
				key());

		assertThat(completed.value().status()).isEqualTo(TaskStatus.COMPLETED);
	}

	@Test
	void executingTasksPermitsNoOtherTaskOrServiceChange() {
		long assignee = worker();
		long taskId = task();
		ActorContext actor = actor(assignee, Capability.TASKS_EXECUTE);

		assertRefused(() -> this.tasks.create(new CreateTask(null, null, "Tow", null, null), actor, key()));
		assertRefused(
				() -> this.tasks.dispatchAndStart(new DispatchTask(taskId, assignee, null, STARTED), actor, key()));
		assertRefused(() -> this.tasks.cancel(taskId, actor, key()));
		assertRefused(() -> this.serviceRequests.start(1L, actor, key()));
		assertRefused(() -> this.serviceRequests.complete(1L, null, actor, key()));
	}

	// A request in progress whose one task the worker has started.
	private long startedServiceRequest(long workerId) {
		long serviceRequestId = this.serviceRequests
				.create(new CreateServiceRequest(visit(), "GPU", null, null, null, null, null),
						actor(null, Capability.SERVICES_WRITE), key())
				.value().serviceRequestId();
		start(taskOf(serviceRequestId), workerId);
		this.jdbc.sql("UPDATE service_requests SET status = 'IN_PROGRESS' WHERE service_request_id = :id")
				.param("id", serviceRequestId).update();
		return serviceRequestId;
	}

	private long taskOf(long serviceRequestId) {
		return this.jdbc.sql("SELECT task_id FROM tasks WHERE service_request_id = :id").param("id", serviceRequestId)
				.query(Long.class).single();
	}

	private long visit() {
		this.jdbc.sql("""
				INSERT INTO aircraft_manufacturers (name) VALUES ('Task Manufacturer') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Task Manufacturer', 'Task Model', 'JET') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N800TX', 'Task Manufacturer', 'Task Model', 'GENERAL_AVIATION', 'JET_A')
				""").update();
		return this.jdbc.sql("INSERT INTO aircraft_visits (tail_number) VALUES ('N800TX') RETURNING visit_id")
				.query(Long.class).single();
	}

	private long worker() {
		return this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('OPERATOR', 'Task', 'Operator')
				RETURNING worker_id
				""").query(Long.class).single();
	}

	private long task() {
		return this.tasks
				.create(new CreateTask(null, null, "Tow", null, null), actor(null, Capability.TASKS_WRITE), key())
				.value().taskId();
	}

	private void start(long taskId, long workerId) {
		this.jdbc.sql("""
				UPDATE tasks SET status = 'IN_PROGRESS', assigned_worker_id = :worker, started_at = :started
				WHERE task_id = :id
				""").param("worker", workerId).param("started", STARTED.atOffset(ZoneOffset.UTC)).param("id", taskId)
				.update();
	}

	private Map<String, Object> row(long taskId) {
		return this.jdbc.sql("SELECT * FROM tasks WHERE task_id = :id").param("id", taskId).query().singleRow();
	}

	private Map<String, Object> serviceRequestRow(long serviceRequestId) {
		return this.jdbc.sql("SELECT * FROM service_requests WHERE service_request_id = :id")
				.param("id", serviceRequestId).query().singleRow();
	}

	private String serviceStatus(long serviceRequestId) {
		return this.jdbc.sql("SELECT status::text FROM service_requests WHERE service_request_id = :id")
				.param("id", serviceRequestId).query(String.class).single();
	}

	private long idempotencyRecords(IdempotencyKey key) {
		return this.jdbc.sql("SELECT count(*) FROM idempotency_records WHERE idempotency_key = :key")
				.param("key", key.value()).query(Long.class).single();
	}

	private static void assertRefused(ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(DomainAuthorizationException.class,
				failure -> assertThat(failure.code()).isEqualTo("CAPABILITY_REQUIRED"));
	}

	private static ActorContext actor(Long workerId, Capability capability) {
		return new ActorContext(workerId == null ? "task-test" : "worker:" + workerId, Set.of(capability), workerId);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}
}
