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
class ServiceRequestListHttpIntegrationTests {

	private static final String QUEUE = "/api/v1/service-requests";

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

	private Map<String, String> reader;

	private long parked;

	private long expected;

	private String oldest;

	private String middle;

	private String newest;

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
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL'),
				    ('N2', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'RAMP', 'A1')")
				.update();
		this.parked = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES ('N1', 'A1', 'ON_RAMP', CURRENT_TIMESTAMP) RETURNING visit_id
				""").query(Long.class).single();
		this.expected = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, status) VALUES ('N2', 'EXPECTED') RETURNING visit_id
				""").query(Long.class).single();
		// Inserted out of age order, so the order of the IDs is not the default order.
		this.newest = request(this.parked, "GPU", "REQUESTED", "2026-05-03T00:00:00Z");
		this.oldest = request(this.parked, "LAVATORY", "IN_PROGRESS", "2026-05-01T00:00:00Z");
		this.middle = request(this.expected, "GPU", "CANCELLED", "2026-05-02T00:00:00Z");
		this.reader = headersFor("VIEWER");
	}

	@Test
	void theQueueListsEveryVisitOldestFirstWithItsAircraftAndSpot() throws Exception {
		HttpResponse<String> listed = get(this.reader, QUEUE);

		assertMatches(listed, 200);
		assertThat(ids(listed)).containsExactly(this.oldest, this.middle, this.newest);
		assertThat(item(listed, 0)).containsEntry("aircraftVisitId", Long.toString(this.parked))
				.containsEntry("serviceTypeCode", "LAVATORY").containsEntry("status", "IN_PROGRESS")
				.containsEntry("tailNumber", "N1").containsEntry("visitStatus", "ON_RAMP")
				.containsEntry("parkingSpotCode", "A1").containsEntry("completedAt", null);
		assertThat(item(listed, 1)).containsEntry("tailNumber", "N2").containsEntry("visitStatus", "EXPECTED")
				.containsEntry("parkingSpotCode", null);
		assertThat((List<String>) JsonPath.read(listed.body(), "$.page.sort")).containsExactly("createdAt,asc",
				"serviceRequestId,asc");
		assertThat((Integer) JsonPath.read(listed.body(), "$.page.totalElements")).isEqualTo(3);
	}

	@Test
	void theQueueIsFilteredSortedAndPaged() throws Exception {
		assertListed(QUEUE + "?status=REQUESTED&status=CANCELLED", this.middle, this.newest);
		assertListed(QUEUE + "?serviceTypeCode=gpu", this.middle, this.newest);
		assertListed(QUEUE + "?aircraftVisitId=" + this.parked, this.oldest, this.newest);
		assertListed(QUEUE + "?aircraftVisitId=" + this.parked + "&serviceTypeCode=GPU&status=REQUESTED", this.newest);
		assertListed(QUEUE + "?aircraftVisitId=999999");
		assertListed(QUEUE + "?serviceTypeCode=UNKNOWN");
		assertListed(QUEUE + "?sort=createdAt,desc", this.newest, this.middle, this.oldest);
		// The two GPU requests tie, and the lower ID comes first.
		assertListed(QUEUE + "?sort=serviceTypeCode,asc", this.newest, this.middle, this.oldest);
		assertListed(QUEUE + "?size=2&page=1", this.newest);
	}

	@Test
	void theListOfAVisitHoldsOnlyItsRequests() throws Exception {
		HttpResponse<String> listed = get(this.reader, visitPath(this.parked));

		assertMatches(listed, 200);
		assertThat(ids(listed)).containsExactly(this.oldest, this.newest);
		assertThat((Integer) JsonPath.read(listed.body(), "$.page.totalElements")).isEqualTo(2);
		assertListed(visitPath(this.parked) + "?status=REQUESTED", this.newest);
		assertListed(visitPath(this.parked) + "?serviceTypeCode=LAVATORY", this.oldest);
		assertListed(visitPath(this.parked) + "?sort=createdAt,desc&size=1", this.newest);
	}

	@Test
	void theListOfACancelledVisitIsStillAnswered() throws Exception {
		this.jdbc.sql("UPDATE aircraft_visits SET status = 'CANCELLED' WHERE visit_id = :visit")
				.param("visit", this.expected).update();

		assertListed(visitPath(this.expected), this.middle);
	}

	@ParameterizedTest
	@ValueSource(strings = {"999999", "01", "abc"})
	void theListOfAnUnknownVisitIsNotFound(String visitId) throws Exception {
		assertRefused(get(this.reader, "/api/v1/aircraft-visits/" + visitId + "/service-requests"), 404,
				"VISIT_NOT_FOUND");
	}

	@ParameterizedTest
	@ValueSource(strings = {"status=DONE", "status=requested", "serviceTypeCode=not-a-code",
			"serviceTypeCode=GPU&serviceTypeCode=FUEL", "aircraftVisitId=abc", "aircraftVisitId=0",
			"sort=tailNumber,asc", "sort=createdAt,up", "sort=createdAt,asc&sort=status,asc", "tailNumber=N1"})
	void anUnknownFilterValueOrSortFieldIsRefused(String query) throws Exception {
		assertRefused(get(this.reader, QUEUE + "?" + query), 400, "INVALID_QUERY");
	}

	@ParameterizedTest
	@ValueSource(strings = {"status=DONE", "serviceTypeCode=not-a-code", "sort=tailNumber,asc", "aircraftVisitId=1"})
	void theListOfAVisitRefusesTheSameAndAVisitFilter(String query) throws Exception {
		assertRefused(get(this.reader, visitPath(this.parked) + "?" + query), 400, "INVALID_QUERY");
	}

	@Test
	void bothListsNeedTheCapability() throws Exception {
		// The fixture's own role holds no capability.
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);

		assertRefused(get(headers, QUEUE), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(headers, visitPath(this.parked)), 403, "CAPABILITY_REQUIRED");
		assertRefused(get(headers, visitPath(999999)), 403, "CAPABILITY_REQUIRED");
	}

	private String request(long visitId, String type, String status, String createdAt) {
		return this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code, status, created_at)
				VALUES (:visit, :type, CAST(:status AS service_request_status), CAST(:created AS timestamptz))
				RETURNING service_request_id
				""").param("visit", visitId).param("type", type).param("status", status).param("created", createdAt)
				.query(Long.class).single().toString();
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

	private static String visitPath(long visitId) {
		return "/api/v1/aircraft-visits/" + visitId + "/service-requests";
	}

	private void assertListed(String path, String... expectedIds) throws Exception {
		HttpResponse<String> listed = get(this.reader, path);
		assertMatches(listed, 200);
		assertThat(ids(listed)).as(path).containsExactly(expectedIds);
	}

	private static List<String> ids(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].serviceRequestId");
	}

	private static Map<String, Object> item(HttpResponse<String> response, int index) {
		return JsonPath.read(response.body(), "$.data[" + index + "]");
	}

	private HttpResponse<String> get(Map<String, String> headers, String path) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + path)).GET();
		headers.forEach(request::header);
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertMatches(response, status);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo(code);
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var answer = SimpleResponse.Builder.status(status).withBody(response.body());
		response.headers().map().forEach((name, values) -> answer.withHeader(name, values));
		var report = VALIDATOR.validateResponse(response.request().uri().getPath(), Request.Method.GET, answer.build());
		assertThat(report.getMessages()).isEmpty();
	}
}
