package com.ecillie.fbomanager.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.services.ServiceRequestClosed;
import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.services.ServiceWorkflow;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.LockWaits;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
	private ServiceWorkflow workflow;

	@Autowired
	private VisitService visits;

	@Autowired
	private FuelInventoryService fuel;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private ApplicationEvents events;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.SERVICES_WRITE, Capability.TASKS_WRITE, Capability.VISITS_WRITE));

	// Acts on tasks only, so it never creates the request.
	private final ActorContext taskWriter = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.TASKS_WRITE));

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
		assertThat(auditActor(request, "SERVICE_REQUEST_COMPLETE")).isEqualTo(lineWorker.subject());
	}

	@Test
	void thePersonWhoDispatchesTheTaskIsNamedInTheStartEventOfTheRequest() {
		long request = request();

		dispatch(taskOf(request), this.taskWriter);

		assertThat(requestStatus(request)).isEqualTo("IN_PROGRESS");
		assertThat(auditActor(request, "SERVICE_REQUEST_START")).isEqualTo(this.taskWriter.subject());
	}

	@Test
	void thePersonWhoCancelsTheTaskIsNamedInTheCancellationEventOfTheRequest() {
		long request = request();

		cancel(taskOf(request), this.taskWriter);

		assertThat(requestStatus(request)).isEqualTo("CANCELLED");
		assertThat(auditActor(request, "SERVICE_REQUEST_CANCEL")).isEqualTo(this.taskWriter.subject());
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
	void cancellingOneOfSeveralOpenTasksLeavesARequestWithRecordedFuelAsItIs() {
		long request = fuelRequest();
		long first = taskOf(request);
		long second = furtherTask(request);
		recordFuel(request);
		Map<String, Object> before = requestRow(request);

		cancel(first);

		assertThat(taskStatus(first)).isEqualTo("CANCELLED");
		assertThat(taskStatus(second)).isEqualTo("PENDING");
		assertThat(requestRow(request)).isEqualTo(before);
		assertThat(auditActions(request)).containsExactly("SERVICE_REQUEST_CREATE");
		// The recorded fuel does protect the request once its last task goes.
		assertThatThrownBy(() -> cancel(second)).isInstanceOfSatisfying(DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("SERVICE_REQUEST_FUEL_RECORDED"));
	}

	@Test
	void aTaskCommandWaitsForAnotherOneOfItsRequestAndSeesItsResult() throws Exception {
		long request = request();
		long first = taskOf(request);
		long second = furtherTask(request);
		ExecutorService executor = Executors.newSingleThreadExecutor();
		// Closing a resource adds its failure to an earlier one instead of hiding it.
		try (AutoCloseable _ = () -> awaitEnd(executor)) {
			// The first command joins this transaction, so it is unfinished until the end.
			Future<?> waiting = new TransactionTemplate(this.transactions).execute(status -> {
				cancel(first);
				Future<?> running = executor.submit(() -> cancel(second));
				awaitWaitForOwnRequestLock(running);
				return running;
			});

			waiting.get(10, TimeUnit.SECONDS);
		}

		assertThat(taskStatus(first)).isEqualTo("CANCELLED");
		assertThat(taskStatus(second)).isEqualTo("CANCELLED");
		// Only a command that sees the other task cancelled cancels the request.
		assertThat(requestStatus(request)).isEqualTo("CANCELLED");
		assertThat(auditActions(request)).containsExactly("SERVICE_REQUEST_CREATE", "SERVICE_REQUEST_CANCEL");
	}

	@Test
	void aTaskMovesItsRequestOnlyInATransactionOfTheCaller() {
		long request = request();
		Map<String, Object> before = requestRow(request);

		assertNeedsTransaction(() -> this.workflow.startForTask(request, this.taskWriter));
		assertNeedsTransaction(() -> this.workflow.completeForTask(request, now(), this.taskWriter));
		assertNeedsTransaction(() -> this.workflow.cancelForTask(request, this.taskWriter));

		assertThat(requestRow(request)).isEqualTo(before);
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

	private static void assertNeedsTransaction(ThrowingCallable command) {
		assertThatThrownBy(command).isInstanceOf(IllegalTransactionStateException.class);
	}

	// Call it in the transaction that holds the request. A command that waits for a
	// row holds the tuple lock of that row, which names the table.
	private void awaitWaitForOwnRequestLock(Future<?> command) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (!this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM pg_locks
				WHERE locktype = 'tuple' AND relation = 'service_requests'::regclass
				    AND pg_backend_pid() = ANY (pg_blocking_pids(pid)))
				""").query(Boolean.class).single()) {
			assertThat(command.isDone()).as("command finished without waiting").isFalse();
			assertThat(Instant.now()).as("command never waited for the request").isBefore(deadline);
			LockWaits.pause();
		}
	}

	private static void awaitEnd(ExecutorService executor) throws InterruptedException {
		executor.shutdown();
		assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).as("helper thread ended").isTrue();
	}

	private long request() {
		return request(new CreateServiceRequest(this.visit, "SHARED", null, null, null, null, null));
	}

	private long fuelRequest() {
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit)
				VALUES ('SHARED_FUELING', 'Shared fueling', TRUE, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		return request(new CreateServiceRequest(this.visit, "SHARED_FUELING", "AVGAS_100LL",
				new FixedPrecisionQuantity("5.000"), "US_GALLON", null, null));
	}

	private long request(CreateServiceRequest command) {
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private void recordFuel(long request) {
		this.jdbc.sql("""
				INSERT INTO service_vehicle_types (code, name, is_fuel_truck)
				VALUES ('TEST_FUEL_TRUCK', 'Test fuel truck', TRUE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicles (identifier, service_vehicle_type_code)
				VALUES ('TRUCK_1', 'TEST_FUEL_TRUCK') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO fuel_trucks (service_vehicle_identifier, fuel_type_code, capacity, quantity_unit)
				VALUES ('TRUCK_1', 'AVGAS_100LL', 1000, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		ActorContext fueller = new ActorContext("subject-" + UUID.randomUUID(),
				Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST), this.worker);
		this.fuel.adjust(new Adjustment(null, "TRUCK_1", new FixedPrecisionQuantity("100.000"), "US_GALLON",
				Instant.now(), "Test load"), fueller, key());
		this.fuel.dispense(
				new Dispense("TRUCK_1", request, new FixedPrecisionQuantity("5.000"), "US_GALLON", Instant.now(), null),
				fueller, key());
	}

	private long furtherTask(long request) {
		CreateTask command = new CreateTask(this.visit, request, "Further", null, null);
		return this.tasks.create(command, this.writer, key()).value().taskId();
	}

	private void dispatch(long task) {
		dispatch(task, this.writer);
	}

	private void dispatch(long task, ActorContext actor) {
		this.tasks.dispatchAndStart(new DispatchTask(task, this.worker, null, now()), actor, key());
	}

	private void complete(long task, Instant completedAt, ActorContext actor) {
		this.tasks.complete(new CompleteTask(task, completedAt), actor, key());
	}

	private void cancel(long task) {
		cancel(task, this.writer);
	}

	private void cancel(long task, ActorContext actor) {
		this.tasks.cancel(task, actor, key());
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

	private Map<String, Object> requestRow(long request) {
		return this.jdbc.sql("SELECT * FROM service_requests WHERE service_request_id = :id").param("id", request)
				.query().singleRow();
	}

	private String auditActor(long request, String action) {
		return this.jdbc.sql("""
				SELECT actor_subject FROM audit_events
				WHERE target_type = 'SERVICE_REQUEST' AND target_id = :id AND action = :action
				""").param("id", Long.toString(request)).param("action", action).query(String.class).single();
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
