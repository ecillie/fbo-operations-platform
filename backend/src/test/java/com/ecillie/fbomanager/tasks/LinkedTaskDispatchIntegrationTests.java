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
import com.ecillie.fbomanager.tasks.TaskModels.TaskStatus;
import com.ecillie.fbomanager.tasks.TaskService.CompleteTask;
import com.ecillie.fbomanager.tasks.TaskService.CreateTask;
import com.ecillie.fbomanager.tasks.TaskService.DispatchTask;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CancelVisit;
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
import java.util.function.Consumer;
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
class LinkedTaskDispatchIntegrationTests {

	private static final String LOCK_VISIT = "SELECT visit_id FROM aircraft_visits WHERE visit_id = :id FOR UPDATE";
	private static final String LOCK_REQUEST = """
			SELECT service_request_id FROM service_requests WHERE service_request_id = :id FOR UPDATE""";
	private static final String LOCK_TASK = "SELECT task_id FROM tasks WHERE task_id = :id FOR UPDATE";

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_linked_dispatch_test")
			.withPassword("linked-dispatch-test-password");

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
	void taskCommandsWaitForTheRequestBeforeTheyLockTheTask() throws Exception {
		long dispatched = request();
		assertLocksRequestFirst(dispatched, this::dispatch);
		assertLocksRequestFirst(dispatched,
				task -> this.tasks.complete(new CompleteTask(task, Instant.now().plusSeconds(1)), this.writer, key()));
		assertLocksRequestFirst(request(), task -> this.tasks.cancel(task, this.writer, key()));
	}

	@Test
	void thePendingTaskOfAStartedRequestIsDispatched() {
		long request = request();
		this.requests.start(request, this.writer, key());
		long task = taskOf(request);

		dispatch(task);

		assertThat(taskStatus(task)).isEqualTo(TaskStatus.IN_PROGRESS.name());
		assertThat(requestStatus(request)).isEqualTo("IN_PROGRESS");
	}

	@Test
	void aTaskOfACancelledVisitsRequestIsNotDispatched() {
		long request = request();
		long task = taskOf(request);
		this.visits.cancel(new CancelVisit(this.visit, null), this.writer, key());
		List<Map<String, Object>> before = dispatchRows(task, request);

		assertThatThrownBy(() -> dispatch(task)).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("VISIT_CANCELLED"));

		assertThat(taskStatus(task)).isEqualTo(TaskStatus.PENDING.name());
		assertThat(dispatchRows(task, request)).isEqualTo(before);
	}

	@Test
	void aStartMoreThanFiveMinutesAheadDispatchesNothing() {
		long request = request();
		long task = taskOf(request);
		List<Map<String, Object>> before = dispatchRows(task, request);

		assertThatThrownBy(() -> dispatch(task, Instant.now().plus(Duration.ofMinutes(6)))).isInstanceOfSatisfying(
				DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("ACTUAL_TIME_IN_FUTURE"));

		assertThat(dispatchRows(task, request)).isEqualTo(before);

		dispatch(task, Instant.now().plus(Duration.ofMinutes(4)));

		assertThat(taskStatus(task)).isEqualTo(TaskStatus.IN_PROGRESS.name());
		assertThat(requestStatus(request)).isEqualTo("IN_PROGRESS");
	}

	@Test
	void aCompletedOrCancelledRequestTakesNoFurtherTask() {
		long completed = request();
		this.requests.start(completed, this.writer, key());
		this.requests.complete(completed, null, this.writer, key());
		long cancelled = request();
		this.requests.cancel(cancelled, null, this.writer, key());

		for (long request : new long[]{completed, cancelled}) {
			assertThatThrownBy(() -> createFurtherTask(request)).isInstanceOfSatisfying(DomainConflictException.class,
					failure -> assertThat(failure.code()).isEqualTo("SERVICE_REQUEST_STATE_CONFLICT"));

			assertThat(taskCount(request)).isEqualTo(1);
		}
	}

	@Test
	void aFurtherTaskWaitsForTheVisitBeforeItLocksTheRequest() throws Exception {
		long request = request();

		assertLocksInOrder(LOCK_VISIT, this.visit, LOCK_REQUEST, request, () -> createFurtherTask(request));

		assertThat(taskCount(request)).isEqualTo(2);
	}

	@Test
	void aRequestOfACancelledVisitTakesNoFurtherTask() {
		long request = request();
		this.visits.cancel(new CancelVisit(this.visit, null), this.writer, key());

		assertThatThrownBy(() -> createFurtherTask(request)).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("VISIT_CANCELLED"));

		assertThat(taskCount(request)).isEqualTo(1);
	}

	private void assertLocksRequestFirst(long request, Consumer<Long> command) throws Exception {
		long task = taskOf(request);
		assertLocksInOrder(LOCK_REQUEST, request, LOCK_TASK, task, () -> command.accept(task));
	}

	private void assertLocksInOrder(String lockFirst, long first, String lockSecond, long second, Runnable command)
			throws Exception {
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<?> running = new TransactionTemplate(this.transactions).execute(status -> {
				this.jdbc.sql(lockFirst).param("id", first).query(Long.class).single();
				Future<?> waiting = executor.submit(command);
				awaitLockWait(waiting);
				// NOWAIT fails at once if the waiting command already holds the second row.
				this.jdbc.sql(lockSecond + " NOWAIT").param("id", second).query(Long.class).single();
				return waiting;
			});

			running.get(10, TimeUnit.SECONDS);
		} finally {
			executor.shutdown();
		}
	}

	private void awaitLockWait(Future<?> operation) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		// A transaction keeps its first view of the activity statistics until cleared.
		while (this.jdbc.sql("""
				SELECT count(*) FROM pg_stat_clear_snapshot(), pg_stat_activity WHERE wait_event_type = 'Lock'
				""").query(Long.class).single() == 0) {
			assertThat(operation.isDone()).as("command finished without waiting").isFalse();
			assertThat(Instant.now()).as("command never waited on a lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private long request() {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "LINKED", null, null, null, null, null);
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private void createFurtherTask(long request) {
		this.tasks.create(new CreateTask(this.visit, request, "Again", null, null), this.writer, key());
	}

	private void dispatch(long task) {
		dispatch(task, Instant.now());
	}

	private void dispatch(long task, Instant startedAt) {
		this.tasks.dispatchAndStart(new DispatchTask(task, this.worker, "TUG_1", startedAt), this.writer, key());
	}

	private long taskOf(long request) {
		return this.jdbc.sql("SELECT task_id FROM tasks WHERE service_request_id = :id").param("id", request)
				.query(Long.class).single();
	}

	private long taskCount(long request) {
		return this.jdbc.sql("SELECT count(*) FROM tasks WHERE service_request_id = :id").param("id", request)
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

	// Every row a dispatch could change.
	private List<Map<String, Object>> dispatchRows(long task, long request) {
		return List.of(this.jdbc.sql("SELECT * FROM tasks WHERE task_id = :id").param("id", task).query().singleRow(),
				this.jdbc.sql("SELECT * FROM service_requests WHERE service_request_id = :id").param("id", request)
						.query().singleRow(),
				this.jdbc.sql("SELECT * FROM worker_current_status WHERE worker_id = :id").param("id", this.worker)
						.query().singleRow(),
				this.jdbc.sql("SELECT * FROM service_vehicle_current_status WHERE identifier = 'TUG_1'").query()
						.singleRow());
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
