package com.ecillie.fbomanager.tasks;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.services.ServiceRequestClosed;
import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.tasks.TaskService.CompleteTask;
import com.ecillie.fbomanager.tasks.TaskService.CreateTask;
import com.ecillie.fbomanager.tasks.TaskService.DispatchTask;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@RecordApplicationEvents
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class SharedServiceTasksIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_shared_tasks_test")
			.withPassword("shared-tasks-test-password");

	@Autowired
	private TaskService tasks;

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private ApplicationEvents events;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.SERVICES_WRITE, Capability.TASKS_WRITE, Capability.VISITS_WRITE));

	private long visit;

	private long worker;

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
	void seed() {
		this.jdbc.sql("TRUNCATE aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO service_types (code, name) VALUES ('SHARED', 'Shared') ON CONFLICT DO NOTHING")
				.update();
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Ramp') ON CONFLICT DO NOTHING").update();
		this.worker = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('Ramp', 'Ada', 'Ramp')
				RETURNING worker_id
				""").query(Long.class).single();
		this.jdbc.sql("""
				INSERT INTO worker_shifts (worker_id, scheduled_start_at, scheduled_end_at, actual_start_at, status)
				VALUES (:worker, now() - interval '1 hour', now() + interval '1 hour', now() - interval '1 hour',
				    'IN_PROGRESS')
				""").param("worker", this.worker).update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@Test
	void theLastOfTwoTasksCompletesTheRequestWithItsCompletionTime() {
		long request = request();
		long first = taskOf(request);
		long second = furtherTask(request);

		dispatch(first);
		complete(first, now(), this.writer);

		assertThat(requestStatus(request)).isEqualTo("IN_PROGRESS");

		dispatch(second);
		Instant completedAt = now().plusSeconds(30);
		complete(second, completedAt, this.writer);

		assertThat(requestStatus(request)).isEqualTo("COMPLETED");
		assertThat(completedAt("service_requests", "service_request_id", request)).isEqualTo(completedAt);
		assertThat(auditActions(request)).containsExactly("SERVICE_REQUEST_CREATE", "SERVICE_REQUEST_START",
				"SERVICE_REQUEST_COMPLETE");
		assertThat(this.events.stream(ServiceRequestClosed.class)).isEmpty();
	}

	@Test
	void aWorkerWhoMayOnlyExecuteCompletesTheRequestAndIsNamedInItsEvent() {
		long request = request();
		long task = taskOf(request);
		dispatch(task);
		ActorContext lineWorker = new ActorContext("subject-" + UUID.randomUUID(), Set.of(Capability.TASKS_EXECUTE),
				this.worker);

		complete(task, now().plusSeconds(1), lineWorker);

		assertThat(requestStatus(request)).isEqualTo("COMPLETED");
		assertThat(this.jdbc.sql("""
				SELECT actor_subject FROM audit_events
				WHERE target_type = 'SERVICE_REQUEST' AND target_id = :id AND action = 'SERVICE_REQUEST_COMPLETE'
				""").param("id", Long.toString(request)).query(String.class).single()).isEqualTo(lineWorker.subject());
	}

	@Test
	void onlyTheLastCancellationCancelsTheRequest() {
		long request = request();
		long first = taskOf(request);
		long second = furtherTask(request);

		cancel(first);

		assertThat(requestStatus(request)).isEqualTo("REQUESTED");

		cancel(second);

		assertThat(requestStatus(request)).isEqualTo("CANCELLED");
		assertThat(auditActions(request)).containsExactly("SERVICE_REQUEST_CREATE", "SERVICE_REQUEST_CANCEL");
		assertThat(this.events.stream(ServiceRequestClosed.class)).isEmpty();
	}

	@Test
	void cancellingTheLastOpenTaskOfARequestWithACompletedOneLeavesItInProgress() {
		long request = request();
		long first = taskOf(request);
		long second = furtherTask(request);
		dispatch(first);
		complete(first, now().plusSeconds(1), this.writer);

		cancel(second);

		assertThat(taskStatus(second)).isEqualTo("CANCELLED");
		assertThat(requestStatus(request)).isEqualTo("IN_PROGRESS");
		assertThat(auditActions(request)).containsExactly("SERVICE_REQUEST_CREATE", "SERVICE_REQUEST_START");
	}

	@Test
	void aDirectCompletionKeepsTheTimeOfACompletedTaskAndItsReplayChangesNothing() {
		long request = request();
		long done = taskOf(request);
		long running = furtherTask(request);
		dispatch(done);
		Instant doneAt = now();
		complete(done, doneAt, this.writer);
		dispatch(running);
		IdempotencyKey key = key();

		this.requests.complete(request, null, this.writer, key);

		assertThat(completedAt("tasks", "task_id", done)).isEqualTo(doneAt);
		assertThat(taskStatus(running)).isEqualTo("COMPLETED");
		List<Map<String, Object>> before = List.of(taskRow(done), taskRow(running));
		List<String> audited = auditActions(request);

		this.requests.complete(request, null, this.writer, key);

		assertThat(List.of(taskRow(done), taskRow(running))).isEqualTo(before);
		assertThat(auditActions(request)).isEqualTo(audited).containsOnlyOnce("SERVICE_REQUEST_COMPLETE");
	}

	private long request() {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "SHARED", null, null, null, null, null);
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private long furtherTask(long request) {
		CreateTask command = new CreateTask(this.visit, request, "Further", null, null);
		return this.tasks.create(command, this.writer, key()).value().taskId();
	}

	private void dispatch(long task) {
		this.tasks.dispatchAndStart(new DispatchTask(task, this.worker, null, now()), this.writer, key());
	}

	private void complete(long task, Instant completedAt, ActorContext actor) {
		this.tasks.complete(new CompleteTask(task, completedAt), actor, key());
	}

	private void cancel(long task) {
		this.tasks.cancel(task, this.writer, key());
	}

	// The automatic task of a request, so call it before adding further ones.
	private long taskOf(long request) {
		return this.jdbc.sql("SELECT task_id FROM tasks WHERE service_request_id = :id").param("id", request)
				.query(Long.class).single();
	}

	private String taskStatus(long task) {
		return this.jdbc.sql("SELECT status::text FROM tasks WHERE task_id = :id").param("id", task).query(String.class)
				.single();
	}

	private String requestStatus(long request) {
		return this.jdbc.sql("SELECT status::text FROM service_requests WHERE service_request_id = :id")
				.param("id", request).query(String.class).single();
	}

	private Instant completedAt(String table, String idColumn, long id) {
		return this.jdbc.sql("SELECT completed_at FROM " + table + " WHERE " + idColumn + " = :id").param("id", id)
				.query((row, number) -> row.getTimestamp(1).toInstant()).single();
	}

	private Map<String, Object> taskRow(long task) {
		return this.jdbc.sql("SELECT * FROM tasks WHERE task_id = :id").param("id", task).query().singleRow();
	}

	private List<String> auditActions(long request) {
		return this.jdbc.sql("""
				SELECT action FROM audit_events
				WHERE target_type = 'SERVICE_REQUEST' AND target_id = :id AND actor_subject = :subject
				ORDER BY audit_event_id
				""").param("id", Long.toString(request)).param("subject", this.writer.subject()).query(String.class)
				.list();
	}

	// The database stores microseconds.
	private static Instant now() {
		return Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
