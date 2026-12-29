package com.ecillie.fbomanager.aircraft;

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
class AircraftCatalogHttpIntegrationTests {

	private static final String CATEGORIES = "/api/v1/aircraft-categories";

	private static final String TYPES = "/api/v1/aircraft-operation-types";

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

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	// Beside the seeded rows, the tests only add codes that start with T_.
	@BeforeEach
	void removeAddedRows() {
		this.jdbc.sql("DELETE FROM aircraft_categories WHERE code LIKE 'T\\_%'").update();
		this.jdbc.sql("DELETE FROM aircraft_operation_types WHERE code LIKE 'T\\_%'").update();
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aRecordIsCreatedReadAndReplaced(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		HttpResponse<String> created = post(writer, collection, body("\" t_new \"", "\" Synthetic \"", "null"));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(collection + "/T_NEW");
		assertThat(data(created)).containsEntry("code", "T_NEW").containsEntry("name", "Synthetic")
				.containsEntry("description", null);

		HttpResponse<String> read = get(viewerHeaders(), collection + "/t_new");
		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));

		HttpResponse<String> updated = put(writerHeaders(), collection + "/t_new",
				"{\"name\": \"Renamed\", \"description\": \"Changed\"}");
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("code", "T_NEW").containsEntry("name", "Renamed")
				.containsEntry("description", "Changed");
		assertThat(data(get(writerHeaders(), collection + "/T_NEW"))).isEqualTo(data(updated));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aDuplicateCodeConflictsAndKeepsTheStoredRecord(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, collection, body("\"T_DUP\"", "\"First\"", "null")), 201);

		HttpResponse<String> again = post(writer, collection, body("\"t_dup\"", "\"Second\"", "null"));

		assertRefused(again, 409, "AIRCRAFT_CONFLICT");
		assertThat(data(get(writer, collection + "/T_DUP"))).containsEntry("name", "First");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void anUpdateCannotChangeTheCode(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, collection, body("\"T_KEEP\"", "\"Kept\"", "null")), 201);

		HttpResponse<String> response = put(writer, collection + "/T_KEEP", body("\"T_OTHER\"", "\"Moved\"", "null"));

		assertRefused(response, 400, "INVALID_REQUEST");
		assertThat(data(get(writer, collection + "/T_KEEP"))).containsEntry("name", "Kept");
		assertRefused(get(writer, collection + "/T_OTHER"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void anUnacceptableBodyIsRefused(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		for (String body : List.of(body("null", "\"Name\"", "null"), body("\"1X\"", "\"Name\"", "null"),
				body("\"T_X\"", "\" \"", "null"), body("\"T_X\"", "\"" + "n".repeat(121) + "\"", "null"),
				body("\"T_X\"", "\"Name\"", "\" \""), body("\"T_X\"", "\"Nul\\u0000\"", "null"),
				"{\"code\": \"T_X\", \"name\": \"Name\"}")) {
			assertRefused(post(writer, collection, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", body("\"T_X\"", "5", "null"),
				"{\"code\": \"T_X\", \"name\": \"Name\", \"description\": null, \"active\": false}")) {
			assertRefused(post(writer, collection, body), 400, "INVALID_REQUEST");
		}
		assertRefused(get(writer, collection + "/T_X"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aMissingRecordIsNotFound(String collection) throws Exception {
		Map<String, String> writer = writerHeaders();

		for (String code : List.of("T_NONE", "%20", "not-a-code", "x".repeat(200))) {
			assertRefused(get(writer, collection + "/" + code), 404, notFound(collection));
		}
		assertRefused(put(writer, collection + "/T_NONE", "{\"name\": \"Name\", \"description\": null}"), 404,
				notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aViewerCannotWrite(String collection) throws Exception {
		Map<String, String> viewer = viewerHeaders();

		HttpResponse<String> created = post(viewer, collection, body("\"T_NO\"", "\"No\"", "null"));
		HttpResponse<String> updated = put(viewer, collection + "/T_NO", "{\"name\": \"No\", \"description\": null}");

		for (HttpResponse<String> response : List.of(created, updated)) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
			assertThat(JsonPath.<String>read(response.body(), "$.error.details.capability"))
					.isEqualTo("AIRCRAFT_WRITE");
		}
		assertRefused(get(viewer, collection + "/T_NO"), 404, notFound(collection));
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void readingNeedsTheCapabilityAndASession(String collection) throws Exception {
		Map<String, String> none = SignInFixture.sessionHeaders(this.jdbc, this.sessions);

		assertRefused(get(none, collection), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(none, collection + "/T_NONE"), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), collection), 401, "AUTHENTICATION_REQUIRED");
		assertRefused(post(Map.of(), collection, body("\"T_NO\"", "\"No\"", "null")), 401, "AUTHENTICATION_REQUIRED");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES, TYPES})
	void aWriteWithoutTheCsrfTokenIsRefused(String collection) throws Exception {
		Map<String, String> headers = new HashMap<>(writerHeaders());
		headers.remove("X-CSRF-Token");

		assertRefused(post(headers, collection, body("\"T_NO\"", "\"No\"", "null")), 403, "CSRF_TOKEN_INVALID");
	}

	@Test
	void categoriesAreSortedAndPaged() throws Exception {
		Map<String, String> viewer = viewerHeaders();

		HttpResponse<String> byName = get(viewer, CATEGORIES);
		assertMatches(byName, 200);
		assertThat(codes(byName)).containsExactly("HELICOPTER", "JET", "PISTON", "TURBOPROP");
		assertThat(JsonPath.<Map<String, Object>>read(byName.body(), "$.page")).isEqualTo(Map.of("number", 0, "size",
				25, "totalElements", 4, "totalPages", 1, "sort", List.of("name,asc", "code,asc")));

		HttpResponse<String> second = get(viewer, CATEGORIES + "?sort=code,desc&size=3&page=1");
		assertMatches(second, 200);
		assertThat(codes(second)).containsExactly("HELICOPTER");
	}

	@Test
	void operationTypesAreListedInEitherStateUnlessFiltered() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, TYPES, body("\"T_OFF\"", "\"Off\"", "null")), 201);
		assertMatches(post(writer, TYPES + "/T_OFF/deactivate", ""), 200);

		HttpResponse<String> all = get(writer, TYPES + "?sort=code,asc");
		assertMatches(all, 200);
		assertThat(codes(all)).containsExactly("COMMERCIAL", "GENERAL_AVIATION", "MEDICAL", "MILITARY", "T_OFF");
		assertThat(codes(get(writer, TYPES + "?active=false"))).containsExactly("T_OFF");
		assertThat(codes(get(writer, TYPES + "?active=true&sort=code,asc"))).containsExactly("COMMERCIAL",
				"GENERAL_AVIATION", "MEDICAL", "MILITARY");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			aircraft-categories      | ?active=true
			aircraft-categories      | ?sort=description,asc
			aircraft-categories      | ?size=101
			aircraft-categories      | ?page=2147483647
			aircraft-categories      | ?sort=name,asc&sort=code,desc
			aircraft-operation-types | ?active=yes
			aircraft-operation-types | ?active=true&active=false
			aircraft-operation-types | ?q=jet
			""")
	void anUnsupportedQueryIsRefused(String collection, String query) throws Exception {
		assertRefused(get(viewerHeaders(), "/api/v1/" + collection + query), 400, "INVALID_QUERY");
	}

	@Test
	void anOperationTypeIsDeactivatedAndActivatedRepeatedly() throws Exception {
		Map<String, String> writer = writerHeaders();
		assertMatches(post(writer, TYPES, body("\"T_CYCLE\"", "\"Cycle\"", "null")), 201);

		for (int attempt = 0; attempt < 2; attempt++) {
			HttpResponse<String> response = post(writer, TYPES + "/t_cycle/deactivate", "");
			assertMatches(response, 200);
			assertThat(data(response)).containsEntry("active", false);
		}

		HttpResponse<String> updated = put(writer, TYPES + "/T_CYCLE",
				"{\"name\": \"Renamed\", \"description\": null}");
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("active", false).containsEntry("name", "Renamed");

		HttpResponse<String> activated = post(writer, TYPES + "/T_CYCLE/activate", "");
		assertMatches(activated, 200);
		assertThat(data(activated)).containsEntry("active", true);
	}

	@ParameterizedTest
	@ValueSource(strings = {"deactivate", "activate"})
	void aStateChangeIsRefusedWhenMissingOrNotAllowed(String action) throws Exception {
		assertRefused(post(writerHeaders(), TYPES + "/T_NONE/" + action, ""), 404, "OPERATION_TYPE_NOT_FOUND");
		assertRefused(post(viewerHeaders(), TYPES + "/COMMERCIAL/" + action, ""), 403, "CAPABILITY_REQUIRED");
		assertRefused(post(Map.of(), TYPES + "/COMMERCIAL/" + action, ""), 401, "AUTHENTICATION_REQUIRED");
	}

	@ParameterizedTest
	@ValueSource(strings = {CATEGORIES + "/JET", TYPES + "/COMMERCIAL"})
	void nothingCanBeDeleted(String path) throws Exception {
		assertThat(send("DELETE", path, writerHeaders(), "").statusCode()).isEqualTo(405);
	}

	@Test
	void categoriesHaveNoStateRoutes() throws Exception {
		assertRefused(post(writerHeaders(), CATEGORIES + "/JET/deactivate", ""), 404, "RESOURCE_NOT_FOUND");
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

	private Map<String, String> writerHeaders() {
		return headersFor("ADMINISTRATOR");
	}

	private Map<String, String> viewerHeaders() {
		return headersFor("VIEWER");
	}

	private static String body(String code, String name, String description) {
		return "{\"code\": " + code + ", \"name\": " + name + ", \"description\": " + description + "}";
	}

	private static String notFound(String collection) {
		return collection.equals(CATEGORIES) ? "AIRCRAFT_CATEGORY_NOT_FOUND" : "OPERATION_TYPE_NOT_FOUND";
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

	private static List<String> codes(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].code");
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		if (code.equals("RESOURCE_NOT_FOUND")) {
			// No route, so the contract has no operation to hold the answer to.
			assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		} else {
			assertMatches(response, status);
		}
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
