package com.ecillie.fbomanager.parking;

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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
class ParkingAreaHttpIntegrationTests {

	private static final String AREAS = "/api/v1/parking-areas";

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
	void removeParking() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.writer = headersFor("ADMINISTRATOR");
	}

	@Test
	void areasAreCreatedReadAndReplaced() throws Exception {
		HttpResponse<String> created = post(this.writer, AREAS,
				json(fields("\" apron-1 \"", "null", "\" Main apron \"")));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(AREAS + "/APRON-1");
		assertThat(data(created)).containsEntry("code", "APRON-1").containsEntry("parentAreaCode", null)
				.containsEntry("name", "Main apron").containsEntry("notes", null).containsEntry("active", true)
				.containsEntry("open", true).containsEntry("children", List.of());

		create("ROW_A", "\"apron-1\"");
		create("STAND", "\"ROW_A\"");
		create("2ND", "null");

		HttpResponse<String> all = get(headersFor("VIEWER"), AREAS);
		assertMatches(all, 200);
		assertThat(JsonPath.<List<String>>read(all.body(), "$.data[*].code")).containsExactly("2ND", "APRON-1");
		assertThat(JsonPath.<String>read(all.body(), "$.data[1].children[0].children[0].code")).isEqualTo("STAND");

		HttpResponse<String> one = get(headersFor("VIEWER"), AREAS + "/row_a");
		assertMatches(one, 200);
		assertThat(data(one)).isEqualTo(JsonPath.read(all.body(), "$.data[1].children[0]"));

		Map<String, String> replacement = replacement("null", "\"Row B\"");
		replacement.put("notes", "\" Behind the hangar \"");
		HttpResponse<String> updated = put(this.writer, AREAS + "/row_a", json(replacement));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("code", "ROW_A").containsEntry("parentAreaCode", null)
				.containsEntry("name", "Row B").containsEntry("notes", "Behind the hangar")
				.containsEntry("active", true);
		assertThat(JsonPath.<List<String>>read(updated.body(), "$.data.children[*].code")).containsExactly("STAND");
	}

	@Test
	void anAreaIsDeactivatedWithOrWithoutAReasonAndActivated() throws Exception {
		create("A", "null");
		create("B", "\"A\"");
		String longest = "x".repeat(500);

		Map<String, String> reasons = new LinkedHashMap<>();
		reasons.put("", null);
		reasons.put("{}", null);
		reasons.put("{\"reason\": null}", null);
		reasons.put("{\"reason\": \" Resurfacing \"}", "Resurfacing");
		reasons.put("{\"reason\": \"" + longest + "\"}", longest);
		for (var sent : reasons.entrySet()) {
			HttpResponse<String> closed = post(this.writer, AREAS + "/a/deactivate", sent.getKey());
			assertMatches(closed, 200);
			assertThat(data(closed)).containsEntry("active", false).containsEntry("open", false);
			assertThat(JsonPath.<Boolean>read(closed.body(), "$.data.children[0].open")).isFalse();
			assertThat(auditedReason(closed)).isEqualTo(sent.getValue());

			HttpResponse<String> opened = post(this.writer, AREAS + "/a/activate", "");
			assertMatches(opened, 200);
			assertThat(data(opened)).containsEntry("active", true).containsEntry("open", true);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"{\"reason\": \" \"}", "{\"reason\": \"a\\u0000b\"}", "{\"reason\": \"a\\ud800b\"}",
			"TOO_LONG"})
	void anUnacceptableReasonIsRefused(String sent) throws Exception {
		create("A", "null");
		String body = sent.equals("TOO_LONG") ? "{\"reason\": \"" + "x".repeat(501) + "\"}" : sent;

		assertRefused(post(this.writer, AREAS + "/A/deactivate", body), 400, "REQUEST_VALIDATION_FAILED");

		assertThat(data(get(this.writer, AREAS + "/A"))).containsEntry("active", true);
	}

	@ParameterizedTest
	@ValueSource(strings = {"{", "[]", "{\"reason\": 1}", "{\"why\": \"x\"}"})
	void aMalformedDeactivationIsRefused(String body) throws Exception {
		create("A", "null");

		assertRefused(post(this.writer, AREAS + "/A/deactivate", body), 400, "INVALID_REQUEST");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			code           | null        | REQUEST_VALIDATION_FAILED
			code           | " "         | REQUEST_VALIDATION_FAILED
			code           | "-A"        | REQUEST_VALIDATION_FAILED
			code           | "A B"       | REQUEST_VALIDATION_FAILED
			code           | "\\ufb01"   | REQUEST_VALIDATION_FAILED
			parentAreaCode | " "         | REQUEST_VALIDATION_FAILED
			name           | null        | REQUEST_VALIDATION_FAILED
			name           | " "         | REQUEST_VALIDATION_FAILED
			name           | "a\\u0000b" | REQUEST_VALIDATION_FAILED
			name           | "a\\ud800b" | REQUEST_VALIDATION_FAILED
			notes          | " "         | REQUEST_VALIDATION_FAILED
			notes          | "a\\ud800b" | REQUEST_VALIDATION_FAILED
			name           | 1           | INVALID_REQUEST
			active         | false       | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fields("\"A\"", "null", "\"A\"");
		fields.put(field, value);

		assertRefused(post(this.writer, AREAS, json(fields)), 400, code);

		assertRefused(get(this.writer, AREAS + "/A"), 404, "PARKING_AREA_NOT_FOUND");
	}

	@Test
	void aMissingPropertyOrBodyIsRefused() throws Exception {
		for (String field : fields("\"A\"", "null", "\"A\"").keySet()) {
			Map<String, String> fields = fields("\"A\"", "null", "\"A\"");
			fields.remove(field);
			assertRefused(post(this.writer, AREAS, json(fields)), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", "[]")) {
			assertRefused(post(this.writer, AREAS, body), 400, "INVALID_REQUEST");
		}
		create("A", "null");
		// The code never changes, so a replacement holding one is refused.
		assertRefused(put(this.writer, AREAS + "/A", json(fields("\"B\"", "null", "\"A\""))), 400, "INVALID_REQUEST");
		assertRefused(put(this.writer, AREAS + "/A", "{}"), 400, "REQUEST_VALIDATION_FAILED");
	}

	@Test
	void aMissingAreaOrParentIsNotFound() throws Exception {
		for (String code : List.of("NONE", "%20", "-", "x".repeat(33))) {
			String path = AREAS + "/" + code;
			assertRefused(get(this.writer, path), 404, "PARKING_AREA_NOT_FOUND");
			assertRefused(put(this.writer, path, json(replacement("null", "\"A\""))), 404, "PARKING_AREA_NOT_FOUND");
			assertRefused(post(this.writer, path + "/deactivate", ""), 404, "PARKING_AREA_NOT_FOUND");
			assertRefused(post(this.writer, path + "/activate", ""), 404, "PARKING_AREA_NOT_FOUND");
		}
		assertRefused(post(this.writer, AREAS, json(fields("\"A\"", "\"NONE\"", "\"A\""))), 404,
				"PARKING_AREA_NOT_FOUND");
		create("A", "null");
		assertRefused(put(this.writer, AREAS + "/A", json(replacement("\"NONE\"", "\"A\""))), 404,
				"PARKING_AREA_NOT_FOUND");
	}

	@Test
	void aDuplicateCodeOrSiblingNameIsAConflict() throws Exception {
		create("A", "null");
		create("B", "null");

		assertRefused(post(this.writer, AREAS, json(fields("\"a\"", "null", "\"Other\""))), 409, "PARKING_CONFLICT");
		assertRefused(post(this.writer, AREAS, json(fields("\"C\"", "null", "\"a\""))), 409, "PARKING_CONFLICT");
		assertRefused(put(this.writer, AREAS + "/B", json(replacement("null", "\"A\""))), 409, "PARKING_CONFLICT");
	}

	@Test
	void anAreaWithAnOccupiedSpotCannotBeClosed() throws Exception {
		create("A", "null");
		create("SHUT", "null");
		assertMatches(post(this.writer, AREAS + "/SHUT/deactivate", ""), 200);
		occupiedSpot("S1", "A");

		for (HttpResponse<String> response : List.of(post(this.writer, AREAS + "/A/deactivate", ""),
				put(this.writer, AREAS + "/A", json(replacement("\"SHUT\"", "\"A\""))))) {
			assertRefused(response, 409, "PARKING_SPOT_OCCUPIED");
			assertThat(JsonPath.<String>read(response.body(), "$.error.details.parkingSpotCodes")).isEqualTo("S1");
		}
	}

	@Test
	void anAreaCannotBeItsOwnAncestor() throws Exception {
		assertRefused(post(this.writer, AREAS, json(fields("\"A\"", "\"A\"", "\"A\""))), 422, "PARKING_AREA_CYCLE");
		create("A", "null");
		create("B", "\"A\"");

		for (String parent : List.of("\"A\"", "\"B\"")) {
			assertRefused(put(this.writer, AREAS + "/A", json(replacement(parent, "\"A\""))), 422,
					"PARKING_AREA_CYCLE");
		}
	}

	@Test
	void aViewerCannotWrite() throws Exception {
		Map<String, String> viewer = headersFor("VIEWER");

		for (HttpResponse<String> response : List.of(post(viewer, AREAS, json(fields("\"A\"", "null", "\"A\""))),
				put(viewer, AREAS + "/A", json(replacement("null", "\"A\""))),
				post(viewer, AREAS + "/A/deactivate", ""), post(viewer, AREAS + "/A/activate", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
		Map<String, String> noToken = new HashMap<>(this.writer);
		noToken.remove("X-CSRF-Token");
		assertRefused(post(noToken, AREAS, json(fields("\"A\"", "null", "\"A\""))), 403, "CSRF_TOKEN_INVALID");
	}

	@ParameterizedTest
	@ValueSource(strings = {AREAS, AREAS + "/A"})
	void readingNeedsTheCapabilityAndASession(String path) throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void anAreaCannotBeDeleted() throws Exception {
		assertThat(send("DELETE", AREAS + "/A", this.writer, "").statusCode()).isEqualTo(405);
	}

	private void create(String code, String parent) throws Exception {
		assertMatches(post(this.writer, AREAS, json(fields("\"" + code + "\"", parent, "\"" + code + "\""))), 201);
	}

	private void occupiedSpot(String spotCode, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", spotCode).param("area", areaCode).update();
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
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES ('N1', :spot, 'ON_RAMP', CURRENT_TIMESTAMP)
				""").param("spot", spotCode).update();
	}

	private String auditedReason(HttpResponse<String> response) {
		return (String) this.jdbc.sql("SELECT reason FROM audit_events WHERE request_id = :request")
				.param("request", response.headers().firstValue("X-Request-Id").orElseThrow()).query().singleRow()
				.get("reason");
	}

	private static Map<String, String> replacement(String parent, String name) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("parentAreaCode", parent);
		fields.put("name", name);
		fields.put("notes", "null");
		return fields;
	}

	private static Map<String, String> fields(String code, String parent, String name) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("code", code);
		fields.putAll(replacement(parent, name));
		return fields;
	}

	private static String json(Map<String, String> fields) {
		return fields.entrySet().stream().map(field -> "\"" + field.getKey() + "\": " + field.getValue())
				.collect(Collectors.joining(", ", "{", "}"));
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

	private HttpResponse<String> get(Map<String, String> headers, String path) throws Exception {
		return send("GET", path, headers, "");
	}

	private HttpResponse<String> post(Map<String, String> headers, String path, String body) throws Exception {
		return send("POST", path, headers, body);
	}

	private HttpResponse<String> put(Map<String, String> headers, String path, String body) throws Exception {
		return send("PUT", path, headers, body);
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, String body)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path)).method(method,
				HttpRequest.BodyPublishers.ofString(body));
		if (!body.isEmpty() || method.equals("PUT")) {
			request.header("Content-Type", "application/json");
		}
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
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(),
				Request.Method.valueOf(response.request().method()), actual.build()).getMessages()).as(response.body())
				.isEmpty();
	}
}
