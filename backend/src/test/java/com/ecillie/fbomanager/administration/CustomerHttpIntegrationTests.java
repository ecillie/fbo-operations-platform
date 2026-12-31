package com.ecillie.fbomanager.administration;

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
class CustomerHttpIntegrationTests {

	private static final String CUSTOMERS = "/api/v1/customers";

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

	@BeforeEach
	void removeCustomers() {
		this.jdbc.sql("DELETE FROM customers").update();
	}

	@Test
	void aCustomerIsCreatedReadAndReplaced() throws Exception {
		Map<String, String> writer = writerHeaders();

		HttpResponse<String> created = post(writer, CUSTOMERS,
				body("\" Synthetic Air \"", "\" 555 0100 \"", "\" Ops@Synthetic.Example \"", "null"));

		assertMatches(created, 201);
		assertThat(data(created)).containsEntry("name", "Synthetic Air").containsEntry("phone", "555 0100")
				.containsEntry("email", "ops@synthetic.example").containsEntry("notes", null)
				.containsEntry("active", true);
		String id = id(created);
		assertThat(id).matches("[1-9][0-9]*");
		assertThat(created.headers().firstValue("Location")).hasValue(CUSTOMERS + "/" + id);

		HttpResponse<String> read = get(writer, CUSTOMERS + "/" + id);
		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));

		HttpResponse<String> updated = put(writer, CUSTOMERS + "/" + id,
				body("\"Renamed Air\"", "null", "null", "\"Night arrivals\""));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("customerId", id).containsEntry("name", "Renamed Air")
				.containsEntry("phone", null).containsEntry("email", null).containsEntry("notes", "Night arrivals");
		assertThat(data(get(writer, CUSTOMERS + "/" + id))).isEqualTo(data(updated));
	}

	@Test
	void aNameAnotherCustomerHasConflictsAndKeepsTheStoredRecords() throws Exception {
		Map<String, String> writer = writerHeaders();
		create(writer, "First");
		String second = create(writer, "Second");

		assertRefused(post(writer, CUSTOMERS, named("\"FIRST\"")), 409, "ADMINISTRATION_CONFLICT");
		assertRefused(put(writer, CUSTOMERS + "/" + second, named("\"first\"")), 409, "ADMINISTRATION_CONFLICT");

		assertThat(names("")).containsExactly("First", "Second");
	}

	@Test
	void aCustomerIsDeactivatedAndActivatedRepeatedly() throws Exception {
		Map<String, String> writer = writerHeaders();
		String path = CUSTOMERS + "/" + create(writer, "Cycle");

		for (int attempt = 0; attempt < 2; attempt++) {
			HttpResponse<String> response = post(writer, path + "/deactivate", "");
			assertMatches(response, 200);
			assertThat(data(response)).containsEntry("active", false);
		}

		HttpResponse<String> updated = put(writer, path, named("\"Cycled\""));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("active", false);

		HttpResponse<String> activated = post(writer, path + "/activate", "");
		assertMatches(activated, 200);
		assertThat(data(activated)).containsEntry("active", true);
	}

	@Test
	void customersAreListedSearchedFilteredSortedAndPaged() throws Exception {
		Map<String, String> writer = writerHeaders();
		create(writer, "Beta Charter");
		String off = create(writer, "Alpha Charter");
		create(writer, "Gamma Freight");
		assertMatches(post(writer, CUSTOMERS + "/" + off + "/deactivate", ""), 200);

		HttpResponse<String> all = get(writer, CUSTOMERS);
		assertMatches(all, 200);
		assertThat(JsonPath.<List<String>>read(all.body(), "$.data[*].name")).containsExactly("Alpha Charter",
				"Beta Charter", "Gamma Freight");
		assertThat(JsonPath.<Map<String, Object>>read(all.body(), "$.page")).isEqualTo(Map.of("number", 0, "size", 25,
				"totalElements", 3, "totalPages", 1, "sort", List.of("name,asc", "customerId,asc")));

		assertThat(names("?active=true")).containsExactly("Beta Charter", "Gamma Freight");
		assertThat(names("?active=false")).containsExactly("Alpha Charter");
		assertThat(names("?q=CHARTER")).containsExactly("Alpha Charter", "Beta Charter");
		assertThat(names("?q=charter&active=true")).containsExactly("Beta Charter");
		assertThat(names("?q=none")).isEmpty();
		assertThat(names("?q=%5C")).isEmpty();
		assertThat(names("?sort=name,desc&size=2&page=1")).containsExactly("Alpha Charter");
		assertThat(names("?sort=customerId,desc&size=1")).containsExactly("Gamma Freight");
		assertThat(names("?sort=createdAt,asc&sort=customerId,asc&size=1")).containsExactly("Beta Charter");
	}

	@ParameterizedTest
	@ValueSource(strings = {"?active=yes", "?active=true&active=false", "?q=", "?q=a&q=b", "?q=%00", "?name=a",
			"?sort=phone,asc", "?sort=createdAt,asc&sort=name,asc", "?sort=name,asc&sort=customerId,desc", "?size=101",
			"?size=0", "?page=-1", "?page=2147483647"})
	void anUnsupportedQueryIsRefused(String query) throws Exception {
		assertRefused(get(writerHeaders(), CUSTOMERS + query), 400, "INVALID_QUERY");
	}

	@Test
	void anUnacceptableBodyIsRefused() throws Exception {
		Map<String, String> writer = writerHeaders();
		String path = CUSTOMERS + "/" + create(writer, "Kept");

		List<String> invalid = List.of(named("null"), named("\" \""), named(quoted("n", 201)), named("\"a\\u0000b\""),
				named("\"a\\ud800b\""), body("\"N\"", "\" \"", "null", "null"),
				body("\"N\"", quoted("1", 33), "null", "null"), body("\"N\"", "null", "\"\"", "null"),
				body("\"N\"", "null", quoted("e", 321), "null"),
				// Each of these letters is two once lowercased.
				body("\"N\"", "null", quoted("\u0130", 161), "null"), body("\"N\"", "null", "null", "\" \""),
				body("\"N\"", "null", "null", "\"a\\u0000b\""), body("\"N\"", "null", "null", "\"a\\udc00b\""),
				"{\"name\": \"N\"}", "{}");
		for (String body : invalid) {
			assertRefused(post(writer, CUSTOMERS, body), 400, "REQUEST_VALIDATION_FAILED");
			assertRefused(put(writer, path, body), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", named("5"), body("\"N\"", "5", "null", "null"),
				"{\"name\": \"N\", \"phone\": null, \"email\": null, \"notes\": null, \"active\": false}")) {
			assertRefused(post(writer, CUSTOMERS, body), 400, "INVALID_REQUEST");
			assertRefused(put(writer, path, body), 400, "INVALID_REQUEST");
		}
		assertThat(names("")).containsExactly("Kept");
	}

	@Test
	void theLongestValuesAreSaved() throws Exception {
		HttpResponse<String> created = post(writerHeaders(), CUSTOMERS,
				body(quoted("n", 200), quoted("1", 32), quoted("e", 320), quoted("x", 10_000)));

		assertMatches(created, 201);
	}

	@ParameterizedTest
	@ValueSource(strings = {"999999", "0", "-1", "01", "abc", "%20", "9223372036854775808"})
	void aMissingCustomerIsNotFound(String id) throws Exception {
		Map<String, String> writer = writerHeaders();
		String path = CUSTOMERS + "/" + id;

		assertRefused(get(writer, path), 404, "CUSTOMER_NOT_FOUND");
		assertRefused(put(writer, path, named("\"N\"")), 404, "CUSTOMER_NOT_FOUND");
		assertRefused(post(writer, path + "/deactivate", ""), 404, "CUSTOMER_NOT_FOUND");
		assertRefused(post(writer, path + "/activate", ""), 404, "CUSTOMER_NOT_FOUND");
	}

	@ParameterizedTest
	@ValueSource(strings = {"VIEWER", ""})
	void readingAndWritingNeedTheCapability(String role) throws Exception {
		String path = CUSTOMERS + "/" + create(writerHeaders(), "Kept");
		Map<String, String> headers = role.isEmpty()
				? SignInFixture.sessionHeaders(this.jdbc, this.sessions)
				: headersFor(role);

		for (HttpResponse<String> response : List.of(get(headers, CUSTOMERS), get(headers, path),
				post(headers, CUSTOMERS, named("\"No\"")), put(headers, path, named("\"No\"")),
				post(headers, path + "/deactivate", ""), post(headers, path + "/activate", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
		assertThat(names("")).containsExactly("Kept");
	}

	// The first two are well formed: a malformed value changes nothing.
	@ParameterizedTest
	@ValueSource(strings = {"", "/999999", "?active=yes", "?active=true&active=false", "?q=a&q=b", "?q=%00", "/0",
			"/01", "/abc", "/%20", "/9223372036854775808"})
	void aReadWithoutTheCapabilityIsRefusedBeforeItsValuesAndRecordedOnce(String request) throws Exception {
		HttpResponse<String> response = get(headersFor("VIEWER"), CUSTOMERS + request);

		assertRefused(response, 403, "CAPABILITY_REQUIRED");
		assertThat(this.jdbc.sql("""
				SELECT action, outcome, reason, error_code FROM audit_events WHERE request_id = :request
				""").param("request", response.headers().firstValue("X-Request-Id").orElseThrow()).query().listOfRows())
				.containsExactly(Map.of("action", "CAPABILITY_CHECK", "outcome", "denied", "reason",
						"Missing capability ADMINISTRATION_READ", "error_code", "CAPABILITY_REQUIRED"));
	}

	@Test
	void aSessionAndTheCsrfTokenAreNeeded() throws Exception {
		assertRefused(get(Map.of(), CUSTOMERS), 401, "AUTHENTICATION_REQUIRED");
		assertRefused(post(Map.of(), CUSTOMERS, named("\"No\"")), 401, "AUTHENTICATION_REQUIRED");

		Map<String, String> headers = new HashMap<>(writerHeaders());
		headers.remove("X-CSRF-Token");
		assertRefused(post(headers, CUSTOMERS, named("\"No\"")), 403, "CSRF_TOKEN_INVALID");
	}

	@Test
	void aCustomerCannotBeDeleted() throws Exception {
		Map<String, String> writer = writerHeaders();
		String path = CUSTOMERS + "/" + create(writer, "Kept");

		assertThat(send("DELETE", path, writer, "").statusCode()).isEqualTo(405);
		assertThat(send("DELETE", CUSTOMERS, writer, "").statusCode()).isEqualTo(405);
	}

	private String create(Map<String, String> headers, String name) throws Exception {
		HttpResponse<String> created = post(headers, CUSTOMERS, named("\"" + name + "\""));
		assertMatches(created, 201);
		return id(created);
	}

	private List<String> names(String query) throws Exception {
		HttpResponse<String> response = get(writerHeaders(), CUSTOMERS + query);
		assertMatches(response, 200);
		return JsonPath.read(response.body(), "$.data[*].name");
	}

	private static String named(String name) {
		return body(name, "null", "null", "null");
	}

	private static String body(String name, String phone, String email, String notes) {
		return "{\"name\": " + name + ", \"phone\": " + phone + ", \"email\": " + email + ", \"notes\": " + notes + "}";
	}

	private static String quoted(String letter, int times) {
		return "\"" + letter.repeat(times) + "\"";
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

	private static String id(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data.customerId");
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo(code);
	}

	// Every answer of these routes may carry customer data, so none may be cached.
	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
		var actual = SimpleResponse.Builder.status(status)
				.withContentType(response.headers().firstValue("Content-Type").orElse(null)).withBody(response.body());
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(),
				Request.Method.valueOf(response.request().method()), actual.build()).getMessages()).as(response.body())
				.isEmpty();
	}
}
