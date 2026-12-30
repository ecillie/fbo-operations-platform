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
class VisitParkingHttpIntegrationTests {

	private static final String VISITS = "/api/v1/aircraft-visits";

	private static final String ARRIVED_AT = "2026-05-01T12:00:00Z";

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

	// No spot is preferred until a test says so. C1 is out of service and D1 is in
	// a
	// closed area.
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
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL'),
				    ('N2', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp'), ('SHUT', 'Shut')").update();
		this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name)
				VALUES ('A1', 'RAMP', 'A1'), ('A2', 'RAMP', 'A2'), ('C1', 'RAMP', 'C1'), ('D1', 'SHUT', 'D1')
				""").update();
		this.jdbc.sql("UPDATE parking_spots SET operational_status = 'OUT_OF_SERVICE' WHERE spot_code = 'C1'").update();
		this.jdbc.sql("UPDATE parking_areas SET is_active = FALSE WHERE area_code = 'SHUT'").update();
		this.writer = headersFor("DISPATCHER");
	}

	@Test
	void anArrivalAndAMoveAreAnsweredAgainToTheSameKey() throws Exception {
		String visit = VISITS + "/" + inbound("N1");

		Map<String, Object> arrived = sentTwice(visit + "/arrival", arrival(" a1 "));
		assertThat(arrived).containsEntry("status", "ON_RAMP").containsEntry("parkingSpotCode", "A1")
				.containsEntry("actualArrivalAt", ARRIVED_AT);

		Map<String, Object> moved = sentTwice(visit + "/parking", parking("a2"));
		assertThat(moved).containsEntry("status", "ON_RAMP").containsEntry("parkingSpotCode", "A2");
	}

	@Test
	void aDepartureAndACancellationAreAnsweredAgainToTheSameKey() throws Exception {
		String parked = VISITS + "/" + onRamp("N1", "A1");
		assertThat(sentTwice(parked + "/departure", DEPARTURE)).containsEntry("status", "DEPARTED");

		String expected = VISITS + "/" + create("N2");
		assertThat(sentTwice(expected + "/cancellation", null)).containsEntry("status", "CANCELLED");
	}

	@ParameterizedTest
	@CsvSource({"arrival, A1, 409, PARKING_SPOT_OCCUPIED", "arrival, Z9, 404, PARKING_SPOT_NOT_FOUND",
			"arrival, C1, 422, PARKING_SPOT_OUT_OF_SERVICE", "arrival, D1, 422, PARKING_AREA_CLOSED",
			"parking, A1, 409, PARKING_SPOT_OCCUPIED", "parking, Z9, 404, PARKING_SPOT_NOT_FOUND",
			"parking, C1, 422, PARKING_SPOT_OUT_OF_SERVICE", "parking, D1, 422, PARKING_AREA_CLOSED"})
	void aSpotThatCannotBeTakenIsRefused(String route, String spot, int status, String code) throws Exception {
		onRamp("N1", "A1");
		String id = route.equals("arrival") ? inbound("N2") : onRamp("N2", "A2");
		String before = row(id);

		assertRefused(post(withKey(this.writer), VISITS + "/" + id + "/" + route, body(route, spot)), status, code);

		assertThat(row(id)).isEqualTo(before);
	}

	@ParameterizedTest
	@CsvSource({"arrival, ON_RAMP", "parking, INBOUND"})
	void aVisitInTheWrongStateIsRefused(String route, String currentStatus) throws Exception {
		String id = route.equals("arrival") ? onRamp("N1", "A1") : inbound("N1");
		String before = row(id);

		HttpResponse<String> refused = post(withKey(this.writer), VISITS + "/" + id + "/" + route, body(route, "A2"));

		assertRefused(refused, 409, "VISIT_STATE_CONFLICT");
		assertThat(JsonPath.<String>read(refused.body(), "$.error.details.currentStatus")).isEqualTo(currentStatus);
		assertThat(row(id)).isEqualTo(before);
	}

	@Test
	void anArrivalInTheFutureIsRefused() throws Exception {
		String id = inbound("N1");
		String before = row(id);

		assertRefused(post(withKey(this.writer), VISITS + "/" + id + "/arrival",
				arrival("A1").replace(ARRIVED_AT, "2999-01-01T00:00:00Z")), 422, "ACTUAL_TIME_IN_FUTURE");

		assertThat(row(id)).isEqualTo(before);
	}

	@ParameterizedTest
	@ValueSource(strings = {"arrival", "parking"})
	void passingOverAFreePreferredSpotNeedsAReason(String route) throws Exception {
		String id = route.equals("arrival") ? inbound("N1") : onRamp("N1", "A1");
		this.jdbc.sql("""
				INSERT INTO parking_spot_preferences (parking_spot_code, aircraft_category_code)
				VALUES ('A1', 'PISTON')
				""").update();
		String path = VISITS + "/" + id + "/" + route;
		String withReason = body(route, "A2").replace("}", ", \"overrideReason\": \"Fuel truck access\"}");

		assertRefused(post(withKey(this.writer), path, body(route, "A2")), 422, "PARKING_OVERRIDE_REASON_REQUIRED");
		HttpResponse<String> placed = post(withKey(this.writer), path, withReason);

		assertMatches(placed, 200);
		assertThat(data(placed)).containsEntry("parkingSpotCode", "A2");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			arrival | {"parkingSpotCode": "A1"}                                           | actualArrivalAt
			arrival | {"actualArrivalAt": "2026-05-01T12:00:00Z"}                         | parkingSpotCode
			arrival | {"actualArrivalAt": "2026-05-01T12:00:00Z", "parkingSpotCode": " "} | parkingSpotCode
			parking | {}                                                                  | parkingSpotCode
			parking | {"parkingSpotCode": "A/1"}                                          | parkingSpotCode
			""")
	void aMissingOrMalformedValueIsRefused(String route, String body, String field) throws Exception {
		assertFieldRefused(post(withKey(this.writer), VISITS + "/" + inbound("N1") + "/" + route, body), field);
	}

	@ParameterizedTest
	@ValueSource(strings = {"arrival", "parking"})
	void anOverrideReasonHoldsAtMost500Characters(String route) throws Exception {
		String id = route.equals("arrival") ? inbound("N1") : onRamp("N1", "A1");
		String path = VISITS + "/" + id + "/" + route;
		String longReason = body(route, "A2").replace("}", ", \"overrideReason\": \"" + "x".repeat(501) + "\"}");

		assertFieldRefused(post(withKey(this.writer), path, longReason), "overrideReason");
	}

	@ParameterizedTest
	@ValueSource(strings = {"arrival", "parking"})
	void aCommandWithoutAKeyOrPermissionOrVisitIsRefused(String route) throws Exception {
		String path = VISITS + "/" + inbound("N1") + "/" + route;
		String body = body(route, "A1");

		assertRefused(post(this.writer, path, body), 400, "IDEMPOTENCY_KEY_REQUIRED");
		assertRefused(post(withKey(headersFor("VIEWER")), path, body), 403, "CAPABILITY_REQUIRED");
		assertRefused(post(withKey(this.writer), VISITS + "/999999/" + route, body), 404, "VISIT_NOT_FOUND");
	}

	// Sends a command and then again with its key, and answers its data.
	private Map<String, Object> sentTwice(String path, String body) throws Exception {
		Map<String, String> headers = withKey(this.writer);

		HttpResponse<String> first = post(headers, path, body);
		HttpResponse<String> replayed = post(headers, path, body);

		assertMatches(first, 200);
		assertMatches(replayed, 200);
		assertThat(first.headers().firstValue("Idempotency-Replayed")).isEmpty();
		assertThat(replayed.headers().firstValue("Idempotency-Replayed")).hasValue("true");
		assertThat(data(replayed)).isEqualTo(data(first));
		return data(first);
	}

	private static String body(String route, String spot) {
		return route.equals("arrival") ? arrival(spot) : parking(spot);
	}

	private static String arrival(String spot) {
		return "{\"actualArrivalAt\": \"" + ARRIVED_AT + "\", \"parkingSpotCode\": \"" + spot + "\"}";
	}

	private static String parking(String spot) {
		return "{\"parkingSpotCode\": \"" + spot + "\"}";
	}

	private String create(String tailNumber) throws Exception {
		HttpResponse<String> created = post(withKey(this.writer), VISITS, """
				{"tailNumber": "%s", "estimatedArrivalAt": "2026-05-01T12:00:00Z",
				 "estimatedDepartureAt": "2026-05-02T12:00:00Z", "notes": null}
				""".formatted(tailNumber));
		assertMatches(created, 201);
		return JsonPath.read(created.body(), "$.data.visitId");
	}

	private String inbound(String tailNumber) throws Exception {
		String id = create(tailNumber);
		assertMatches(post(withKey(this.writer), VISITS + "/" + id + "/inbound", null), 200);
		return id;
	}

	private String onRamp(String tailNumber, String spot) throws Exception {
		String id = inbound(tailNumber);
		assertMatches(post(withKey(this.writer), VISITS + "/" + id + "/arrival", arrival(spot)), 200);
		return id;
	}

	private String row(String id) {
		return this.jdbc.sql("SELECT v::text FROM aircraft_visits v WHERE visit_id = :visit")
				.param("visit", Long.parseLong(id)).query(String.class).single();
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

	private static void assertFieldRefused(HttpResponse<String> response, String field) {
		assertRefused(response, 400, "REQUEST_VALIDATION_FAILED");
		assertThat(JsonPath.<String>read(response.body(), "$.error.fieldErrors[0].field")).isEqualTo(field);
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
