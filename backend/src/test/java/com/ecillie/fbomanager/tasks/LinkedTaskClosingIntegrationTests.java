package com.ecillie.fbomanager.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.tasks.TaskService.CompleteTask;
import com.ecillie.fbomanager.tasks.TaskService.CreateTask;
import com.ecillie.fbomanager.tasks.TaskService.DispatchTask;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
class LinkedTaskClosingIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_linked_closing_test")
			.withPassword("linked-closing-test-password");

	@Autowired
	private TaskService tasks;

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private VisitService visits;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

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
		this.jdbc.sql("INSERT INTO service_types (code, name) VALUES ('LINKED', 'Linked') ON CONFLICT DO NOTHING")
				.update();
		this.jdbc.sql("""
				INSERT INTO service_vehicle_types (code, name) VALUES ('TEST_TUG', 'Test tug') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicles (identifier, service_vehicle_type_code)
				VALUES ('TUG_1', 'TEST_TUG') ON CONFLICT DO NOTHING
				""").update();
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
	void completingARequestCompletesItsRunningTasksAndCancelsItsPendingOnes() {
		long request = request();
		long running = taskOf(request);
		long pending = furtherTask(request);
		long closed = furtherTask(request);
		this.jdbc.sql("UPDATE tasks SET status = 'CANCELLED' WHERE task_id = :id").param("id", closed).update();
		Map<String, Object> closedBefore = taskRow(closed);
		dispatch(running);

		this.requests.complete(request, null, this.writer, key());

		assertThat(taskStatus(running)).isEqualTo("COMPLETED");
		assertThat(taskRow(running).get("completed_at")).isNotNull().isEqualTo(requestRow(request).get("completed_at"));
		assertThat(taskStatus(pending)).isEqualTo("CANCELLED");
		assertThat(taskRow(closed)).isEqualTo(closedBefore);
	}

	@Test
	void cancellingARequestCancelsItsOpenTasksAndFreesTheirWorkerAndVehicle() {
		long request = request();
		long running = taskOf(request);
		long pending = furtherTask(request);
		dispatch(running);

		this.requests.cancel(request, null, this.writer, key());

		assertThat(taskStatus(running)).isEqualTo("CANCELLED");
		assertThat(taskStatus(pending)).isEqualTo("CANCELLED");
		long next = taskOf(request());
		dispatch(next);
		assertThat(taskStatus(next)).isEqualTo("IN_PROGRESS");
	}

	@Test
	void aCompletionBeforeTheStartOfARunningTaskChangesNothing() {
		long request = request();
		long running = taskOf(request);
		long pending = furtherTask(request);
		Instant started = Instant.now().minus(Duration.ofMinutes(5));
		this.tasks.dispatchAndStart(new DispatchTask(running, this.worker, "TUG_1", started), this.writer, key());
		List<Map<String, Object>> before = List.of(requestRow(request), taskRow(running), taskRow(pending));

		assertThatThrownBy(() -> this.requests.complete(request, started.minusSeconds(60), this.writer, key()))
				.isInstanceOfSatisfying(DomainValidationException.class,
						failure -> assertThat(failure.code()).isEqualTo("TASK_TIME_ORDER_INVALID"));

		assertThat(List.of(requestRow(request), taskRow(running), taskRow(pending))).isEqualTo(before);
	}

	@Test
	void aReplayedDirectCommandChangesNoTaskAgain() {
		long request = request();
		long task = taskOf(request);
		IdempotencyKey key = key();
		this.requests.cancel(request, null, this.writer, key);
		Map<String, Object> before = taskRow(task);

		this.requests.cancel(request, null, this.writer, key);

		assertThat(taskRow(task)).isEqualTo(before);
	}

	@Test
	void aTaskCompletionThatFollowsADirectCompletionGetsATaskStateConflict() throws Exception {
		long request = request();
		long task = taskOf(request);
		dispatch(task);

		assertSecondLoses(request, () -> this.requests.complete(request, null, this.writer, key()),
				() -> completeTask(task), "TASK_STATE_CONFLICT");

		assertThat(requestStatus(request)).isEqualTo("COMPLETED");
		assertThat(taskStatus(task)).isEqualTo("COMPLETED");
	}

	@Test
	void aDirectCompletionThatFollowsATaskCompletionGetsARequestStateConflict() throws Exception {
		long request = request();
		long task = taskOf(request);
		dispatch(task);

		assertSecondLoses(request, () -> completeTask(task),
				() -> this.requests.complete(request, null, this.writer, key()), "SERVICE_REQUEST_STATE_CONFLICT");

		assertThat(requestStatus(request)).isEqualTo("COMPLETED");
		assertThat(taskStatus(task)).isEqualTo("COMPLETED");
	}

	// Both commands queue on the held request lock, so they run in this order.
	private void assertSecondLoses(long request, Runnable first, Runnable second, String code) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			List<Future<?>> running = new TransactionTemplate(this.transactions).execute(status -> {
				this.jdbc.sql("""
						SELECT service_request_id FROM service_requests WHERE service_request_id = :id FOR UPDATE
						""").param("id", request).query(Long.class).single();
				Future<?> winner = executor.submit(first);
				awaitLockWaits(winner, 1);
				Future<?> loser = executor.submit(second);
				awaitLockWaits(loser, 2);
				return List.of(winner, loser);
			});

			running.get(0).get(10, TimeUnit.SECONDS);
			assertThatThrownBy(() -> running.get(1).get(10, TimeUnit.SECONDS)).cause().isInstanceOfSatisfying(
					DomainConflictException.class, failure -> assertThat(failure.code()).isEqualTo(code));
		} finally {
			executor.shutdown();
		}
	}

	private void awaitLockWaits(Future<?> operation, int waiting) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		// A transaction keeps its first view of the activity statistics until cleared.
		while (this.jdbc.sql("""
				SELECT count(*) FROM pg_stat_clear_snapshot(), pg_stat_activity WHERE wait_event_type = 'Lock'
				""").query(Long.class).single() < waiting) {
			assertThat(operation.isDone()).as("command finished without waiting").isFalse();
			assertThat(Instant.now()).as("command never waited on a lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private long request() {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "LINKED", null, null, null, null, null);
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private long furtherTask(long request) {
		CreateTask command = new CreateTask(this.visit, request, "Further", null, null);
		return this.tasks.create(command, this.writer, key()).value().taskId();
	}

	private void dispatch(long task) {
		this.tasks.dispatchAndStart(new DispatchTask(task, this.worker, "TUG_1", Instant.now()), this.writer, key());
	}

	private void completeTask(long task) {
		this.tasks.complete(new CompleteTask(task, Instant.now().plusSeconds(1)), this.writer, key());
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

	private Map<String, Object> taskRow(long task) {
		return this.jdbc.sql("SELECT * FROM tasks WHERE task_id = :id").param("id", task).query().singleRow();
	}

	private Map<String, Object> requestRow(long request) {
		return this.jdbc.sql("SELECT * FROM service_requests WHERE service_request_id = :id").param("id", request)
				.query().singleRow();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
