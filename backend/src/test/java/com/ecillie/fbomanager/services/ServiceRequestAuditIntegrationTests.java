package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
class ServiceRequestAuditIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_request_audit_test")
			.withPassword("request-audit-test-password");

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
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, default_unit)
				VALUES ('WATER', 'Water service', 'GALLON') ON CONFLICT DO NOTHING
				""").update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@Test
	void creationNamesTheNotesWithoutStoringThem() {
		ServiceRequest request = create("Behind the hangar", key());

		assertThat(events()).singleElement().satisfies(event -> {
			assertThat(event).containsEntry("action", "SERVICE_REQUEST_CREATE").containsEntry("outcome", "success")
					.containsEntry("target_id", Long.toString(request.serviceRequestId()));
			assertThat((String) event.get("changed")).contains("status", "notes");
			assertThat(event.get("before_text")).isNull();
			assertThat((String) event.get("after_text"))
					.contains("\"status\": \"REQUESTED\"", "\"requestedQuantity\": \"5.000\"")
					.doesNotContain("notes", "hangar");
		});
	}

	@Test
	void eachTransitionLeavesOneEventWithTheOldAndNewValues() {
		long completed = create(null, key()).serviceRequestId();
		long cancelled = create(null, key()).serviceRequestId();

		this.requests.start(completed, this.writer, key());
		this.requests.complete(completed, null, this.writer, key());
		this.requests.cancel(cancelled, null, this.writer, key());

		assertThat(events()).filteredOn(event -> !event.get("action").equals("SERVICE_REQUEST_CREATE"))
				.extracting(event -> event.get("action"), event -> event.get("target_id"),
						event -> event.get("changed"), event -> event.get("old_status"),
						event -> event.get("new_status"))
				.containsExactly(
						tuple("SERVICE_REQUEST_START", Long.toString(completed), "status", "REQUESTED", "IN_PROGRESS"),
						tuple("SERVICE_REQUEST_COMPLETE", Long.toString(completed), "status,completedAt", "IN_PROGRESS",
								"COMPLETED"),
						tuple("SERVICE_REQUEST_CANCEL", Long.toString(cancelled), "status", "REQUESTED", "CANCELLED"));
	}

	@Test
	void repeatingACommandWithItsKeyAddsNoEvent() {
		IdempotencyKey creation = key();
		long completed = create(null, creation).serviceRequestId();
		create(null, creation);
		long cancelled = create(null, key()).serviceRequestId();
		IdempotencyKey start = key();
		IdempotencyKey complete = key();
		IdempotencyKey cancel = key();

		for (int attempt = 0; attempt < 2; attempt++) {
			this.requests.start(completed, this.writer, start);
			this.requests.complete(completed, null, this.writer, complete);
			this.requests.cancel(cancelled, null, this.writer, cancel);
		}

		assertThat(events()).extracting(event -> event.get("action")).containsExactly("SERVICE_REQUEST_CREATE",
				"SERVICE_REQUEST_CREATE", "SERVICE_REQUEST_START", "SERVICE_REQUEST_COMPLETE",
				"SERVICE_REQUEST_CANCEL");
	}

	@ParameterizedTest
	@MethodSource("commands")
	void aCommandWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<ServiceRequestService, ActorContext> command,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.SERVICES_WRITE)));

		assertThatThrownBy(() -> command.accept(this.requests, outsider))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(events()).singleElement().satisfies(
				event -> assertThat(event).containsEntry("action", action).containsEntry("outcome", "denied"));
	}

	private static Stream<Arguments> commands() {
		return Stream.of(
				command("SERVICE_REQUEST_CREATE",
						(service, actor) -> service.create(
								new CreateServiceRequest(1L, "WATER", null, null, null, null, null), actor, key())),
				command("SERVICE_REQUEST_START", (service, actor) -> service.start(1L, actor, key())),
				command("SERVICE_REQUEST_COMPLETE", (service, actor) -> service.complete(1L, null, actor, key())),
				command("SERVICE_REQUEST_CANCEL", (service, actor) -> service.cancel(1L, null, actor, key())));
	}

	private static Arguments command(String action, BiConsumer<ServiceRequestService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private ServiceRequest create(String notes, IdempotencyKey key) {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, "WATER", null,
				FixedPrecisionQuantity.from(new BigDecimal("5.000")), null, notes, null);
		return this.requests.create(command, this.writer, key).value();
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_id, array_to_string(changed_fields, ',') AS changed,
				    before_values ->> 'status' AS old_status, after_values ->> 'status' AS new_status,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject AND target_type = 'SERVICE_REQUEST'
				ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}
}
