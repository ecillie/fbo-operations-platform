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
class ParkingSpotHttpIntegrationTests {

	private static final String SPOTS = "/api/v1/parking-spots";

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
	void seedAreas() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		area("APRON", null, true);
		area("ROW", "APRON", true);
		area("SHUT", null, false);
		this.writer = headersFor("ADMINISTRATOR");
	}

	@Test
	void spotsAreCreatedReadAndReplaced() throws Exception {
		HttpResponse<String> created = post(this.writer, SPOTS,
				json(fields("\" a1 \"", "\"apron\"", "\" Stand one \"")));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(SPOTS + "/A1");
		assertThat(data(created)).containsEntry("code", "A1").containsEntry("areaCode", "APRON")
				.containsEntry("name", "Stand one").containsEntry("notes", null)
				.containsEntry("operationalStatus", "AVAILABLE").containsEntry("occupied", false)
				.containsEntry("available", true).containsEntry("preference", null);

		HttpResponse<String> read = get(headersFor("VIEWER"), SPOTS + "/a1");
		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));

		Map<String, String> replacement = replacement("\"row\"", "\"Stand two\"");
		replacement.put("notes", "\" Behind the hangar \"");
		HttpResponse<String> updated = put(this.writer, SPOTS + "/a1", json(replacement));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("code", "A1").containsEntry("areaCode", "ROW")
				.containsEntry("name", "Stand two").containsEntry("notes", "Behind the hangar");
	}

	@Test
	void aSpotIsTakenOutOfServiceWithOrWithoutAReasonAndReturned() throws Exception {
		create("A1", "APRON");
		String longest = "x".repeat(500);

		Map<String, String> reasons = new LinkedHashMap<>();
		reasons.put("", null);
		reasons.put("{}", null);
		reasons.put("{\"reason\": null}", null);
		reasons.put("{\"reason\": \" Resurfacing \"}", "Resurfacing");
		reasons.put("{\"reason\": \"" + longest + "\"}", longest);
		for (var sent : reasons.entrySet()) {
			HttpResponse<String> out = post(this.writer, SPOTS + "/a1/take-out-of-service", sent.getKey());
			assertMatches(out, 200);
			assertThat(data(out)).containsEntry("operationalStatus", "OUT_OF_SERVICE").containsEntry("available",
					false);
			assertThat(auditedReason(out)).isEqualTo(sent.getValue());

			// A replacement keeps the status.
			HttpResponse<String> updated = put(this.writer, SPOTS + "/A1", json(replacement("\"APRON\"", "\"A1\"")));
			assertMatches(updated, 200);
			assertThat(data(updated)).containsEntry("operationalStatus", "OUT_OF_SERVICE");

			HttpResponse<String> returned = post(this.writer, SPOTS + "/A1/return-to-service", "");
			assertMatches(returned, 200);
			assertThat(data(returned)).containsEntry("operationalStatus", "AVAILABLE").containsEntry("available", true);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"{\"reason\": \" \"}", "{\"reason\": \"a\\u0000b\"}", "TOO_LONG"})
	void anUnacceptableReasonIsRefused(String sent) throws Exception {
		create("A1", "APRON");
		String body = sent.equals("TOO_LONG") ? "{\"reason\": \"" + "x".repeat(501) + "\"}" : sent;

		assertRefused(post(this.writer, SPOTS + "/A1/take-out-of-service", body), 400, "REQUEST_VALIDATION_FAILED");

		assertThat(data(get(this.writer, SPOTS + "/A1"))).containsEntry("operationalStatus", "AVAILABLE");
	}

	@ParameterizedTest
	@ValueSource(strings = {"{", "[]", "{\"reason\": 1}", "{\"why\": \"x\"}"})
	void aMalformedTakeOutIsRefused(String body) throws Exception {
		create("A1", "APRON");

		assertRefused(post(this.writer, SPOTS + "/A1/take-out-of-service", body), 400, "INVALID_REQUEST");
	}

	@Test
	void theListIsFilteredSortedAndPaged() throws Exception {
		create("A1", "APRON");
		create("B1", "ROW");
		create("B2", "ROW");
		create("C1", "SHUT");
		occupy("B1");
		assertMatches(post(this.writer, SPOTS + "/B2/take-out-of-service", ""), 200);

		assertListed("", "A1", "B1", "B2", "C1");
		assertListed("?areaCode=apron", "A1", "B1", "B2");
		assertListed("?areaCode=ROW", "B1", "B2");
		assertListed("?operationalStatus=OUT_OF_SERVICE", "B2");
		assertListed("?operationalStatus=AVAILABLE", "A1", "B1", "C1");
		assertListed("?occupied=true", "B1");
		assertListed("?occupied=false", "A1", "B2", "C1");
		assertListed("?available=true", "A1");
		assertListed("?available=false", "B1", "B2", "C1");
		assertListed("?areaCode=ROW&occupied=false&available=false", "B2");
		assertListed("?sort=spotCode,desc", "C1", "B2", "B1", "A1");
		assertListed("?sort=name,desc&sort=spotCode,asc", "C1", "B2", "B1", "A1");
		assertListed("?sort=areaCode,desc", "C1", "B1", "B2", "A1");
		assertListed("?sort=operationalStatus,desc", "B2", "A1", "B1", "C1");

		HttpResponse<String> all = get(headersFor("VIEWER"), SPOTS);
		assertThat(JsonPath.<List<Boolean>>read(all.body(), "$.data[*].occupied")).containsExactly(false, true, false,
				false);
		assertThat(JsonPath.<List<Boolean>>read(all.body(), "$.data[*].available")).containsExactly(true, false, false,
				false);

		HttpResponse<String> second = get(this.writer, SPOTS + "?size=3&page=1");
		assertMatches(second, 200);
		assertThat(JsonPath.<List<String>>read(second.body(), "$.data[*].code")).containsExactly("C1");
		assertThat(JsonPath.<Map<String, Object>>read(second.body(), "$.page")).containsEntry("number", 1)
				.containsEntry("size", 3).containsEntry("totalElements", 4).containsEntry("totalPages", 2)
				.containsEntry("sort", List.of("spotCode,asc"));
	}

	@Test
	void preferredSpotsComeStrongestFirstAndNameTheRanksSource() throws Exception {
		create("A1", "APRON");
		create("B1", "ROW");
		create("B2", "ROW");
		create("C1", "SHUT");
		this.jdbc.sql("""
				INSERT INTO parking_area_preferences (parking_area_code, aircraft_category_code, preference_rank)
				VALUES ('APRON', 'PISTON', 3)
				""").update();
		this.jdbc.sql("""
				INSERT INTO parking_spot_preferences (parking_spot_code, aircraft_category_code, preference_rank)
				VALUES ('B2', 'PISTON', 1)
				""").update();

		HttpResponse<String> preferred = get(headersFor("VIEWER"), SPOTS + "?preferredForCategory=piston");

		assertMatches(preferred, 200);
		assertThat(JsonPath.<List<String>>read(preferred.body(), "$.data[*].code")).containsExactly("B2", "A1", "B1");
		assertThat(JsonPath.<List<Map<String, Object>>>read(preferred.body(), "$.data[*].preference")).containsExactly(
				Map.of("rank", 1, "source", "SPOT", "sourceCode", "B2"),
				Map.of("rank", 3, "source", "AREA", "sourceCode", "APRON"),
				Map.of("rank", 3, "source", "AREA", "sourceCode", "APRON"));
		assertListed("?preferredForCategory=NOTHING_RANKS_IT");
		assertRefused(get(this.writer, SPOTS + "?preferredForCategory=PISTON&sort=spotCode,asc"), 400, "INVALID_QUERY");
	}

	@ParameterizedTest
	@ValueSource(strings = {"unknown=1", "page=-1", "size=101", "page=2147483647&size=100", "sort=notes,asc",
			"sort=name", "sort=name,asc&sort=areaCode,asc", "sort=name,asc&sort=spotCode,desc",
			"operationalStatus=open", "occupied=yes", "available=TRUE", "available=true&available=false",
			"areaCode=APRON&areaCode=ROW", "preferredForCategory=1", "areaCode=%20"})
	void anUnacceptableQueryIsRefused(String query) throws Exception {
		assertRefused(get(this.writer, SPOTS + "?" + query), 400, "INVALID_QUERY");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			code              | null        | REQUEST_VALIDATION_FAILED
			code              | " "         | REQUEST_VALIDATION_FAILED
			code              | "-A"        | REQUEST_VALIDATION_FAILED
			code              | "\\ufb01"   | REQUEST_VALIDATION_FAILED
			areaCode          | null        | REQUEST_VALIDATION_FAILED
			areaCode          | "A B"       | REQUEST_VALIDATION_FAILED
			name              | " "         | REQUEST_VALIDATION_FAILED
			name              | "a\\u0000b" | REQUEST_VALIDATION_FAILED
			notes             | " "         | REQUEST_VALIDATION_FAILED
			name              | 1           | INVALID_REQUEST
			operationalStatus | "AVAILABLE" | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fields("\"A1\"", "\"APRON\"", "\"A1\"");
		fields.put(field, value);

		assertRefused(post(this.writer, SPOTS, json(fields)), 400, code);

		assertRefused(get(this.writer, SPOTS + "/A1"), 404, "PARKING_SPOT_NOT_FOUND");
	}

	@Test
	void aMissingPropertyOrBodyIsRefused() throws Exception {
		for (String field : fields("\"A1\"", "\"APRON\"", "\"A1\"").keySet()) {
			Map<String, String> fields = fields("\"A1\"", "\"APRON\"", "\"A1\"");
			fields.remove(field);
			assertRefused(post(this.writer, SPOTS, json(fields)), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", "[]")) {
			assertRefused(post(this.writer, SPOTS, body), 400, "INVALID_REQUEST");
		}
		create("A1", "APRON");
		// The code and the status are not replaced, so a body holding one is refused.
		assertRefused(put(this.writer, SPOTS + "/A1", json(fields("\"B\"", "\"APRON\"", "\"A1\""))), 400,
				"INVALID_REQUEST");
		assertRefused(put(this.writer, SPOTS + "/A1",
				"{\"areaCode\": \"APRON\", \"name\": \"A1\", \"notes\": null, \"operationalStatus\": \"AVAILABLE\"}"),
				400, "INVALID_REQUEST");
		assertRefused(put(this.writer, SPOTS + "/A1", "{}"), 400, "REQUEST_VALIDATION_FAILED");
	}

	@Test
	void aMissingSpotOrAreaIsNotFound() throws Exception {
		for (String code : List.of("NONE", "%20", "-", "x".repeat(33))) {
			String path = SPOTS + "/" + code;
			assertRefused(get(this.writer, path), 404, "PARKING_SPOT_NOT_FOUND");
			assertRefused(put(this.writer, path, json(replacement("\"APRON\"", "\"A\""))), 404,
					"PARKING_SPOT_NOT_FOUND");
			assertRefused(post(this.writer, path + "/take-out-of-service", ""), 404, "PARKING_SPOT_NOT_FOUND");
			assertRefused(post(this.writer, path + "/return-to-service", ""), 404, "PARKING_SPOT_NOT_FOUND");
		}
		for (String area : List.of("NONE", "-")) {
			assertRefused(get(this.writer, SPOTS + "?areaCode=" + area), 404, "PARKING_AREA_NOT_FOUND");
		}
		assertRefused(post(this.writer, SPOTS, json(fields("\"A1\"", "\"NONE\"", "\"A1\""))), 404,
				"PARKING_AREA_NOT_FOUND");
		create("A1", "APRON");
		assertRefused(put(this.writer, SPOTS + "/A1", json(replacement("\"NONE\"", "\"A1\""))), 404,
				"PARKING_AREA_NOT_FOUND");
	}

	@Test
	void aDuplicateCodeOrNameAndAnOccupiedSpotAreConflicts() throws Exception {
		create("A1", "APRON");
		create("A2", "APRON");

		assertRefused(post(this.writer, SPOTS, json(fields("\"a1\"", "\"APRON\"", "\"Other\""))), 409,
				"PARKING_CONFLICT");
		assertRefused(post(this.writer, SPOTS, json(fields("\"A3\"", "\"APRON\"", "\"a1\""))), 409, "PARKING_CONFLICT");
		assertRefused(put(this.writer, SPOTS + "/A2", json(replacement("\"APRON\"", "\"A1\""))), 409,
				"PARKING_CONFLICT");

		occupy("A1");
		for (HttpResponse<String> response : List.of(post(this.writer, SPOTS + "/A1/take-out-of-service", ""),
				put(this.writer, SPOTS + "/A1", json(replacement("\"SHUT\"", "\"A1\""))))) {
			assertRefused(response, 409, "PARKING_SPOT_OCCUPIED");
			assertThat(JsonPath.<String>read(response.body(), "$.error.details.parkingSpotCode")).isEqualTo("A1");
		}
	}

	@Test
	void aChangeTheDatabaseRefusesAsAgainstARuleIsUnprocessable() throws Exception {
		assertMatches(post(this.writer, SPOTS, json(fields("\"A1\"", "\"APRON\"", "\"Refused\""))), 201);
		// No request the API accepts breaks a rule of the schema, so the test adds one.
		this.jdbc.sql("ALTER TABLE parking_spots ADD CONSTRAINT test_rule CHECK (name <> 'Refused') NOT VALID")
				.update();
		try {
			for (HttpResponse<String> response : List.of(
					post(this.writer, SPOTS, json(fields("\"A2\"", "\"ROW\"", "\"Refused\""))),
					put(this.writer, SPOTS + "/A1", json(replacement("\"APRON\"", "\"Refused\""))),
					post(this.writer, SPOTS + "/A1/take-out-of-service", ""),
					post(this.writer, SPOTS + "/A1/return-to-service", ""))) {
				assertRefused(response, 422, "DOMAIN_RULE_VIOLATION");
			}
		} finally {
			this.jdbc.sql("ALTER TABLE parking_spots DROP CONSTRAINT test_rule").update();
		}
	}

	@Test
	void aViewerCannotWrite() throws Exception {
		Map<String, String> viewer = headersFor("VIEWER");

		for (HttpResponse<String> response : List.of(post(viewer, SPOTS, json(fields("\"A1\"", "\"APRON\"", "\"A1\""))),
				put(viewer, SPOTS + "/A1", json(replacement("\"APRON\"", "\"A1\""))),
				post(viewer, SPOTS + "/A1/take-out-of-service", ""),
				post(viewer, SPOTS + "/A1/return-to-service", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
		Map<String, String> noToken = new HashMap<>(this.writer);
		noToken.remove("X-CSRF-Token");
		assertRefused(post(noToken, SPOTS, json(fields("\"A1\"", "\"APRON\"", "\"A1\""))), 403, "CSRF_TOKEN_INVALID");
	}

	@ParameterizedTest
	@ValueSource(strings = {SPOTS, SPOTS + "/A1"})
	void readingNeedsTheCapabilityAndASession(String path) throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void aSpotCannotBeDeleted() throws Exception {
		assertThat(send("DELETE", SPOTS + "/A1", this.writer, "").statusCode()).isEqualTo(405);
	}

	private void area(String code, String parent, boolean active) {
		this.jdbc.sql("""
				INSERT INTO parking_areas (area_code, parent_area_code, name, is_active)
				VALUES (:code, :parent, :code, :active)
				""").param("code", code).param("parent", parent).param("active", active).update();
	}

	private void create(String code, String areaCode) throws Exception {
		assertMatches(
				post(this.writer, SPOTS, json(fields("\"" + code + "\"", "\"" + areaCode + "\"", "\"" + code + "\""))),
				201);
	}

	private void occupy(String spotCode) {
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

	private void assertListed(String query, String... codes) throws Exception {
		HttpResponse<String> listed = get(this.writer, SPOTS + query);
		assertMatches(listed, 200);
		assertThat(JsonPath.<List<String>>read(listed.body(), "$.data[*].code")).as(query).containsExactly(codes);
	}

	private String auditedReason(HttpResponse<String> response) {
		return (String) this.jdbc.sql("SELECT reason FROM audit_events WHERE request_id = :request")
				.param("request", response.headers().firstValue("X-Request-Id").orElseThrow()).query().singleRow()
				.get("reason");
	}

	private static Map<String, String> replacement(String areaCode, String name) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("areaCode", areaCode);
		fields.put("name", name);
		fields.put("notes", "null");
		return fields;
	}

	private static Map<String, String> fields(String code, String areaCode, String name) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("code", code);
		fields.putAll(replacement(areaCode, name));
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
