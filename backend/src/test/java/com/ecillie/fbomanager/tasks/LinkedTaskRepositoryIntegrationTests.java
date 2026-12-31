package com.ecillie.fbomanager.tasks;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.parking.TwoClientRace;
import com.ecillie.fbomanager.tasks.TaskModels.AirportTask;
import com.ecillie.fbomanager.tasks.TaskModels.TaskStatus;
import com.ecillie.fbomanager.tasks.internal.TaskRepository;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
class LinkedTaskRepositoryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_linked_tasks_test")
			.withPassword("linked-tasks-test-password");

	@Autowired
	private TaskRepository tasks;

	@Autowired
	private PlatformTransactionManager transactions;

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

	@Test
	void locksEveryTaskOfOneRequestByAscendingId() {
		long visit = visit("N810TX");
		long request = serviceRequest(visit);
		long pending = task(request, "PENDING");
		long completed = task(request, "COMPLETED");
		long other = task(serviceRequest(visit), "PENDING");
		long cancelled = task(request, "CANCELLED");
		long unlinked = task(null, "PENDING");
		// A rewritten row moves behind the others, so reading unordered returns it
		// last.
		this.jdbc.sql("UPDATE tasks SET title = 'Moved' WHERE task_id = :id").param("id", pending).update();

		List<AirportTask> locked = new TransactionTemplate(this.transactions)
				.execute(status -> this.tasks.lockByServiceRequest(request));

		assertThat(locked).extracting(AirportTask::taskId).containsExactly(pending, completed, cancelled)
				.doesNotContain(other, unlinked);
		assertThat(locked).extracting(AirportTask::status).containsExactly(TaskStatus.PENDING, TaskStatus.COMPLETED,
				TaskStatus.CANCELLED);
	}

	@Test
	void aSecondTransactionWaitsForALockedTaskUntilTheFirstEnds() throws Exception {
		long request = serviceRequest(visit("N811TX"));
		task(request, "PENDING");
		long completed = task(request, "COMPLETED");

		Future<?> second = new TwoClientRace(this.transactions, this.jdbc)
				.race(() -> this.tasks.lockByServiceRequest(request), () -> new TransactionTemplate(this.transactions)
						.executeWithoutResult(status -> this.tasks.lockForAssignment(completed)));

		second.get(10, TimeUnit.SECONDS);
	}

	private long visit(String tail) {
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		return this.jdbc.sql("INSERT INTO aircraft_visits (tail_number) VALUES (:tail) RETURNING visit_id")
				.param("tail", tail).query(Long.class).single();
	}

	private long serviceRequest(long visitId) {
		return this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code) VALUES (:visit, 'GPU')
				RETURNING service_request_id
				""").param("visit", visitId).query(Long.class).single();
	}

	private long task(Long serviceRequestId, String status) {
		return this.jdbc.sql("""
				INSERT INTO tasks (service_request_id, title, status, completed_at)
				VALUES (:request, 'Tow', CAST(:status AS task_status),
				    CASE WHEN :status = 'COMPLETED' THEN CURRENT_TIMESTAMP END)
				RETURNING task_id
				""").param("request", serviceRequestId).param("status", status).query(Long.class).single();
	}
}
