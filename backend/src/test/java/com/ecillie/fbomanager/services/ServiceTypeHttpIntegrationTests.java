package com.ecillie.fbomanager.services;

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
class ServiceTypeHttpIntegrationTests {

	private static final String TYPES = "/api/v1/service-types";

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

	// The reference data seeds other types, so the tests use codes of their own.
	@BeforeEach
	void removeTypes() {
		this.jdbc.sql("DELETE FROM service_types WHERE code LIKE 'HTTP%'").update();
		this.writer = headersFor("ADMINISTRATOR");
	}

	@Test
	void typesAreCreatedReadReplacedClosedAndOpened() throws Exception {
		HttpResponse<String> created = post(this.writer, TYPES,
				json(fields("\" http_water \"", "\" Water \"", "false", "\"gallon\"")));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(TYPES + "/HTTP_WATER");
		assertThat(data(created)).containsEntry("code", "HTTP_WATER").containsEntry("name", "Water")
				.containsEntry("fuelService", false).containsEntry("defaultUnit", "GALLON")
				.containsEntry("active", true);

		HttpResponse<String> one = get(headersFor("VIEWER"), TYPES + "/http_water");
		assertMatches(one, 200);
		assertThat(data(one)).isEqualTo(data(created));

		HttpResponse<String> updated = put(this.writer, TYPES + "/http_water",
				json(replacement("\"Drinking water\"", "true", "null")));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("code", "HTTP_WATER").containsEntry("name", "Drinking water")
				.containsEntry("fuelService", true).containsEntry("defaultUnit", null).containsEntry("active", true);

		for (String body : List.of("", "{}", "{\"reason\": \" Retired \"}")) {
			HttpResponse<String> closed = post(this.writer, TYPES + "/http_water/deactivate", body);
			assertMatches(closed, 200);
			assertThat(data(closed)).containsEntry("active", false);

			HttpResponse<String> opened = post(this.writer, TYPES + "/http_water/activate", "");
			assertMatches(opened, 200);
			assertThat(data(opened)).containsEntry("active", true);
		}
	}

	@Test
	void theListIsPagedSortedAndFiltered() throws Exception {
		create("HTTP_B", "Alpha");
		create("HTTP_A", "Beta");
		assertMatches(post(this.writer, TYPES + "/HTTP_B/deactivate", ""), 200);
		List<String> codes = this.jdbc.sql("SELECT code FROM service_types ORDER BY code").query(String.class).list();

		HttpResponse<String> all = get(headersFor("VIEWER"), TYPES);
		assertMatches(all, 200);
		assertThat(codes(all)).isEqualTo(codes);
		assertThat(JsonPath.<List<String>>read(all.body(), "$.page.sort")).containsExactly("code,asc");
		assertThat(JsonPath.<Integer>read(all.body(), "$.page.totalElements")).isEqualTo(codes.size());

		HttpResponse<String> second = get(this.writer, TYPES + "?size=1&page=1");
		assertMatches(second, 200);
		assertThat(codes(second)).containsExactly(codes.get(1));
		assertThat(JsonPath.<Integer>read(second.body(), "$.page.totalPages")).isEqualTo(codes.size());

		HttpResponse<String> byName = get(this.writer, TYPES + "?sort=name,desc&size=100");
		assertMatches(byName, 200);
		assertThat(codes(byName)).isEqualTo(
				this.jdbc.sql("SELECT code FROM service_types ORDER BY name DESC, code").query(String.class).list());

		HttpResponse<String> inactive = get(this.writer, TYPES + "?active=false");
		assertMatches(inactive, 200);
		assertThat(codes(inactive)).containsExactly("HTTP_B");

		HttpResponse<String> active = get(this.writer, TYPES + "?active=true&size=100");
		assertMatches(active, 200);
		assertThat(codes(active)).contains("HTTP_A").doesNotContain("HTTP_B");
	}

