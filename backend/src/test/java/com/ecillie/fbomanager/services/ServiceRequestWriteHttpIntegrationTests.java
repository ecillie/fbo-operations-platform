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
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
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
class ServiceRequestWriteHttpIntegrationTests {

	private static final String REQUESTS = "/api/v1/service-requests";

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

	private long visit;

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
		this.jdbc.sql("""
				INSERT INTO fuel_types (code, name, default_unit, is_active)
				VALUES ('RETIRED', 'Retired fuel', 'US_GALLON', FALSE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit, is_active)
				VALUES ('TEST_RETIRED', 'Retired service', FALSE, NULL, FALSE) ON CONFLICT DO NOTHING
				""").update();
		this.visit = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, estimated_arrival_at, estimated_departure_at)
				VALUES ('N1', TIMESTAMPTZ '2026-05-01T12:00:00Z', TIMESTAMPTZ '2026-05-02T12:00:00Z')
				RETURNING visit_id
				""").query(Long.class).single();
		this.writer = headersFor("DISPATCHER");
	}

	@Test
	void aFuelRequestIsCreatedWithItsTaskAndReadBack() throws Exception {
		Map<String, String> fields = fuelRequest();
		fields.put("serviceTypeCode", "\" fuel \"");
		fields.put("fuelTypeCode", "\"avgas_100ll\"");
		fields.put("notes", "\" Top off \"");
		fields.put("dueAt", "\"2026-05-01T13:00:00Z\"");

		HttpResponse<String> created = post(withKey(this.writer), json(fields));

		assertMatches(created, 201);
		String id = JsonPath.read(created.body(), "$.data.serviceRequestId");
		assertThat(created.headers().firstValue("Location")).hasValue(REQUESTS + "/" + id);
		assertThat(data(created)).containsEntry("aircraftVisitId", Long.toString(this.visit))
				.containsEntry("serviceTypeCode", "FUEL").containsEntry("fuelTypeCode", "AVGAS_100LL")
				.containsEntry("status", "REQUESTED").containsEntry("requestedQuantity", "40.000")
				.containsEntry("quantityUnit", "US_GALLON").containsEntry("notes", "Top off")
				.containsEntry("completedAt", null);
		assertThat(this.jdbc.sql("""
				SELECT due_at FROM tasks WHERE service_request_id = :id AND status = 'PENDING'
				""").param("id", Long.parseLong(id)).query(OffsetDateTime.class).single().toInstant())
				.isEqualTo("2026-05-01T13:00:00Z");

		HttpResponse<String> read = get(headersFor("VIEWER"), REQUESTS + "/" + id);

		assertMatches(read, 200);
		assertThat(data(read)).isEqualTo(data(created));
	}

	@Test
	void aNonFuelRequestNeedsNeitherQuantityNorDueTime() throws Exception {
		HttpResponse<String> created = post(withKey(this.writer), json(request("GPU")));

		assertMatches(created, 201);
		assertThat(data(created)).containsEntry("serviceTypeCode", "GPU").containsEntry("fuelTypeCode", null)
				.containsEntry("requestedQuantity", null).containsEntry("quantityUnit", null)
				.containsEntry("notes", null).containsEntry("completedAt", null);
		assertThat(this.jdbc.sql("SELECT count(*) FROM tasks WHERE due_at IS NULL").query(Integer.class).single())
				.isOne();
	}

	@Test
	void theSameKeyIsAnsweredAgainWithoutASecondRequest() throws Exception {
		Map<String, String> headers = withKey(this.writer);

		HttpResponse<String> created = post(headers, json(fuelRequest()));
		HttpResponse<String> replayed = post(headers, json(fuelRequest()));

		assertMatches(created, 201);
		assertMatches(replayed, 201);
		assertThat(created.headers().firstValue("Idempotency-Replayed")).isEmpty();
		assertThat(replayed.headers().firstValue("Idempotency-Replayed")).hasValue("true");
		assertThat(replayed.headers().firstValue("Location")).isEqualTo(created.headers().firstValue("Location"));
		assertThat(data(replayed)).isEqualTo(data(created));
		assertThat(requestCount()).isOne();

		assertRefused(post(headers, json(request("GPU"))), 409, "IDEMPOTENCY_KEY_REUSED");
	}

	@Test
	void aServiceCanBeEnteredAfterTheAircraftLeft() throws Exception {
		this.jdbc.sql("""
				UPDATE aircraft_visits SET status = 'DEPARTED',
				    actual_arrival_at = TIMESTAMPTZ '2026-05-01T12:00:00Z',
				    actual_departure_at = TIMESTAMPTZ '2026-05-02T12:00:00Z'
				""").update();

		assertMatches(post(withKey(this.writer), json(request("GPU"))), 201);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			serviceTypeCode   | null                  | REQUEST_VALIDATION_FAILED
			serviceTypeCode   | " "                   | REQUEST_VALIDATION_FAILED
			fuelTypeCode      | " "                   | REQUEST_VALIDATION_FAILED
			fuelTypeCode      | "JET-A"               | REQUEST_VALIDATION_FAILED
			quantityUnit      | " "                   | REQUEST_VALIDATION_FAILED
			requestedQuantity | "40"                  | REQUEST_VALIDATION_FAILED
			requestedQuantity | 40.000                | INVALID_REQUEST
			notes             | " "                   | REQUEST_VALIDATION_FAILED
			dueAt             | "2026-05-01T13:00:00" | REQUEST_VALIDATION_FAILED
			aircraftVisitId   | "1"                   | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fuelRequest();
		fields.put(field, value);

		assertRefused(post(withKey(this.writer), json(fields)), 400, code);

		assertThat(requestCount()).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = {"fuelTypeCode", "requestedQuantity", "quantityUnit", "notes"})
	void aNullableFieldMustStillBeSent(String field) throws Exception {
		Map<String, String> fields = request("GPU");
		fields.remove(field);

		HttpResponse<String> refused = post(withKey(this.writer), json(fields));

		assertRefused(refused, 400, "REQUEST_VALIDATION_FAILED");
		assertThat(JsonPath.<List<String>>read(refused.body(), "$.error.fieldErrors[*].field")).containsExactly(field);
	}

	@Test
	void creatingWithoutAUsableKeyIsRefused() throws Exception {
		assertRefused(post(this.writer, json(request("GPU"))), 400, "IDEMPOTENCY_KEY_REQUIRED");
		Map<String, String> headers = new LinkedHashMap<>(this.writer);
		headers.put("Idempotency-Key", "short");
		assertRefused(post(headers, json(request("GPU"))), 400, "INVALID_IDEMPOTENCY_KEY");
		assertThat(requestCount()).isZero();
	}

	@Test
	void creatingAndReadingNeedTheCapability() throws Exception {
		assertRefused(post(withKey(headersFor("VIEWER")), json(request("GPU"))), 403, "CAPABILITY_REQUIRED");
		assertThat(requestCount()).isZero();

		// The fixture's own role holds no capability.
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), REQUESTS + "/1"), 403,
				"CAPABILITY_REQUIRED");
	}

	@Test
	void whatDoesNotExistIsNotFound() throws Exception {
		assertRefused(post(withKey(this.writer), visitPath("999999"), json(request("GPU"))), 404, "VISIT_NOT_FOUND");
		assertRefused(post(withKey(this.writer), visitPath("01"), json(request("GPU"))), 404, "VISIT_NOT_FOUND");
		assertRefused(post(withKey(this.writer), json(request("UNKNOWN"))), 404, "SERVICE_TYPE_NOT_FOUND");
		Map<String, String> fields = fuelRequest();
		fields.put("fuelTypeCode", "\"UNKNOWN\"");
		assertRefused(post(withKey(this.writer), json(fields)), 404, "FUEL_TYPE_NOT_FOUND");
		assertThat(requestCount()).isZero();

		assertRefused(get(this.writer, REQUESTS + "/999999"), 404, "SERVICE_REQUEST_NOT_FOUND");
		assertRefused(get(this.writer, REQUESTS + "/abc"), 404, "SERVICE_REQUEST_NOT_FOUND");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			serviceTypeCode   | "TEST_RETIRED" | SERVICE_TYPE_INACTIVE
			fuelTypeCode      | "RETIRED"      | FUEL_TYPE_INACTIVE
			fuelTypeCode      | null           | FUEL_REQUEST_INVALID
			requestedQuantity | "0.000"        | FUEL_REQUEST_INVALID
			serviceTypeCode   | "GPU"          | FUEL_REQUEST_INVALID
			""")
	void aRequestThatBreaksARuleIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fuelRequest();
		fields.put(field, value);

		assertRefused(post(withKey(this.writer), json(fields)), 422, code);

		assertThat(requestCount()).isZero();
	}

	@Test
	void anotherFuelTypeIsRefusedNamingTheOneTheAircraftTakes() throws Exception {
		Map<String, String> fields = fuelRequest();
		fields.put("fuelTypeCode", "\"JET_A\"");

		HttpResponse<String> refused = post(withKey(this.writer), json(fields));

		assertRefused(refused, 422, "FUEL_TYPE_MISMATCH");
		assertThat((String) JsonPath.read(refused.body(), "$.error.details.aircraftFuelTypeCode"))
				.isEqualTo("AVGAS_100LL");
	}

	@Test
	void aUnitWithoutAQuantityAndACancelledVisitAreRefused() throws Exception {
		Map<String, String> fields = request("GPU");
		fields.put("quantityUnit", "\"US_GALLON\"");
		assertRefused(post(withKey(this.writer), json(fields)), 422, "SERVICE_QUANTITY_INVALID");

		this.jdbc.sql("UPDATE aircraft_visits SET status = 'CANCELLED'").update();
		assertRefused(post(withKey(this.writer), json(request("GPU"))), 422, "VISIT_CANCELLED");
		assertThat(requestCount()).isZero();
	}

	private int requestCount() {
		return this.jdbc.sql("SELECT count(*) FROM service_requests").query(Integer.class).single();
	}

	private static Map<String, String> request(String serviceTypeCode) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("serviceTypeCode", "\"" + serviceTypeCode + "\"");
		fields.put("fuelTypeCode", "null");
		fields.put("requestedQuantity", "null");
		fields.put("quantityUnit", "null");
		fields.put("notes", "null");
		return fields;
	}

	private static Map<String, String> fuelRequest() {
		Map<String, String> fields = request("FUEL");
		fields.put("fuelTypeCode", "\"AVGAS_100LL\"");
		fields.put("requestedQuantity", "\"40.000\"");
		fields.put("quantityUnit", "\"US_GALLON\"");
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

	private String visitPath(String visitId) {
		return "/api/v1/aircraft-visits/" + visitId + "/service-requests";
	}

	private HttpResponse<String> post(Map<String, String> headers, String body) throws Exception {
		return post(headers, visitPath(Long.toString(this.visit)), body);
	}

	private HttpResponse<String> post(Map<String, String> headers, String path, String body) throws Exception {
		HttpRequest.Builder request = request(headers, path).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body));
		return send(request);
	}

	private HttpResponse<String> get(Map<String, String> headers, String path) throws Exception {
		return send(request(headers, path).GET());
	}

	private HttpRequest.Builder request(Map<String, String> headers, String path) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + path));
		headers.forEach(request::header);
		return request;
	}

	private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, Object> data(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data");
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var answer = SimpleResponse.Builder.status(status).withBody(response.body());
		response.headers().map().forEach((name, values) -> answer.withHeader(name, values));
		var report = VALIDATOR.validateResponse(response.request().uri().getPath(),
				Request.Method.valueOf(response.request().method()), answer.build());
		assertThat(report.getMessages()).isEmpty();
	}
}
