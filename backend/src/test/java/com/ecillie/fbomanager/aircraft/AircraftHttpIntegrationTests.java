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
class AircraftHttpIntegrationTests {

	private static final String AIRCRAFT = "/api/v1/aircraft";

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

	// No aircraft, manufacturer, model or customer is seeded.
	@BeforeEach
	void addModels() throws Exception {
		this.jdbc.sql("DELETE FROM aircraft").update();
		this.jdbc.sql("DELETE FROM aircraft_models").update();
		this.jdbc.sql("DELETE FROM aircraft_manufacturers").update();
		this.jdbc.sql("DELETE FROM customers").update();
		this.jdbc.sql("DELETE FROM fuel_types WHERE code LIKE 'T\\_%'").update();
		this.jdbc.sql("""
				INSERT INTO fuel_types (code, name, default_unit, is_active)
				VALUES ('T_OLD_FUEL', 'Old fuel', 'US_GALLON', FALSE)
				""").update();
		this.writer = headersFor("ADMINISTRATOR");
		assertMatches(post(this.writer, "/api/v1/aircraft-manufacturers", "{\"name\": \"Cessna\"}"), 201);
		for (String model : List.of("172:PISTON", "Citation:JET")) {
			String[] parts = model.split(":");
			assertMatches(post(this.writer, "/api/v1/aircraft-manufacturers/Cessna/models", "{\"modelName\": \""
					+ parts[0] + "\", \"aircraftCategoryCode\": \"" + parts[1] + "\", \"icaoTypeCode\": null}"), 201);
		}
	}

	@Test
	void anAircraftIsCreatedReadReplacedDeactivatedAndActivated() throws Exception {
		String owner = customer("Synthetic Owner");
		Map<String, String> fields = fields("\" n172sp \"");
		fields.put("ownerCustomerId", "\"" + owner + "\"");
		fields.put("notes", "\" Hangar 2 \"");

		HttpResponse<String> created = post(this.writer, AIRCRAFT, json(fields));

		assertMatches(created, 201);
		assertThat(created.headers().firstValue("Location")).hasValue(AIRCRAFT + "/N172SP");
		assertThat(data(created)).containsEntry("tailNumber", "N172SP").containsEntry("ownerCustomerId", owner)
				.containsEntry("operatorCustomerId", null).containsEntry("notes", "Hangar 2")
				.containsEntry("active", true);

		HttpResponse<String> read = get(headersFor("VIEWER"), AIRCRAFT + "/n172sp");
		assertMatches(read, 200);
		assertThat(JsonPath.<Map<String, Object>>read(read.body(), "$.data.aircraft")).isEqualTo(data(created));
		assertThat(JsonPath.<String>read(read.body(), "$.data.model.modelName")).isEqualTo("172");
		assertThat(JsonPath.<String>read(read.body(), "$.data.category.code")).isEqualTo("PISTON");
		assertThat(JsonPath.<String>read(read.body(), "$.data.fuelType.code")).isEqualTo("JET_A");
		assertThat(JsonPath.<Map<String, Object>>read(read.body(), "$.data.owner"))
				.isEqualTo(Map.of("customerId", owner, "name", "Synthetic Owner", "active", true));
		assertThat(JsonPath.<Object>read(read.body(), "$.data.operator")).isNull();

		Map<String, String> replacement = replacement();
		replacement.put("modelName", "\"Citation\"");
		replacement.put("operatorCustomerId", "\"" + owner + "\"");
		HttpResponse<String> updated = put(this.writer, AIRCRAFT + "/n172sp", json(replacement));
		assertMatches(updated, 200);
		assertThat(data(updated)).containsEntry("modelName", "Citation").containsEntry("ownerCustomerId", null)
				.containsEntry("operatorCustomerId", owner).containsEntry("notes", null);

		for (String action : List.of("deactivate", "deactivate", "activate", "activate")) {
			HttpResponse<String> changed = post(this.writer, AIRCRAFT + "/n172sp/" + action, "");
			assertMatches(changed, 200);
			assertThat(data(changed)).containsEntry("active", action.equals("activate"));
		}
	}

