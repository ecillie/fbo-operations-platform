package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
class ServiceRequestClosingIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_request_closing_test")
			.withPassword("request-closing-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.SERVICES_READ, Capability.SERVICES_WRITE, Capability.VISITS_WRITE));

	private long visit;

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
		this.jdbc.sql("INSERT INTO service_types (code, name) VALUES ('WATER', 'Water') ON CONFLICT DO NOTHING")
				.update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@Test
	void aCompletionStoresTheActualTimeItCarries() {
		long request = startedRequest();
		Instant completedAt = minutesAgo(20);

		this.requests.complete(request, completedAt, this.writer, key());

		assertThat(completedAt(request)).isEqualTo(completedAt);
	}

	@Test
	void aCompletionWithoutATimeStoresTheServerTime() {
		long request = startedRequest();
		Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);

		this.requests.complete(request, null, this.writer, key());

		assertThat(completedAt(request)).isBetween(before, Instant.now().plusMillis(1));
	}

	@Test
	void aCompletionTimeInTheFutureIsRefused() {
		long request = startedRequest();
		Instant future = Instant.now().plus(Duration.ofMinutes(10));

		assertRefused("ACTUAL_TIME_IN_FUTURE", () -> this.requests.complete(request, future, this.writer, key()));

		assertThat(this.requests.request(request, this.writer).status()).isEqualTo(ServiceRequestStatus.IN_PROGRESS);
	}

	@Test
	void aRepeatedCompletionWithAnotherTimeIsAReusedKey() {
		long request = startedRequest();
		Instant completedAt = minutesAgo(20);
		IdempotencyKey completion = key();
		this.requests.complete(request, completedAt, this.writer, completion);

		assertThat(this.requests.complete(request, completedAt, this.writer, completion).replayed()).isTrue();
		assertRefused("IDEMPOTENCY_KEY_REUSED",
				() -> this.requests.complete(request, minutesAgo(10), this.writer, completion));

		assertThat(completedAt(request)).isEqualTo(completedAt);
	}

	@Test
	void theCancellationReasonIsKeptInTheAuditEvent() {
		long request = createRequest();

		this.requests.cancel(request, "  No longer needed  ", this.writer, key());

		assertThat(cancellationReasons()).containsExactly("No longer needed");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "   "})
	void aCancellationWithoutAReasonIsAccepted(String reason) {
		long request = createRequest();
		IdempotencyKey cancellation = key();

		this.requests.cancel(request, reason, this.writer, cancellation);

		assertThat(this.requests.cancel(request, null, this.writer, cancellation).replayed()).isTrue();
		assertThat(this.requests.request(request, this.writer).status()).isEqualTo(ServiceRequestStatus.CANCELLED);
		assertThat(cancellationReasons()).containsExactly((Object) null);
	}

	@Test
	void aRepeatedCancellationWithAnotherReasonIsAReusedKey() {
		long request = createRequest();
		IdempotencyKey cancellation = key();
		this.requests.cancel(request, "Weather", this.writer, cancellation);

		assertRefused("IDEMPOTENCY_KEY_REUSED",
				() -> this.requests.cancel(request, "Maintenance", this.writer, cancellation));

		assertThat(cancellationReasons()).containsExactly("Weather");
	}

	private long createRequest() {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "WATER", null, null, null, null, null);
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private long startedRequest() {
		long request = createRequest();
		this.requests.start(request, this.writer, key());
		return request;
	}

	private Instant completedAt(long request) {
		return this.requests.request(request, this.writer).completedAt();
	}

	private List<Object> cancellationReasons() {
		return this.jdbc.sql("""
				SELECT reason FROM audit_events
				WHERE actor_subject = :subject AND action = 'SERVICE_REQUEST_CANCEL' AND outcome = 'success'
				""").param("subject", this.subject).query().listOfRows().stream().map(row -> row.get("reason"))
				.toList();
	}

	private static void assertRefused(String code, ThrowingCallable command) {
		assertThatThrownBy(command).isInstanceOfSatisfying(DomainException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private static Instant minutesAgo(int minutes) {
		return Instant.now().minus(Duration.ofMinutes(minutes)).truncatedTo(ChronoUnit.MILLIS);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}
}
