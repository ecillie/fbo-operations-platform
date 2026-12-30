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
import java.util.stream.Collectors;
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
class VisitWriteHttpIntegrationTests {

	private static final String VISITS = "/api/v1/aircraft-visits";

	private static final String ARRIVAL = "\"2026-05-01T12:00:00Z\"";

	private static final String DEPARTURE = "\"2026-05-02T12:00:00Z\"";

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
	void aCreatedVisitIsAnsweredAgainToTheSameKey() throws Exception {
		Map<String, String> fields = visit("\" n1 \"");
		fields.put("notes", "\" Tie down \"");
		Map<String, String> headers = withKey(this.writer);

		HttpResponse<String> created = post(headers, json(fields));
		HttpResponse<String> replayed = post(headers, json(fields));

		assertMatches(created, 201);
		assertMatches(replayed, 201);
		String id = JsonPath.read(created.body(), "$.data.visitId");
		for (HttpResponse<String> response : new HttpResponse[]{created, replayed}) {
			assertThat(response.headers().firstValue("Location")).hasValue(VISITS + "/" + id);
		}
		assertThat(created.headers().firstValue("Idempotency-Replayed")).isEmpty();
		assertThat(replayed.headers().firstValue("Idempotency-Replayed")).hasValue("true");
		assertThat(data(created)).containsEntry("tailNumber", "N1").containsEntry("status", "EXPECTED")
				.containsEntry("parkingSpotCode", null).containsEntry("estimatedArrivalAt", "2026-05-01T12:00:00Z")
				.containsEntry("estimatedDepartureAt", "2026-05-02T12:00:00Z").containsEntry("notes", "Tie down");
		assertThat(data(replayed)).isEqualTo(data(created));
		assertThat(visitCount()).isOne();

		fields.put("notes", "null");
		assertRefused(post(headers, json(fields)), 409, "IDEMPOTENCY_KEY_REUSED");
	}

	@Test
	void creatingWithoutAUsableKeyIsRefused() throws Exception {
		assertRefused(post(this.writer, json(visit("\"N1\""))), 400, "IDEMPOTENCY_KEY_REQUIRED");
		Map<String, String> headers = withKey(this.writer);
		headers.put("Idempotency-Key", "short");
		assertRefused(post(headers, json(visit("\"N1\""))), 400, "INVALID_IDEMPOTENCY_KEY");
		assertThat(visitCount()).isZero();
	}

	@Test
	void aVisitThatCannotBeCreatedIsRefused() throws Exception {
		assertRefused(post(withKey(this.writer), json(visit("\"N404\""))), 404, "AIRCRAFT_NOT_FOUND");

		Map<String, String> reversed = visit("\"N1\"");
		reversed.put("estimatedArrivalAt", DEPARTURE);
		reversed.put("estimatedDepartureAt", ARRIVAL);
		assertRefused(post(withKey(this.writer), json(reversed)), 422, "VISIT_TIME_ORDER_INVALID");

		this.jdbc.sql("UPDATE aircraft SET is_active = FALSE").update();
		assertRefused(post(withKey(this.writer), json(visit("\"N1\""))), 422, "AIRCRAFT_INACTIVE");
		assertThat(visitCount()).isZero();

		this.jdbc.sql("UPDATE aircraft SET is_active = TRUE").update();
		create();
		assertRefused(post(withKey(this.writer), json(visit("\"N1\""))), 409, "AIRCRAFT_ALREADY_ACTIVE");
		assertThat(visitCount()).isOne();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			tailNumber           | null                   | REQUEST_VALIDATION_FAILED
			tailNumber           | "-"                    | REQUEST_VALIDATION_FAILED
			estimatedArrivalAt   | null                   | REQUEST_VALIDATION_FAILED
			estimatedDepartureAt | "2026-05-02T12:00:00"  | REQUEST_VALIDATION_FAILED
			notes                | " "                    | REQUEST_VALIDATION_FAILED
			notes                | 1                      | INVALID_REQUEST
			status               | "INBOUND"              | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = visit("\"N1\"");
		fields.put(field, value);

		assertRefused(post(withKey(this.writer), json(fields)), 400, code);

		assertThat(visitCount()).isZero();
	}