	@Test
	void aDuplicateTailNumberConflictsAndKeepsTheStoredAircraft() throws Exception {
		assertMatches(post(this.writer, AIRCRAFT, json(fields("\"N1\""))), 201);
		Map<String, String> again = fields("\"n1\"");
		again.put("modelName", "\"Citation\"");

		assertRefused(post(this.writer, AIRCRAFT, json(again)), 409, "AIRCRAFT_CONFLICT");

		assertThat(JsonPath.<String>read(get(this.writer, AIRCRAFT + "/N1").body(), "$.data.aircraft.modelName"))
				.isEqualTo("172");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			tailNumber         | null                  | REQUEST_VALIDATION_FAILED
			tailNumber         | " "                   | REQUEST_VALIDATION_FAILED
			tailNumber         | "\\ufb0112"           | REQUEST_VALIDATION_FAILED
			manufacturerName   | " "                   | REQUEST_VALIDATION_FAILED
			modelName          | "a\\u0000b"           | REQUEST_VALIDATION_FAILED
			modelName          | "a\\ud800b"           | REQUEST_VALIDATION_FAILED
			operationTypeCode  | "1X"                  | REQUEST_VALIDATION_FAILED
			fuelTypeCode       | null                  | REQUEST_VALIDATION_FAILED
			ownerCustomerId    | "0"                   | REQUEST_VALIDATION_FAILED
			operatorCustomerId | "one"                 | REQUEST_VALIDATION_FAILED
			notes              | " "                   | REQUEST_VALIDATION_FAILED
			notes              | "a\\u0000b"           | REQUEST_VALIDATION_FAILED
			ownerCustomerId    | 1                     | INVALID_REQUEST
			active             | false                 | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fields("\"N1\"");
		fields.put(field, value);

		assertRefused(post(this.writer, AIRCRAFT, json(fields)), 400, code);

		assertRefused(get(this.writer, AIRCRAFT + "/N1"), 404, "AIRCRAFT_NOT_FOUND");
	}

	@Test
	void aMissingPropertyOrBodyIsRefused() throws Exception {
		for (String field : fields("\"N1\"").keySet()) {
			Map<String, String> fields = fields("\"N1\"");
			fields.remove(field);
			assertRefused(post(this.writer, AIRCRAFT, json(fields)), 400, "REQUEST_VALIDATION_FAILED");
		}
		for (String body : List.of("", "{", "[]")) {
			assertRefused(post(this.writer, AIRCRAFT, body), 400, "INVALID_REQUEST");
		}
		assertMatches(post(this.writer, AIRCRAFT, json(fields("\"N1\""))), 201);
		// The tail number never changes, so a replacement holding one is refused.
		assertRefused(put(this.writer, AIRCRAFT + "/N1", json(fields("\"N2\""))), 400, "INVALID_REQUEST");
		assertRefused(put(this.writer, AIRCRAFT + "/N1", "{}"), 400, "REQUEST_VALIDATION_FAILED");
	}

