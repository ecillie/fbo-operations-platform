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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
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
		"management.server.port=0", "fbo.airport.timezone=America/New_York"})
class VisitReadHttpIntegrationTests {

	private static final String VISITS = "/api/v1/aircraft-visits";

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

	private Map<String, String> viewer;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	@BeforeEach
	void seed() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		area("APRON", null);
		area("ROW", "APRON");
		spot("A1", "APRON");
		spot("B1", "ROW");
		this.viewer = headersFor("VIEWER");
	}

	@Test
	void theListIsSortedByEstimatedArrivalFilteredAndPaged() throws Exception {
		long third = visit("N3", "B1", "ON_RAMP", "2026-05-03T12:00:00Z", null);
		long first = visit("N1", "A1", "ON_RAMP", "2026-05-01T12:00:00Z", null);
		long second = visit("N2", null, "INBOUND", "2026-05-02T12:00:00Z", null);
		long fourth = visit("N4", null, "EXPECTED", "2026-05-04T12:00:00Z", null);

		assertListed("", first, second, third, fourth);
		assertListed("?status=INBOUND", second);
		assertListed("?status=INBOUND&status=EXPECTED", second, fourth);
		assertListed("?tailNumber=n3", third);
		assertListed("?parkingSpotCode=a1", first);
		assertListed("?parkingAreaCode=apron", first, third);
		assertListed("?parkingAreaCode=ROW", third);
		assertListed("?parkingAreaCode=NOWHERE");
		assertListed("?parkingSpotCode=NONE");
		assertListed("?parkingAreaCode=APRON&status=ON_RAMP&tailNumber=N1", first);
		assertListed("?sort=estimatedArrivalAt,desc", fourth, third, second, first);
		assertListed("?sort=tailNumber,desc&sort=visitId,asc", fourth, third, second, first);
		assertListed("?sort=status,asc", fourth, second, third, first);

		HttpResponse<String> page = get(this.viewer, VISITS + "?size=3&page=1");
		assertMatches(page, 200);
		assertThat(ids(page)).containsExactly(Long.toString(fourth));
		assertThat(JsonPath.<Map<String, Object>>read(page.body(), "$.page")).containsEntry("number", 1)
				.containsEntry("size", 3).containsEntry("totalElements", 4).containsEntry("totalPages", 2)
				.containsEntry("sort", List.of("estimatedArrivalAt,asc", "visitId,asc"));
		assertThat(JsonPath.<Map<String, Object>>read(page.body(), "$.data[0]")).containsEntry("tailNumber", "N4")
				.containsEntry("status", "EXPECTED").containsEntry("parkingSpotCode", null)
				.containsEntry("estimatedArrivalAt", "2026-05-04T12:00:00Z").containsEntry("actualArrivalAt", null)
				.containsEntry("actualDepartureAt", null).containsEntry("notes", null);
	}

	// The clocks of America/New_York go forward on 8 March 2026 and back on 1
	// November 2026, so those days last 23 and 25 hours.
	@ParameterizedTest
	@CsvSource(textBlock = """
			2026-03-08, 2026-03-08T05:00:00Z, 2026-03-09T04:00:00Z
			2026-11-01, 2026-11-01T04:00:00Z, 2026-11-02T05:00:00Z
			""")
	void aDateWindowCoversWholeAirportDays(String day, Instant start, Instant end) throws Exception {
		long before = visit("N1", null, "EXPECTED", start.minusSeconds(1).toString(), start.minusSeconds(1).toString());
		long atStart = visit("N2", null, "EXPECTED", start.toString(), start.toString());
		long atEnd = visit("N3", null, "EXPECTED", end.minusSeconds(1).toString(), end.minusSeconds(1).toString());
		long after = visit("N4", null, "EXPECTED", end.toString(), end.toString());

		for (String window : List.of("arrivalDate", "departureDate")) {
			assertListed("?" + window + "From=" + day + "&" + window + "To=" + day, atStart, atEnd);
			assertListed("?" + window + "From=" + day, atStart, atEnd, after);
			assertListed("?" + window + "To=" + day, before, atStart, atEnd);
		}
	}

	@Test
	void anActualTimeReplacesTheEstimateInAWindow() throws Exception {
		long early = visit("N1", "A1", "ON_RAMP", "2026-05-09T12:00:00Z", "2026-05-12T12:00:00Z");
		this.jdbc.sql("UPDATE aircraft_visits SET actual_arrival_at = '2026-05-10T12:00:00Z' WHERE visit_id = :id")
				.param("id", early).update();

		assertListed("?arrivalDateFrom=2026-05-10&arrivalDateTo=2026-05-10", early);
		assertListed("?arrivalDateFrom=2026-05-09&arrivalDateTo=2026-05-09");
		assertListed("?departureDateFrom=2026-05-12&departureDateTo=2026-05-12", early);
		assertListed("?arrivalDateFrom=0000-01-01&arrivalDateTo=9999-12-31", early);
	}

	@ParameterizedTest
	@ValueSource(strings = {"arrivalDateFrom=2026-05-02&arrivalDateTo=2026-05-01",
			"departureDateFrom=2026-05-02&departureDateTo=2026-05-01", "arrivalDateFrom=2026-02-30",
			"arrivalDateTo=2026-5-1", "departureDateFrom=2026-05-01T00:00:00Z", "departureDateTo=%2B12026-05-01",
			"arrivalDateFrom=2026-05-01&arrivalDateFrom=2026-05-02", "status=inbound", "status=INBOUND,ON_RAMP",
			"tailNumber=%00%00", "tailNumber=N1&tailNumber=N2", "parkingSpotCode=-", "parkingAreaCode=A%20B",
			"unknown=1", "size=101", "page=2147483647&size=100", "sort=notes,asc",
			"sort=tailNumber,asc&sort=visitId,desc", "sort=tailNumber,asc&sort=status,asc"})
	void anUnacceptableQueryIsRefused(String query) throws Exception {
		assertRefused(get(this.viewer, VISITS + "?" + query), 400, "INVALID_QUERY");
	}

	@Test
	void theDetailShowsTheAircraftTheParkingTheServicesAndTheTasks() throws Exception {
		long visit = visit("N1", "B1", "ON_RAMP", "2026-05-01T12:00:00Z", null);
		long service = this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code, fuel_type_code,
				    requested_quantity, quantity_unit)
				VALUES (:visit, 'FUEL', 'AVGAS_100LL', 40, 'US_GALLON') RETURNING service_request_id
				""").param("visit", visit).query(Long.class).single();
		long task = this.jdbc
				.sql("INSERT INTO tasks (aircraft_visit_id, title) VALUES (:visit, 'Chock') RETURNING task_id")
				.param("visit", visit).query(Long.class).single();

		HttpResponse<String> response = get(this.viewer, VISITS + "/" + visit);

		assertMatches(response, 200);
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data.visit"))
				.containsEntry("visitId", Long.toString(visit)).containsEntry("tailNumber", "N1")
				.containsEntry("status", "ON_RAMP").containsEntry("parkingSpotCode", "B1");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data.aircraft"))
				.containsEntry("manufacturerName", "Cessna").containsEntry("modelName", "172")
				.containsEntry("categoryCode", "PISTON").containsEntry("operationTypeCode", "GENERAL_AVIATION")
				.containsEntry("fuelTypeCode", "AVGAS_100LL");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data.parking"))
				.isEqualTo(Map.of("spotCode", "B1", "spotName", "B1", "areaCode", "ROW"));
		assertThat(JsonPath.<List<Map<String, Object>>>read(response.body(), "$.data.serviceRequests")).containsExactly(
				Map.of("serviceRequestId", Long.toString(service), "serviceTypeCode", "FUEL", "status", "REQUESTED",
						"fuelTypeCode", "AVGAS_100LL", "requestedQuantity", "40.000", "quantityUnit", "US_GALLON"));
		assertThat(JsonPath.<List<Map<String, Object>>>read(response.body(), "$.data.tasks")).singleElement()
				.satisfies(shown -> assertThat(shown).containsEntry("taskId", Long.toString(task))
						.containsEntry("title", "Chock").containsEntry("status", "PENDING")
						.containsEntry("assignedWorkerId", null).containsEntry("serviceVehicleIdentifier", null));
	}

	@Test
	void theDetailOfAVisitWithoutASpotServicesOrTasksShowsNone() throws Exception {
		long visit = visit("N1", null, "EXPECTED", "2026-05-01T12:00:00Z", null);

		HttpResponse<String> response = get(this.viewer, VISITS + "/" + visit);

		assertMatches(response, 200);
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data")).containsEntry("parking", null)
				.containsEntry("serviceRequests", List.of()).containsEntry("tasks", List.of());
	}

	@ParameterizedTest
	@ValueSource(strings = {"999999", "0", "01", "-1", "abc", "1.5", "9223372036854775808"})
	void anUnknownOrMalformedIdIsNotFound(String id) throws Exception {
		assertRefused(get(this.viewer, VISITS + "/" + id), 404, "VISIT_NOT_FOUND");
	}

	@Test
	void readingNeedsTheCapabilityAndASession() throws Exception {
		long visit = visit("N1", null, "EXPECTED", "2026-05-01T12:00:00Z", null);
		for (String path : List.of(VISITS, VISITS + "/" + visit)) {
			assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), path), 403,
					"CAPABILITY_REQUIRED");
			assertRefused(get(Map.of(), path), 401, "AUTHENTICATION_REQUIRED");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "?status=inbound", "?tailNumber=N1&tailNumber=N2", "?parkingSpotCode=-",
			"?parkingAreaCode=A%20B", "?arrivalDateFrom=2026-02-30",
			"?departureDateFrom=2026-05-02&departureDateTo=2026-05-01", "/999999", "/0", "/abc",
			"/9223372036854775808"})
	void theCapabilityIsCheckedBeforeTheRequestValues(String request) throws Exception {
		HttpResponse<String> response = get(SignInFixture.sessionHeaders(this.jdbc, this.sessions), VISITS + request);

		assertRefused(response, 403, "CAPABILITY_REQUIRED");
		assertThat(this.jdbc.sql("""
				SELECT action, outcome, reason, error_code FROM audit_events WHERE request_id = :request
				""").param("request", response.headers().firstValue("X-Request-Id").orElseThrow()).query().listOfRows())
				.containsExactly(Map.of("action", "CAPABILITY_CHECK", "outcome", "denied", "reason",
						"Missing capability VISITS_READ", "error_code", "CAPABILITY_REQUIRED"));
	}

	private void area(String code, String parent) {
		this.jdbc.sql("INSERT INTO parking_areas (area_code, parent_area_code, name) VALUES (:code, :parent, :code)")
				.param("code", code).param("parent", parent).update();
	}

	private void spot(String code, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", code).param("area", areaCode).update();
	}

	// A visit on the ramp gets an actual arrival at its estimated one.
	private long visit(String tail, String spotCode, String status, String estimatedArrival,
			String estimatedDeparture) {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		Instant arrival = Instant.parse(estimatedArrival);
		return this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, estimated_arrival_at,
				    actual_arrival_at, estimated_departure_at)
				VALUES (:tail, :spot, CAST(:status AS visit_status), :arrival, :actual, :departure)
				RETURNING visit_id
				""").param("tail", tail).param("spot", spotCode).param("status", status)
				.param("arrival", arrival.atOffset(ZoneOffset.UTC))
				.param("actual", status.equals("ON_RAMP") ? arrival.atOffset(ZoneOffset.UTC) : null)
				.param("departure",
						estimatedDeparture == null ? null : Instant.parse(estimatedDeparture).atOffset(ZoneOffset.UTC))
				.query(Long.class).single();
	}

	// The fixture signs in a worker without capabilities; the role is read on each
	// request.
	private Map<String, String> headersFor(String role) {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("""
				UPDATE workers SET role_name = :role
				WHERE worker_id = (SELECT max(worker_id) FROM workers)
				""").param("role", role).update();
		return headers;
	}

	private void assertListed(String query, long... visitIds) throws Exception {
		HttpResponse<String> listed = get(this.viewer, VISITS + query);
		assertMatches(listed, 200);
		assertThat(ids(listed)).as(query)
				.containsExactlyElementsOf(Arrays.stream(visitIds).mapToObj(Long::toString).toList());
	}

	private static List<String> ids(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].visitId");
	}

	private HttpResponse<String> get(Map<String, String> headers, String path) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path));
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
		var actual = SimpleResponse.Builder.status(status)
				.withContentType(response.headers().firstValue("Content-Type").orElse(null)).withBody(response.body());
		assertThat(VALIDATOR.validateResponse(response.uri().getRawPath(), Request.Method.GET, actual.build())
				.getMessages()).as(response.body()).isEmpty();
	}
}
