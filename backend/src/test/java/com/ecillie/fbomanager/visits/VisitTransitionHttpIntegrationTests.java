package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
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
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
class VisitTransitionHttpIntegrationTests {

	private static final String VISITS = "/api/v1/aircraft-visits";

	private static final String DEPARTURE = "{\"actualDepartureAt\": \"2026-05-02T12:00:00Z\"}";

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

	private Map<String, String> writer;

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
		this.writer = headersFor("DISPATCHER");
	}

	@Test
	void aVisitMarkedInboundIsAnsweredAgainToTheSameKey() throws Exception {
		String path = VISITS + "/" + create() + "/inbound";
		Map<String, String> headers = withKey(this.writer);

		HttpResponse<String> marked = post(headers, path, null);
		HttpResponse<String> replayed = post(headers, path, null);

		assertMatches(marked, 200);
		assertMatches(replayed, 200);
		assertThat(marked.headers().firstValue("Idempotency-Replayed")).isEmpty();
		assertThat(replayed.headers().firstValue("Idempotency-Replayed")).hasValue("true");
		assertThat(data(marked)).containsEntry("status", "INBOUND");
		assertThat(data(replayed)).isEqualTo(data(marked));
		assertStateConflict(post(withKey(this.writer), path, null), "INBOUND");
	}

	@Test
	void aVisitOnTheRampDeparts() throws Exception {
		String path = VISITS + "/" + onRamp() + "/departure";

		HttpResponse<String> departed = post(withKey(this.writer), path, DEPARTURE);

		assertMatches(departed, 200);
		assertThat(data(departed)).containsEntry("status", "DEPARTED").containsEntry("actualDepartureAt",
				"2026-05-02T12:00:00Z");
		assertStateConflict(post(withKey(this.writer), path, DEPARTURE), "DEPARTED");
	}

	@Test
	void aDepartureAtAnImpossibleTimeIsRefused() throws Exception {
		String path = VISITS + "/" + onRamp() + "/departure";
		String future = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();

		assertRefused(post(withKey(this.writer), path, "{\"actualDepartureAt\": \"2026-04-30T12:00:00Z\"}"), 422,
				"VISIT_TIME_ORDER_INVALID");
		assertRefused(post(withKey(this.writer), path, "{\"actualDepartureAt\": \"" + future + "\"}"), 422,
				"ACTUAL_TIME_IN_FUTURE");
		assertThat(status()).isEqualTo("ON_RAMP");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			{}                                                          | REQUEST_VALIDATION_FAILED
			{"actualDepartureAt": null}                                 | REQUEST_VALIDATION_FAILED
			{"actualDepartureAt": "2026-05-02T12:00:00"}                | REQUEST_VALIDATION_FAILED
			{"actualDepartureAt": 1}                                    | INVALID_REQUEST
			{"actualDepartureAt": "2026-05-02T12:00:00Z", "notes": "x"} | INVALID_REQUEST
			""")
	void anUnacceptableDepartureBodyIsRefused(String body, String code) throws Exception {
		String path = VISITS + "/" + onRamp() + "/departure";

		assertRefused(post(withKey(this.writer), path, body), 400, code);

		assertThat(status()).isEqualTo("ON_RAMP");
	}

	@ParameterizedTest
	@ValueSource(strings = {"{}", "{\"reason\": null}", "{\"reason\": \" \"}", "{\"reason\": \"Trip called off\"}"})
	void aVisitIsCancelledWithOrWithoutAReason(String body) throws Exception {
		HttpResponse<String> cancelled = post(withKey(this.writer), VISITS + "/" + create() + "/cancellation", body);

		assertMatches(cancelled, 200);
		assertThat(data(cancelled)).containsEntry("status", "CANCELLED");
	}

	@Test
	void aVisitIsCancelledWithoutABody() throws Exception {
		String path = VISITS + "/" + create() + "/cancellation";

		HttpResponse<String> cancelled = post(withKey(this.writer), path, null);

		assertMatches(cancelled, 200);
		assertThat(data(cancelled)).containsEntry("status", "CANCELLED");
		assertStateConflict(post(withKey(this.writer), path, null), "CANCELLED");
	}

	@Test
	void aCancellationReasonHoldsAtMost500Characters() throws Exception {
		String path = VISITS + "/" + create() + "/cancellation";

		HttpResponse<String> refused = post(withKey(this.writer), path, "{\"reason\": \"" + "x".repeat(501) + "\"}");

		assertRefused(refused, 400, "REQUEST_VALIDATION_FAILED");
		assertThat(JsonPath.<String>read(refused.body(), "$.error.fieldErrors[0].field")).isEqualTo("reason");
		assertThat(status()).isEqualTo("EXPECTED");
		// Surrounding space does not count towards the limit.
		assertMatches(post(withKey(this.writer), path, "{\"reason\": \" " + "x".repeat(500) + " \"}"), 200);
	}

	@ParameterizedTest
	@ValueSource(strings = {"inbound", "departure", "cancellation"})
	void aTransitionThatCannotBeMadeIsRefused(String transition) throws Exception {
		String path = VISITS + "/" + create() + "/" + transition;
		String body = transition.equals("departure") ? DEPARTURE : null;

		assertRefused(post(this.writer, path, body), 400, "IDEMPOTENCY_KEY_REQUIRED");
		assertRefused(post(withKey(headersFor("VIEWER")), path, body), 403, "CAPABILITY_REQUIRED");
		assertRefused(post(withKey(this.writer), VISITS + "/999999/" + transition, body), 404, "VISIT_NOT_FOUND");
		assertThat(status()).isEqualTo("EXPECTED");
	}

	private String create() throws Exception {
		HttpResponse<String> created = post(withKey(this.writer), VISITS, """
				{"tailNumber": "N1", "estimatedArrivalAt": "2026-05-01T12:00:00Z",
				 "estimatedDepartureAt": "2026-05-02T12:00:00Z", "notes": null}
				""");
		assertMatches(created, 201);
		return JsonPath.read(created.body(), "$.data.visitId");
	}

	// No route records an arrival here, so the row is changed directly.
	private String onRamp() throws Exception {
		String id = create();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp') ON CONFLICT DO NOTHING")
				.update();
		this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'RAMP', 'A1')
				ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql(
				"UPDATE aircraft_visits SET status = 'ON_RAMP', parking_spot_code = 'A1', actual_arrival_at = TIMESTAMPTZ '2026-05-01 12:00:00Z'")
				.update();
		return id;
	}

	private String status() {
		return this.jdbc.sql("SELECT status FROM aircraft_visits").query(String.class).single();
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

	// A null body sends none, and no Content-Type with it.
	private HttpResponse<String> post(Map<String, String> headers, String path, String body) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path));
		if (body == null) {
			request.POST(HttpRequest.BodyPublishers.noBody());
		} else {
			request.POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json");
		}
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, Object> data(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data");
	}

	private static void assertStateConflict(HttpResponse<String> response, String currentStatus) {
		assertRefused(response, 409, "VISIT_STATE_CONFLICT");
		assertThat(JsonPath.<String>read(response.body(), "$.error.details.currentStatus")).isEqualTo(currentStatus);
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var actual = SimpleResponse.Builder.status(status)
				.withContentType(response.headers().firstValue("Content-Type").orElse(null)).withBody(response.body());
		response.headers().map().forEach((name, values) -> actual.withHeader(name, values));
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(),
				Request.Method.valueOf(response.request().method()), actual.build()).getMessages()).as(response.body())
				.isEmpty();
	}
}