	@Test
	void anUpdateReplacesTheEstimatedTimesAndTheNotes() throws Exception {
		String path = VISITS + "/" + create();
		Map<String, String> fields = replacement();
		fields.put("estimatedArrivalAt", "\"2026-05-03T12:00:00Z\"");
		fields.put("estimatedDepartureAt", "\"2026-05-04T12:00:00Z\"");
		fields.put("notes", "\"Late\"");

		HttpResponse<String> updated = put(this.writer, path, json(fields));

		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("tailNumber", "N1").containsEntry("status", "EXPECTED")
				.containsEntry("estimatedArrivalAt", "2026-05-03T12:00:00Z")
				.containsEntry("estimatedDepartureAt", "2026-05-04T12:00:00Z").containsEntry("notes", "Late");

		HttpResponse<String> cleared = put(this.writer, path, json(replacement()));
		assertMatches(cleared, 200);
		assertThat(data(cleared)).containsEntry("notes", null);
	}

	@ParameterizedTest
	@ValueSource(strings = {"estimatedArrivalAt", "estimatedDepartureAt", "notes"})
	void anUpdateNeedsEveryProperty(String field) throws Exception {
		String path = VISITS + "/" + create();
		Map<String, String> fields = replacement();
		fields.remove(field);

		assertRefused(put(this.writer, path, json(fields)), 400, "REQUEST_VALIDATION_FAILED");
	}

	@Test
	void anUpdateThatCannotBeSavedIsRefused() throws Exception {
		String path = VISITS + "/" + create();
		Map<String, String> reversed = replacement();
		reversed.put("estimatedArrivalAt", DEPARTURE);
		reversed.put("estimatedDepartureAt", ARRIVAL);
		assertRefused(put(this.writer, path, json(reversed)), 422, "VISIT_TIME_ORDER_INVALID");
		Map<String, String> blank = replacement();
		blank.put("notes", "\" \"");
		assertRefused(put(this.writer, path, json(blank)), 400, "REQUEST_VALIDATION_FAILED");
		Map<String, String> more = replacement();
		more.put("tailNumber", "\"N1\"");
		assertRefused(put(this.writer, path, json(more)), 400, "INVALID_REQUEST");
		assertRefused(put(this.writer, VISITS + "/999999", json(replacement())), 404, "VISIT_NOT_FOUND");

		this.jdbc.sql("UPDATE aircraft_visits SET status = 'CANCELLED'").update();
		assertRefused(put(this.writer, path, json(replacement())), 409, "VISIT_STATE_CONFLICT");
	}

	@Test
	void writingNeedsTheCapability() throws Exception {
		String path = VISITS + "/" + create();
		Map<String, String> viewer = headersFor("VIEWER");

		assertRefused(post(withKey(viewer), json(visit("\"N1\""))), 403, "CAPABILITY_REQUIRED");
		assertRefused(put(viewer, path, json(replacement())), 403, "CAPABILITY_REQUIRED");
	}

	private String create() throws Exception {
		HttpResponse<String> created = post(withKey(this.writer), json(visit("\"N1\"")));
		assertMatches(created, 201);
		return JsonPath.read(created.body(), "$.data.visitId");
	}

	private int visitCount() {
		return this.jdbc.sql("SELECT count(*) FROM aircraft_visits").query(Integer.class).single();
	}

	private static Map<String, String> visit(String tailNumber) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("tailNumber", tailNumber);
		fields.putAll(replacement());
		return fields;
	}

	private static Map<String, String> replacement() {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("estimatedArrivalAt", ARRIVAL);
		fields.put("estimatedDepartureAt", DEPARTURE);
		fields.put("notes", "null");
		return fields;
	}

	private static String json(Map<String, String> fields) {
		return fields.entrySet().stream().map(field -> "\"" + field.getKey() + "\": " + field.getValue())
				.collect(Collectors.joining(", ", "{", "}"));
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

	private HttpResponse<String> post(Map<String, String> headers, String body) throws Exception {
		return send("POST", VISITS, headers, body);
	}

	private HttpResponse<String> put(Map<String, String> headers, String path, String body) throws Exception {
		return send("PUT", path, headers, body);
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, String body)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path))
				.method(method, HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json");
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, Object> data(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data");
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
