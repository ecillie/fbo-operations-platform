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
import java.util.List;
import java.util.Map;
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
class ParkingPreferenceHttpIntegrationTests {

	private static final String AREA = "/api/v1/parking-areas/APRON/preferences";

	private static final String SPOT = "/api/v1/parking-spots/A1/preferences";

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
		this.jdbc.sql("TRUNCATE parking_areas CASCADE").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('APRON', 'Apron')").update();
		this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'APRON', 'A1')
				""").update();
		this.writer = headersFor("ADMINISTRATOR");
	}

	@ParameterizedTest
	@CsvSource({AREA + ",areaCode,APRON", SPOT + ",spotCode,A1"})
	void preferencesAreSavedListedByRankAndRemoved(String path, String ownerField, String owner) throws Exception {
		HttpResponse<String> empty = get(headersFor("VIEWER"), path);
		assertMatches(empty, 200);
		assertThat(JsonPath.<List<Object>>read(empty.body(), "$.data")).isEmpty();

		HttpResponse<String> created = put(this.writer, path + "/jet", "{\"rank\": 1}");
		assertMatches(created, 200);
		assertThat(JsonPath.<Map<String, Object>>read(created.body(), "$.data")).containsEntry(ownerField, owner)
				.containsEntry("categoryCode", "JET").containsEntry("rank", 1).containsKeys("createdAt", "updatedAt");

		HttpResponse<String> changed = put(this.writer, path + "/JET", "{\"rank\": 32767}");
		assertMatches(changed, 200);
		assertThat(JsonPath.<Integer>read(changed.body(), "$.data.rank")).isEqualTo(32767);
		assertMatches(put(this.writer, path + "/PISTON", "{\"rank\": 2}"), 200);

		// JET comes first by code and by age, so only the rank puts it last.
		HttpResponse<String> listed = get(headersFor("VIEWER"), path);
		assertMatches(listed, 200);
		assertThat(JsonPath.<List<String>>read(listed.body(), "$.data[*].categoryCode")).containsExactly("PISTON",
				"JET");
		assertThat(JsonPath.<List<Integer>>read(listed.body(), "$.data[*].rank")).containsExactly(2, 32767);

		HttpResponse<String> removed = delete(this.writer, path + "/piston");
		assertMatches(removed, 204);
		assertThat(removed.body()).isEmpty();
		assertRefused(delete(this.writer, path + "/PISTON"), 404, "PARKING_PREFERENCE_NOT_FOUND");
		assertThat(JsonPath.<List<String>>read(get(this.writer, path).body(), "$.data[*].categoryCode"))
				.containsExactly("JET");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			{}                        | REQUEST_VALIDATION_FAILED
			{"rank": null}            | REQUEST_VALIDATION_FAILED
			{"rank": 0}               | REQUEST_VALIDATION_FAILED
			{"rank": -1}              | REQUEST_VALIDATION_FAILED
			{"rank": 32768}           | REQUEST_VALIDATION_FAILED
			{"rank": 4294967297}      | REQUEST_VALIDATION_FAILED
			{"rank": "1"}             | INVALID_REQUEST
			{"rank": 1.5}             | INVALID_REQUEST
			{"rank": true}            | INVALID_REQUEST
			{"rank": 1, "other": 1}   | INVALID_REQUEST
			[]                        | INVALID_REQUEST
			{                         | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String body, String code) throws Exception {
		for (String path : List.of(AREA, SPOT)) {
			assertRefused(put(this.writer, path + "/PISTON", body), 400, code);
			assertThat(JsonPath.<List<Object>>read(get(this.writer, path).body(), "$.data")).isEmpty();
		}
	}

	@Test
	void anAbsentBodyIsRefused() throws Exception {
		assertRefused(put(this.writer, AREA + "/PISTON", ""), 400, "INVALID_REQUEST");
		assertRefused(put(this.writer, SPOT + "/PISTON", ""), 400, "INVALID_REQUEST");
	}

	@ParameterizedTest
	@ValueSource(strings = {"NONE", "%20", "-", "A23456789012345678901234567890123"})
	void aMissingAreaOrSpotIsNotFound(String code) throws Exception {
		String area = "/api/v1/parking-areas/" + code + "/preferences";
		String spot = "/api/v1/parking-spots/" + code + "/preferences";

		assertRefused(get(this.writer, area), 404, "PARKING_AREA_NOT_FOUND");
		assertRefused(put(this.writer, area + "/PISTON", "{\"rank\": 1}"), 404, "PARKING_AREA_NOT_FOUND");
		assertRefused(delete(this.writer, area + "/PISTON"), 404, "PARKING_PREFERENCE_NOT_FOUND");
		assertRefused(get(this.writer, spot), 404, "PARKING_SPOT_NOT_FOUND");
		assertRefused(put(this.writer, spot + "/PISTON", "{\"rank\": 1}"), 404, "PARKING_SPOT_NOT_FOUND");
		assertRefused(delete(this.writer, spot + "/PISTON"), 404, "PARKING_PREFERENCE_NOT_FOUND");
	}

	@ParameterizedTest
	@ValueSource(strings = {"NONE", "%20", "1", "A-B"})
	void aMissingCategoryIsNotFound(String category) throws Exception {
		for (String path : List.of(AREA, SPOT)) {
			assertRefused(put(this.writer, path + "/" + category, "{\"rank\": 1}"), 404, "AIRCRAFT_CATEGORY_NOT_FOUND");
			assertRefused(delete(this.writer, path + "/" + category), 404, "PARKING_PREFERENCE_NOT_FOUND");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {AREA, SPOT})
	void writingNeedsTheCapabilityTheTokenAndTheOrigin(String path) throws Exception {
		assertMatches(put(this.writer, path + "/PISTON", "{\"rank\": 1}"), 200);
		Map<String, String> noToken = new HashMap<>(this.writer);
		noToken.remove("X-CSRF-Token");
		Map<String, String> noOrigin = new HashMap<>(this.writer);
		noOrigin.remove("Origin");
		Map<String, String> foreign = new HashMap<>(this.writer);
		foreign.put("Origin", "https://evil.example");
		Map<Map<String, String>, String> refused = Map.of(headersFor("VIEWER"), "CAPABILITY_REQUIRED", noToken,
				"CSRF_TOKEN_INVALID", noOrigin, "CSRF_ORIGIN_DENIED", foreign, "CORS_ORIGIN_DENIED");

		for (var sent : refused.entrySet()) {
			assertRefused(put(sent.getKey(), path + "/PISTON", "{\"rank\": 2}"), 403, sent.getValue());
			assertRefused(delete(sent.getKey(), path + "/PISTON"), 403, sent.getValue());
		}

		assertThat(JsonPath.<List<Integer>>read(get(this.writer, path).body(), "$.data[*].rank")).containsExactly(1);
	}

	@ParameterizedTest
	@ValueSource(strings = {AREA, SPOT})
	void readingNeedsTheCapabilityAndASession(String path) throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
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

	private HttpResponse<String> put(Map<String, String> headers, String path, String body) throws Exception {
		return send("PUT", path, headers, body);
	}

	private HttpResponse<String> delete(Map<String, String> headers, String path) throws Exception {
		return send("DELETE", path, headers, "");
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, String body)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path)).method(method,
				HttpRequest.BodyPublishers.ofString(body));
		if (method.equals("PUT")) {
			request.header("Content-Type", "application/json");
		}
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var actual = SimpleResponse.Builder.status(status);
		response.headers().firstValue("Content-Type").ifPresent(actual::withContentType);
		if (!response.body().isEmpty()) {
			actual.withBody(response.body());
		}
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(),
				Request.Method.valueOf(response.request().method()), actual.build()).getMessages()).as(response.body())
				.isEmpty();
	}
}