	@ParameterizedTest
	@ValueSource(strings = {"N", "-N1", "N 1", "N_1", "N123456789012"})
	void aTailNumberOfAnotherFormIsRefused(String tailNumber) throws Exception {
		assertRefused(post(this.writer, AIRCRAFT, json(fields("\"" + tailNumber + "\""))), 422,
				"AIRCRAFT_TAIL_NUMBER_INVALID");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			modelName          | "999"                 | 404 | AIRCRAFT_MODEL_NOT_FOUND
			manufacturerName   | "cessna"              | 404 | AIRCRAFT_MODEL_NOT_FOUND
			operationTypeCode  | "T_NONE"              | 404 | OPERATION_TYPE_NOT_FOUND
			fuelTypeCode       | "T_NONE"              | 404 | FUEL_TYPE_NOT_FOUND
			ownerCustomerId    | "999999"              | 404 | CUSTOMER_NOT_FOUND
			operatorCustomerId | "9999999999999999999" | 404 | CUSTOMER_NOT_FOUND
			fuelTypeCode       | "t_old_fuel"          | 422 | FUEL_TYPE_INACTIVE
			""")
	void anUnusableReferenceIsRefused(String field, String value, int status, String code) throws Exception {
		Map<String, String> fields = fields("\"N1\"");
		fields.put(field, value);
		assertRefused(post(this.writer, AIRCRAFT, json(fields)), status, code);
		assertRefused(get(this.writer, AIRCRAFT + "/N1"), 404, "AIRCRAFT_NOT_FOUND");

		assertMatches(post(this.writer, AIRCRAFT, json(fields("\"N1\""))), 201);
		Map<String, String> replacement = replacement();
		replacement.put(field, value);
		assertRefused(put(this.writer, AIRCRAFT + "/N1", json(replacement)), status, code);
	}

	@Test
	void anInactiveModelOrCustomerIsRefused() throws Exception {
		String customer = customer("Synthetic Owner");
		assertMatches(post(this.writer, "/api/v1/customers/" + customer + "/deactivate", ""), 200);
		assertMatches(post(this.writer, "/api/v1/aircraft-manufacturers/Cessna/models/Citation/deactivate", ""), 200);
		Map<String, String> owned = fields("\"N1\"");
		owned.put("ownerCustomerId", "\"" + customer + "\"");
		Map<String, String> jet = fields("\"N1\"");
		jet.put("modelName", "\"Citation\"");

		assertRefused(post(this.writer, AIRCRAFT, json(owned)), 422, "CUSTOMER_INACTIVE");
		assertRefused(post(this.writer, AIRCRAFT, json(jet)), 422, "AIRCRAFT_MODEL_INACTIVE");
	}

	@Test
	void aMissingAircraftIsNotFound() throws Exception {
		for (String tailNumber : List.of("N999", "%20", "-", "x".repeat(200))) {
			String path = AIRCRAFT + "/" + tailNumber;
			assertRefused(get(this.writer, path), 404, "AIRCRAFT_NOT_FOUND");
			assertRefused(put(this.writer, path, json(replacement())), 404, "AIRCRAFT_NOT_FOUND");
			assertRefused(post(this.writer, path + "/deactivate", ""), 404, "AIRCRAFT_NOT_FOUND");
			assertRefused(post(this.writer, path + "/activate", ""), 404, "AIRCRAFT_NOT_FOUND");
		}
	}

	@Test
	void aViewerCannotWrite() throws Exception {
		Map<String, String> viewer = headersFor("VIEWER");

		for (HttpResponse<String> response : List.of(post(viewer, AIRCRAFT, json(fields("\"N1\""))),
				put(viewer, AIRCRAFT + "/N1", json(replacement())), post(viewer, AIRCRAFT + "/N1/deactivate", ""),
				post(viewer, AIRCRAFT + "/N1/activate", ""))) {
			assertRefused(response, 403, "CAPABILITY_REQUIRED");
		}
		Map<String, String> noToken = new HashMap<>(this.writer);
		noToken.remove("X-CSRF-Token");
		assertRefused(post(noToken, AIRCRAFT, json(fields("\"N1\""))), 403, "CSRF_TOKEN_INVALID");
	}

	@ParameterizedTest
	@ValueSource(strings = {AIRCRAFT, AIRCRAFT + "/N1"})
	void readingNeedsTheCapabilityAndASession(String path) throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void aircraftAreFilteredSortedAndPaged() throws Exception {
		assertMatches(post(this.writer, AIRCRAFT, json(fields("\"N1\""))), 201);
		Map<String, String> jet = fields("\"N2\"");
		jet.put("modelName", "\"Citation\"");
		jet.put("operationTypeCode", "\"COMMERCIAL\"");
		assertMatches(post(this.writer, AIRCRAFT, json(jet)), 201);
		assertMatches(post(this.writer, AIRCRAFT + "/N2/deactivate", ""), 200);

		HttpResponse<String> all = get(headersFor("VIEWER"), AIRCRAFT);
		assertMatches(all, 200);
		assertThat(JsonPath.<Map<String, Object>>read(all.body(), "$.page")).isEqualTo(Map.of("number", 0, "size", 25,
				"totalElements", 2, "totalPages", 1, "sort", List.of("tailNumber,asc")));
		assertThat(tailNumbers("")).containsExactly("N1", "N2");
		assertThat(tailNumbers("?active=true")).containsExactly("N1");
		assertThat(tailNumbers("?active=false")).containsExactly("N2");
		assertThat(tailNumbers("?operationTypeCode=commercial")).containsExactly("N2");
		assertThat(tailNumbers("?categoryCode=piston")).containsExactly("N1");
		assertThat(tailNumbers("?q=citat")).containsExactly("N2");
		assertThat(tailNumbers("?q=n1&active=false")).isEmpty();
		assertThat(tailNumbers("?q=%5C")).isEmpty();
		assertThat(tailNumbers("?sort=modelName,desc&sort=tailNumber,asc")).containsExactly("N2", "N1");
		assertThat(tailNumbers("?sort=tailNumber,desc&size=1&page=1")).containsExactly("N1");
	}

	@ParameterizedTest
	@ValueSource(strings = {"active=yes", "active=true&active=false", "operationTypeCode=1X", "categoryCode=%00",
			"q=%00", "q=a&q=b", "q=%20", "sort=notes,asc", "sort=modelName,asc&sort=tailNumber,desc", "size=101",
			"page=2147483647", "category=JET"})
	void anUnsupportedQueryIsRefused(String query) throws Exception {
		assertRefused(get(this.writer, AIRCRAFT + "?" + query), 400, "INVALID_QUERY");
	}

	@Test
	void anAircraftCannotBeDeleted() throws Exception {
		assertThat(send("DELETE", AIRCRAFT + "/N1", this.writer, "").statusCode()).isEqualTo(405);
	}

	private String customer(String name) throws Exception {
		HttpResponse<String> created = post(this.writer, "/api/v1/customers",
				"{\"name\": \"" + name + "\", \"phone\": null, \"email\": null, \"notes\": null}");
		assertMatches(created, 201);
		return (String) data(created).get("customerId");
	}

	private List<String> tailNumbers(String query) throws Exception {
		HttpResponse<String> response = get(this.writer, AIRCRAFT + query);
		assertMatches(response, 200);
		return JsonPath.read(response.body(), "$.data[*].tailNumber");
	}

	private static Map<String, String> replacement() {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("manufacturerName", "\"Cessna\"");
		fields.put("modelName", "\"172\"");
		fields.put("operationTypeCode", "\"GENERAL_AVIATION\"");
		fields.put("fuelTypeCode", "\"JET_A\"");
		fields.put("ownerCustomerId", "null");
		fields.put("operatorCustomerId", "null");
		fields.put("notes", "null");
		return fields;
	}

	private static Map<String, String> fields(String tailNumber) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("tailNumber", tailNumber);
		fields.putAll(replacement());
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
