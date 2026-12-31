package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
class ServiceRequestTransitionHttpIntegrationTests {

	private static final OpenApiInteractionValidator VALIDATOR = OpenApiInteractionValidator
			.createForSpecificationUrl(Path.of("../contracts/openapi/v1.yaml").toUri().toString()).build();

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	@Autowired
	private FuelInventoryService fuel;

	private Map<String, String> writer;

	private long request;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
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
		long visit = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, estimated_arrival_at, estimated_departure_at)
				VALUES ('N1', TIMESTAMPTZ '2026-05-01T12:00:00Z', TIMESTAMPTZ '2026-05-02T12:00:00Z')
				RETURNING visit_id
				""").query(Long.class).single();
		this.request = this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code, fuel_type_code, requested_quantity,
				    quantity_unit)
				VALUES (:visit, 'FUEL', 'AVGAS_100LL', 40, 'US_GALLON')
				RETURNING service_request_id
				""").param("visit", visit).query(Long.class).single();
		this.writer = headersFor("DISPATCHER");
	}

	@Test
	void aRequestIsStartedAndCompletedAndEachCommandIsReplayed() throws Exception {
		Map<String, String> startKey = withKey(this.writer);

		HttpResponse<String> started = post(startKey, "start", null);
		HttpResponse<String> startedAgain = post(startKey, "start", null);

		assertMatches(started, 200);
		assertThat(data(started)).containsEntry("serviceRequestId", Long.toString(this.request))
				.containsEntry("status", "IN_PROGRESS").containsEntry("completedAt", null);
		assertReplay(started, startedAgain);

		Map<String, String> completionKey = withKey(this.writer);
		String body = "{\"actualCompletionAt\": \"2026-05-01T13:00:00Z\"}";

		HttpResponse<String> completed = post(completionKey, "completion", body);
		HttpResponse<String> completedAgain = post(completionKey, "completion", body);

		assertMatches(completed, 200);
		assertThat(data(completed)).containsEntry("status", "COMPLETED").containsEntry("completedAt",
				"2026-05-01T13:00:00Z");
		assertReplay(completed, completedAgain);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"{}", "{\"actualCompletionAt\": null}"})
	void aCompletionWithoutATimeTakesTheServerTime(String body) throws Exception {
		assertMatches(post(withKey(this.writer), "start", null), 200);
		Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

		HttpResponse<String> completed = post(withKey(this.writer), "completion", body);

		assertMatches(completed, 200);
		assertThat(Instant.parse((String) data(completed).get("completedAt"))).isBetween(before,
				Instant.now().plusSeconds(1));
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"{}", "{\"reason\": null}", "{\"reason\": \" Called off \"}"})
	void aRequestIsCancelledWithOrWithoutAReasonAndReplayed(String body) throws Exception {
		Map<String, String> headers = withKey(this.writer);

		HttpResponse<String> cancelled = post(headers, "cancellation", body);
		HttpResponse<String> replayed = post(headers, "cancellation", body);

		assertMatches(cancelled, 200);
		assertThat(data(cancelled)).containsEntry("status", "CANCELLED");
		assertReplay(cancelled, replayed);
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "  ", "\\t\\n"})
	void aBlankReasonCancelsTheRequestAndRecordsNone(String blank) throws Exception {
		HttpResponse<String> cancelled = post(withKey(this.writer), "cancellation", reason(blank));

		assertMatches(cancelled, 200);
		assertThat(data(cancelled)).containsEntry("status", "CANCELLED");
		assertThat(this.jdbc.sql("""
				SELECT outcome, reason FROM audit_events
				WHERE action = 'SERVICE_REQUEST_CANCEL' AND target_id = :id
				""").param("id", Long.toString(this.request)).query().singleRow()).containsEntry("outcome", "success")
				.containsEntry("reason", null);
	}

	@Test
	void aReasonOfFiveHundredCharactersIsAccepted() throws Exception {
		assertMatches(post(withKey(this.writer), "cancellation", reason("x".repeat(500))), 200);
	}

	@Test
	void anUnusableReasonIsRefused() throws Exception {
		for (String unusable : new String[]{"x".repeat(501), "a\\u0000b", "a\\ud800b"}) {
			assertRefused(post(withKey(this.writer), "cancellation", reason(unusable)), 400,
					"REQUEST_VALIDATION_FAILED");
		}
		assertStatus("REQUESTED");
	}

	@ParameterizedTest
	@ValueSource(strings = {"start", "completion", "cancellation"})
	void aCommandWithoutAKeyIsRefused(String command) throws Exception {
		assertRefused(post(this.writer, command, null), 400, "IDEMPOTENCY_KEY_REQUIRED");
		assertStatus("REQUESTED");
	}

	@ParameterizedTest
	@ValueSource(strings = {"start", "completion", "cancellation"})
	void aCommandWithoutTheCapabilityIsRefused(String command) throws Exception {
		assertRefused(post(withKey(headersFor("VIEWER")), command, null), 403, "CAPABILITY_REQUIRED");
		assertStatus("REQUESTED");
	}

	@ParameterizedTest
	@ValueSource(strings = {"start", "completion", "cancellation"})
	void aRequestThatDoesNotExistIsNotFound(String command) throws Exception {
		assertRefused(post(withKey(this.writer), "999999", command, null), 404, "SERVICE_REQUEST_NOT_FOUND");
		assertRefused(post(withKey(this.writer), "abc", command, null), 404, "SERVICE_REQUEST_NOT_FOUND");
	}

	@ParameterizedTest
	@CsvSource({"start", "completion", "cancellation"})
	void aFinishedRequestIsRefused(String command) throws Exception {
		assertMatches(post(withKey(this.writer), "cancellation", null), 200);

		HttpResponse<String> refused = post(withKey(this.writer), command, null);

		assertRefused(refused, 409, "SERVICE_REQUEST_STATE_CONFLICT");
		assertThat((String) JsonPath.read(refused.body(), "$.error.details.currentStatus")).isEqualTo("CANCELLED");
	}

	@Test
	void aRequestWithRecordedFuelCannotBeCancelled() throws Exception {
		recordFuel();

		assertRefused(post(withKey(this.writer), "cancellation", null), 409, "SERVICE_REQUEST_FUEL_RECORDED");
	}

	@Test
	void aRequestOfACancelledVisitCannotBeStarted() throws Exception {
		this.jdbc.sql("UPDATE aircraft_visits SET status = 'CANCELLED'").update();

		assertRefused(post(withKey(this.writer), "start", null), 422, "VISIT_CANCELLED");
		assertStatus("REQUESTED");
	}

	@Test
	void aCompletionInTheFutureIsRefused() throws Exception {
		assertMatches(post(withKey(this.writer), "start", null), 200);
		String future = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();

		assertRefused(post(withKey(this.writer), "completion", "{\"actualCompletionAt\": \"" + future + "\"}"), 422,
				"ACTUAL_TIME_IN_FUTURE");
		assertStatus("IN_PROGRESS");
	}

	@Test
	void aCompletionBeforeTheStartOfARunningTaskIsRefused() throws Exception {
		assertMatches(post(withKey(this.writer), "start", null), 200);
		this.jdbc.sql("""
				INSERT INTO tasks (service_request_id, title, status, assigned_worker_id, started_at)
				VALUES (:request, 'Fuel N1', 'IN_PROGRESS', (SELECT max(worker_id) FROM workers),
				    TIMESTAMPTZ '2026-05-01T13:00:00Z')
				""").param("request", this.request).update();

		assertRefused(post(withKey(this.writer), "completion", "{\"actualCompletionAt\": \"2026-05-01T12:59:59Z\"}"),
				422, "TASK_TIME_ORDER_INVALID");
		assertStatus("IN_PROGRESS");
	}

	private void recordFuel() {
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
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Fueller') ON CONFLICT DO NOTHING").update();
		long worker = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('Fueller', 'Ada', 'Fueller')
				RETURNING worker_id
				""").query(Long.class).single();
		ActorContext fueller = new ActorContext("fueller", Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST),
				worker);
		this.fuel.adjust(new Adjustment(null, "TRUCK_1", quantity("100.000"), "US_GALLON", Instant.now(), "Test load"),
				fueller, key());
		this.fuel.dispense(new Dispense("TRUCK_1", this.request, quantity("5.000"), "US_GALLON", Instant.now(), null),
				fueller, key());
	}

	private void assertStatus(String status) {
		assertThat(this.jdbc.sql("SELECT status FROM service_requests WHERE service_request_id = :id")
				.param("id", this.request).query(String.class).single()).isEqualTo(status);
	}

	private static void assertReplay(HttpResponse<String> first, HttpResponse<String> replayed) {
		assertMatches(replayed, 200);
		assertThat(first.headers().firstValue("Idempotency-Replayed")).isEmpty();
		assertThat(replayed.headers().firstValue("Idempotency-Replayed")).hasValue("true");
		assertThat(data(replayed)).isEqualTo(data(first));
	}

	private static String reason(String reason) {
		return "{\"reason\": \"" + reason + "\"}";
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private static Map<String, String> withKey(Map<String, String> headers) {
		Map<String, String> keyed = new LinkedHashMap<>(headers);
		keyed.put("Idempotency-Key", UUID.randomUUID().toString());
		return keyed;
	}

	// The fixture signs in a worker without capabilities; the role is read on each
	// request. Each call adds a worker, so only that one gets the role.
	private Map<String, String> headersFor(String role) {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("""
				UPDATE workers SET role_name = :role
				WHERE worker_id = (SELECT max(worker_id) FROM workers)
				""").param("role", role).update();
		return headers;
	}

	private HttpResponse<String> post(Map<String, String> headers, String command, String body) throws Exception {
		return post(headers, Long.toString(this.request), command, body);
	}

	// A null body sends none, and no Content-Type.
	private HttpResponse<String> post(Map<String, String> headers, String id, String command, String body)
			throws Exception {
		HttpRequest.Builder post = HttpRequest.newBuilder(
				URI.create("http://localhost:" + this.port + "/api/v1/service-requests/" + id + "/" + command));
		headers.forEach(post::header);
		if (body == null) {
			post.POST(HttpRequest.BodyPublishers.noBody());
		} else {
			post.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
		}
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(post.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, Object> data(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data");
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var answer = SimpleResponse.Builder.status(status).withBody(response.body());
		response.headers().map().forEach((name, values) -> answer.withHeader(name, values));
		var report = VALIDATOR.validateResponse(response.request().uri().getPath(),
				Request.Method.valueOf(response.request().method()), answer.build());
		assertThat(report.getMessages()).isEmpty();
	}
}
