package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
class ServiceRequestEditHttpIntegrationTests {

	private static final String REQUESTS = "/api/v1/service-requests/";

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

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private FuelInventoryService fuel;

	private Map<String, String> writer;

	private long visit;

	private long fuelRequest;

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
		this.visit = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, estimated_arrival_at, estimated_departure_at)
				VALUES ('N1', TIMESTAMPTZ '2026-05-01T12:00:00Z', TIMESTAMPTZ '2026-05-02T12:00:00Z')
				RETURNING visit_id
				""").query(Long.class).single();
		this.fuelRequest = insertRequest("FUEL", "AVGAS_100LL", "US_GALLON");
		this.writer = headersFor("DISPATCHER");
	}

	@Test
	void anEditAnswersTheChangedRequestWithoutAnIdempotencyKey() throws Exception {
		Map<String, String> fields = fields();
		fields.put("fuelTypeCode", "\" avgas_100ll \"");
		fields.put("requestedQuantity", "\"55.000\"");
		fields.put("quantityUnit", "\"liter\"");
		fields.put("notes", "\" Behind the hangar \"");

		HttpResponse<String> edited = put(this.writer, json(fields));

		assertMatches(edited, 200);
		assertThat(data(edited)).containsEntry("serviceRequestId", Long.toString(this.fuelRequest))
				.containsEntry("fuelTypeCode", "AVGAS_100LL").containsEntry("requestedQuantity", "55.000")
				.containsEntry("quantityUnit", "LITER").containsEntry("notes", "Behind the hangar")
				.containsEntry("status", "REQUESTED");
		assertThat(data(get(this.writer))).isEqualTo(data(edited));
	}

	@Test
	void aFieldSentAsNullIsEmptiedWhenTheServiceAllowsIt() throws Exception {
		long water = insertRequest("GPU", null, "GALLON");
		Map<String, String> fields = fields();
		fields.put("fuelTypeCode", "null");
		fields.put("requestedQuantity", "null");
		fields.put("quantityUnit", "null");

		HttpResponse<String> edited = put(this.writer, Long.toString(water), json(fields));

		assertMatches(edited, 200);
		assertThat(data(edited)).containsEntry("fuelTypeCode", null).containsEntry("requestedQuantity", null)
				.containsEntry("quantityUnit", null).containsEntry("notes", null);
	}

	@ParameterizedTest
	@ValueSource(strings = {"fuelTypeCode", "requestedQuantity", "quantityUnit"})
	void aFuelServiceCannotEmptyWhatItNeeds(String field) throws Exception {
		Map<String, String> fields = fields();
		fields.put(field, "null");

		assertRefused(put(this.writer, json(fields)), 422, "FUEL_REQUEST_INVALID");
		assertUnchanged();
	}

	@ParameterizedTest
	@ValueSource(strings = {"fuelTypeCode", "requestedQuantity", "quantityUnit", "notes"})
	void aFieldLeftOutIsRefused(String field) throws Exception {
		Map<String, String> fields = fields();
		fields.remove(field);

		HttpResponse<String> refused = put(this.writer, json(fields));

		assertRefused(refused, 400, "REQUEST_VALIDATION_FAILED");
		assertThat(JsonPath.<List<String>>read(refused.body(), "$.error.fieldErrors[*].field")).containsExactly(field);
		assertUnchanged();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			fuelTypeCode      | " "                | REQUEST_VALIDATION_FAILED
			fuelTypeCode      | "JET-A"            | REQUEST_VALIDATION_FAILED
			quantityUnit      | " "                | REQUEST_VALIDATION_FAILED
			requestedQuantity | "40"               | REQUEST_VALIDATION_FAILED
			requestedQuantity | "-1.000"           | REQUEST_VALIDATION_FAILED
			requestedQuantity | "100000000000.000" | REQUEST_VALIDATION_FAILED
			requestedQuantity | 40.000             | INVALID_REQUEST
			notes             | " "                | REQUEST_VALIDATION_FAILED
			notes             | "a\\u0000b"        | REQUEST_VALIDATION_FAILED
			serviceTypeCode   | "GPU"              | INVALID_REQUEST
			""")
	void anUnacceptableBodyIsRefused(String field, String value, String code) throws Exception {
		Map<String, String> fields = fields();
		fields.put(field, value);

		assertRefused(put(this.writer, json(fields)), 400, code);
		assertUnchanged();
	}

	@Test
	void anEditWithoutTheCapabilityIsRefusedAndRecorded() throws Exception {
		Map<String, String> viewer = headersFor("VIEWER");
		long viewerId = this.jdbc.sql("SELECT max(worker_id) FROM workers").query(Long.class).single();

		assertRefused(put(viewer, json(fields())), 403, "CAPABILITY_REQUIRED");

		assertUnchanged();
		// A denial names no target, so the event is found by its actor.
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit_events
				WHERE actor_worker_id = :viewer AND action = 'SERVICE_REQUEST_UPDATE' AND outcome = 'denied'
				""").param("viewer", viewerId).query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void whatDoesNotExistIsNotFound() throws Exception {
		assertRefused(put(this.writer, "999999", json(fields())), 404, "SERVICE_REQUEST_NOT_FOUND");
		assertRefused(put(this.writer, "abc", json(fields())), 404, "SERVICE_REQUEST_NOT_FOUND");
		Map<String, String> fields = fields();
		fields.put("fuelTypeCode", "\"UNKNOWN\"");
		assertRefused(put(this.writer, json(fields)), 404, "FUEL_TYPE_NOT_FOUND");
		assertUnchanged();
	}

	@Test
	void aFinishedRequestIsRefused() throws Exception {
		this.requests.cancel(this.fuelRequest, null, serviceWriter(), key());

		HttpResponse<String> refused = put(this.writer, json(fields()));

		assertRefused(refused, 409, "SERVICE_REQUEST_STATE_CONFLICT");
		assertThat((String) JsonPath.read(refused.body(), "$.error.details.currentStatus")).isEqualTo("CANCELLED");
		assertUnchanged();
	}

	@Test
	void recordedFuelFixesTheUnit() throws Exception {
		recordFuel();
		Map<String, String> fields = fields();
		fields.put("quantityUnit", "\"LITER\"");

		assertRefused(put(this.writer, json(fields)), 409, "SERVICE_REQUEST_FUEL_RECORDED");
		assertUnchanged();
	}

	@Test
	void anotherFuelTypeIsRefusedNamingTheOneTheAircraftTakes() throws Exception {
		Map<String, String> fields = fields();
		fields.put("fuelTypeCode", "\"JET_A\"");

		HttpResponse<String> refused = put(this.writer, json(fields));

		assertRefused(refused, 422, "FUEL_TYPE_MISMATCH");
		assertThat((String) JsonPath.read(refused.body(), "$.error.details.aircraftFuelTypeCode"))
				.isEqualTo("AVGAS_100LL");
		assertUnchanged();
	}

	private long insertRequest(String serviceType, String fuelType, String unit) {
		return this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id,service_type_code, fuel_type_code, requested_quantity,
				    quantity_unit, notes)
				VALUES (:visit, :type, :fuel, 40, :unit, 'Top off')
				RETURNING service_request_id
				""").param("visit", this.visit).param("type", serviceType).param("fuel", fuelType).param("unit", unit)
				.query(Long.class).single();
	}

	private void recordFuel() {
		this.jdbc.sql("""
				INSERT INTO service_vehicle_types (code, name, is_fuel_truck)
				VALUES ('TEST_FUEL_TRUCK', 'Test fuel truck', TRUE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicles (identifier, service_vehicle_type_code)
				VALUES ('TRUCK_1', 'TEST_FUEL_TRUCK') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO fuel_trucks (service_vehicle_identifier, fuel_type_code, capacity, quantity_unit)
				VALUES ('TRUCK_1', 'AVGAS_100LL', 1000, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Fueller') ON CONFLICT DO NOTHING").update();
		long worker = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('Fueller', 'Ada', 'Fueller')
				RETURNING worker_id
				""").query(Long.class).single();
		ActorContext fueller = new ActorContext("fueller", Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST),
				worker);
		this.fuel.adjust(new Adjustment(null, "TRUCK_1", quantity("100.000"), "US_GALLON", Instant.now(), "Test load"),
				fueller, key());
		this.fuel.dispense(
				new Dispense("TRUCK_1", this.fuelRequest, quantity("5.000"), "US_GALLON", Instant.now(), null), fueller,
				key());
	}

	private void assertUnchanged() {
		assertThat(this.jdbc.sql("""
				SELECT concat_ws('|', fuel_type_code, requested_quantity, quantity_unit, notes)
				FROM service_requests WHERE service_request_id = :id
				""").param("id", this.fuelRequest).query(String.class).single())
				.isEqualTo("AVGAS_100LL|40.000|US_GALLON|Top off");
	}

	private static ActorContext serviceWriter() {
		return new ActorContext("service-writer", Set.of(Capability.SERVICES_WRITE));
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}

	private static Map<String, String> fields() {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("fuelTypeCode", "\"AVGAS_100LL\"");
		fields.put("requestedQuantity", "\"45.000\"");
		fields.put("quantityUnit", "\"US_GALLON\"");
		fields.put("notes", "null");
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

	private HttpResponse<String> put(Map<String, String> headers, String body) throws Exception {
		return put(headers, Long.toString(this.fuelRequest), body);
	}

	private HttpResponse<String> put(Map<String, String> headers, String id, String body) throws Exception {
		return send(request(headers, id).header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(body)));
	}

	private HttpResponse<String> get(Map<String, String> headers) throws Exception {
		return send(request(headers, Long.toString(this.fuelRequest)).GET());
	}

	private HttpRequest.Builder request(Map<String, String> headers, String id) {
		HttpRequest.Builder request = HttpRequest
				.newBuilder(URI.create("http://localhost:" + this.port + REQUESTS + id));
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
