package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.CancelVisit;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import com.ecillie.fbomanager.visits.VisitService.VisitTransition;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ServiceRequestVisitStateIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_late_entry_test")
			.withPassword("late-entry-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private VisitService visits;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	private final ActorContext writer = new ActorContext("subject-" + UUID.randomUUID(),
			Set.of(Capability.SERVICES_READ, Capability.SERVICES_WRITE, Capability.VISITS_WRITE));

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
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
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
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'RAMP', 'A1')")
				.update();
		this.jdbc.sql("INSERT INTO service_types (code, name) VALUES ('LATE', 'Late service') ON CONFLICT DO NOTHING")
				.update();
	}

	@Test
	void aDepartedVisitTakesNewRequestsThroughToTheirEnd() {
		long visit = departedVisit();

		long finished = create(visit).serviceRequestId();
		long dropped = create(visit).serviceRequestId();

		assertThat(start(finished).status()).isEqualTo(ServiceRequestStatus.IN_PROGRESS);
		assertThat(complete(finished).status()).isEqualTo(ServiceRequestStatus.COMPLETED);
		assertThat(cancel(dropped).status()).isEqualTo(ServiceRequestStatus.CANCELLED);
	}

	@Test
	void aStartWaitsForTheVisitBeforeItLocksTheRequest() throws Exception {
		long visit = departedVisit();
		long request = create(visit).serviceRequestId();
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<ServiceRequest> start = new TransactionTemplate(this.transactions).execute(status -> {
				this.jdbc.sql("SELECT visit_id FROM aircraft_visits WHERE visit_id = :id FOR UPDATE").param("id", visit)
						.query(Long.class).single();
				Future<ServiceRequest> waiting = executor.submit(() -> start(request));
				awaitLockWait(waiting);
				// NOWAIT fails at once if the waiting start already holds the request.
				this.jdbc.sql("""
						SELECT service_request_id FROM service_requests WHERE service_request_id = :id
						FOR UPDATE NOWAIT
						""").param("id", request).query(Long.class).single();
				return waiting;
			});

			assertThat(start.get(10, TimeUnit.SECONDS).status()).isEqualTo(ServiceRequestStatus.IN_PROGRESS);
		} finally {
			executor.shutdown();
		}
	}

	@Test
	void aCancelledVisitRefusesNewAndStartedRequestsAndStoresNothing() {
		long visit = expectedVisit();
		long request = create(visit).serviceRequestId();
		this.visits.cancel(new CancelVisit(visit, null), this.writer, key());
		long stored = storedRows();

		assertCancelledVisit(() -> create(visit));
		assertCancelledVisit(() -> start(request));

		assertThat(storedRows()).isEqualTo(stored);
		assertThat(this.requests.request(request, this.writer).status()).isEqualTo(ServiceRequestStatus.REQUESTED);
	}

	@Test
	void requestsOpenBeforeAVisitWasCancelledCanStillBeClosed() {
		long visit = expectedVisit();
		long finished = create(visit).serviceRequestId();
		long stopped = create(visit).serviceRequestId();
		long waiting = create(visit).serviceRequestId();
		start(finished);
		start(stopped);
		this.visits.cancel(new CancelVisit(visit, null), this.writer, key());

		assertThat(complete(finished).status()).isEqualTo(ServiceRequestStatus.COMPLETED);
		assertThat(cancel(stopped).status()).isEqualTo(ServiceRequestStatus.CANCELLED);
		assertThat(cancel(waiting).status()).isEqualTo(ServiceRequestStatus.CANCELLED);
	}

	private void awaitLockWait(Future<?> operation) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		// A transaction keeps its first view of the activity statistics until cleared.
		while (this.jdbc.sql("""
				SELECT count(*) FROM pg_stat_clear_snapshot(), pg_stat_activity WHERE wait_event_type = 'Lock'
				""").query(Long.class).single() == 0) {
			assertThat(operation.isDone()).as("start finished without waiting").isFalse();
			assertThat(Instant.now()).as("start never waited on a lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private static void assertCancelledVisit(ThrowingCallable operation) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo("VISIT_CANCELLED"));
	}

	private long storedRows() {
		return this.jdbc.sql("""
				SELECT (SELECT count(*) FROM service_requests) + (SELECT count(*) FROM tasks)
				    + (SELECT count(*) FROM idempotency_records)
				""").query(Long.class).single();
	}

	private long expectedVisit() {
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		return this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	private long departedVisit() {
		long visit = expectedVisit();
		this.visits.markInbound(visit, this.writer, key());
		this.visits.arrive(new ArriveVisit(visit, "A1", Instant.now().minus(Duration.ofMinutes(30)), null), this.writer,
				key());
		this.visits.depart(new VisitTransition(visit, Instant.now()), this.writer, key());
		return visit;
	}

	private ServiceRequest create(long visit) {
		CreateServiceRequest command = new CreateServiceRequest(visit, "LATE", null, null, null, null, null);
		return this.requests.create(command, this.writer, key()).value();
	}

	private ServiceRequest start(long request) {
		return this.requests.start(request, this.writer, key()).value();
	}

	private ServiceRequest complete(long request) {
		return this.requests.complete(request, null, this.writer, key()).value();
	}

	private ServiceRequest cancel(long request) {
		return this.requests.cancel(request, null, this.writer, key()).value();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

}