	@ParameterizedTest
	@ValueSource(strings = {"?active=yes", "?active=true&active=false", "?sort=unit,asc",
			"?sort=name,asc&sort=code,desc", "?size=101", "?name=x"})
	void anUnacceptableQueryIsRefused(String query) throws Exception {
		assertRefused(get(this.writer, TYPES + query), 400, "INVALID_QUERY");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			code        | null        | REQUEST_VALIDATION_FAILED
			code        | "1A"        | REQUEST_VALIDATION_FAILED
			code        | "A-B"       | REQUEST_VALIDATION_FAILED
			name        | " "         | REQUEST_VALIDATION_FAILED
			name        | "a\\u0000b" | REQUEST_VALIDATION_FAILED
			fuelService | null        | REQUEST_VALIDATION_FAILED
			defaultUnit | " "         | REQUEST_VALIDATION_FAILED
			name        | 1           | INVALID_REQUEST
			fuelService | "true"      | INVALID_REQUEST
			active      | false       | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fields("\"HTTP_A\"", "\"A\"", "false", "null");
		fields.put(field, value);

		assertRefused(post(this.writer, TYPES, json(fields)), 400, code);

		assertRefused(get(this.writer, TYPES + "/HTTP_A"), 404, "SERVICE_TYPE_NOT_FOUND");
	}

	@Test
	void aMalformedBodyIsRefused() throws Exception {
		for (String body : List.of("", "{", "[]")) {
			assertRefused(post(this.writer, TYPES, body), 400, "INVALID_REQUEST");
		}
		create("HTTP_A", "A");
		assertRefused(put(this.writer, TYPES + "/HTTP_A", "{"), 400, "INVALID_REQUEST");
		assertRefused(put(this.writer, TYPES + "/HTTP_A", "{}"), 400, "REQUEST_VALIDATION_FAILED");
		// The code never changes, so a replacement holding one is refused.
		assertRefused(put(this.writer, TYPES + "/HTTP_A", json(fields("\"HTTP_B\"", "\"A\"", "false", "null"))), 400,
				"INVALID_REQUEST");
		assertRefused(post(this.writer, TYPES + "/HTTP_A/deactivate", "{\"why\": \"x\"}"), 400, "INVALID_REQUEST");
		assertRefused(post(this.writer, TYPES + "/HTTP_A/deactivate", "{\"reason\": \" \"}"), 400,
				"REQUEST_VALIDATION_FAILED");
	}

	@Test
	void anUnknownCodeIsNotFound() throws Exception {
		for (String code : List.of("HTTP_NONE", "%20", "1A", "x".repeat(33))) {
			String path = TYPES + "/" + code;
			assertRefused(get(this.writer, path), 404, "SERVICE_TYPE_NOT_FOUND");
			assertRefused(put(this.writer, path, json(replacement("\"A\"", "false", "null"))), 404,
					"SERVICE_TYPE_NOT_FOUND");
			assertRefused(post(this.writer, path + "/deactivate", ""), 404, "SERVICE_TYPE_NOT_FOUND");
			assertRefused(post(this.writer, path + "/activate", ""), 404, "SERVICE_TYPE_NOT_FOUND");
		}
	}

	@Test
	void aDuplicateCodeIsAConflict() throws Exception {
		create("HTTP_A", "A");

		assertRefused(post(this.writer, TYPES, json(fields("\"http_a\"", "\"Other\"", "false", "null"))), 409,
				"SERVICE_TYPE_CONFLICT");
	}

	@Test
	void aViewerCannotWrite() throws Exception {
		create("HTTP_A", "A");
		Map<String, String> viewer = headersFor("VIEWER");

		for (HttpResponse<String> response : List.of(
				post(viewer, TYPES, json(fields("\"HTTP_B\"", "\"B\"", "false", "null"))),
				put(viewer, TYPES + "/HTTP_A", json(replacement("\"B\"", "false", "null"))),
				post(viewer, TYPES + "/HTTP_A/deactivate", ""), post(viewer, TYPES + "/HTTP_A/activate", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {TYPES, TYPES + "/HTTP_A"})
	void readingNeedsTheCapabilityAndASession(String path) throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
	}

	private void create(String code, String name) throws Exception {
		assertMatches(post(this.writer, TYPES, json(fields("\"" + code + "\"", "\"" + name + "\"", "false", "null"))),
				201);
	}

	private static Map<String, String> replacement(String name, String fuelService, String defaultUnit) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("name", name);
		fields.put("fuelService", fuelService);
		fields.put("defaultUnit", defaultUnit);
		return fields;
	}

	private static Map<String, String> fields(String code, String name, String fuelService, String defaultUnit) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("code", code);
		fields.putAll(replacement(name, fuelService, defaultUnit));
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

	private static List<String> codes(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].code");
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
