package com.ecillie.fbomanager.fuel;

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
class FuelTypeHttpIntegrationTests {

	private static final String PATH = "/api/v1/fuel-types";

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

	// Beside the seeded Jet A and 100LL Avgas, two inactive types sharing a name.
	@BeforeEach
	void addInactiveTypes() {
		this.jdbc.sql("""
				INSERT INTO fuel_types (code, name, default_unit, is_active)
				VALUES ('OLD_A', 'Old', 'US_GALLON', FALSE), ('OLD_B', 'Old', 'US_GALLON', FALSE)
				ON CONFLICT (code) DO NOTHING
				""").update();
	}

	@Test
	void aViewerGetsActiveAndInactiveTypesByName() throws Exception {
		HttpResponse<String> response = get("", viewerHeaders());

		assertMatches(response, 200);
		assertThat(codes(response)).containsExactly("AVGAS_100LL", "JET_A", "OLD_A", "OLD_B");
		assertThat(JsonPath.<List<Boolean>>read(response.body(), "$.data[*].active")).containsExactly(true, true, false,
				false);
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data[0]")).isEqualTo(
				Map.of("code", "AVGAS_100LL", "name", "100LL Avgas", "defaultUnit", "US_GALLON", "active", true));
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.page")).isEqualTo(Map.of("number", 0, "size",
				25, "totalElements", 4, "totalPages", 1, "sort", List.of("name,asc", "code,asc")));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			?active=true                           | AVGAS_100LL,JET_A        | 2
			?active=false                          | OLD_A,OLD_B              | 2
			?sort=code,desc&size=3                 | OLD_B,OLD_A,JET_A        | 4
			?sort=name,desc&sort=code,desc&size=2  | OLD_B,OLD_A              | 4
			?sort=name,desc&size=2                 | OLD_A,OLD_B              | 4
			?size=3&page=1                         | OLD_B                    | 4
			?page=9                                | ''                       | 4
			""")
	void theListIsFilteredSortedAndPaged(String query, String expected, int total) throws Exception {
		HttpResponse<String> response = get(query, viewerHeaders());

		assertMatches(response, 200);
		assertThat(String.join(",", codes(response))).isEqualTo(expected);
		assertThat(JsonPath.<Integer>read(response.body(), "$.page.totalElements")).isEqualTo(total);
	}

	@ParameterizedTest
	@ValueSource(strings = {"?sort=defaultUnit,asc", "?sort=name", "?sort=name,up", "?page=-1", "?size=0", "?size=101",
			"?page=x", "?page=2147483647", "?active=yes", "?active=TRUE", "?active=true&active=false", "?q=jet"})
	void anUnsupportedQueryIsRefused(String query) throws Exception {
		HttpResponse<String> response = get(query, viewerHeaders());

		assertMatches(response, 400);
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo("INVALID_QUERY");
	}

	@Test
	void aWorkerWithoutTheCapabilityIsRefused() throws Exception {
		HttpResponse<String> response = get("", SignInFixture.sessionHeaders(this.jdbc, this.sessions));

		assertMatches(response, 403);
		assertThat(JsonPath.<String>read(response.body(), "$.error.details.capability")).isEqualTo("AIRCRAFT_READ");
	}

	@Test
	void aRequestWithoutASessionIsRefused() throws Exception {
		assertMatches(get("", Map.of()), 401);
	}

	private Map<String, String> viewerHeaders() {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("UPDATE workers SET role_name = 'VIEWER'").update();
		return headers;
	}

	private HttpResponse<String> get(String query, Map<String, String> headers) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + PATH + query));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private static List<String> codes(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.data[*].code");
	}

	private static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		var actual = SimpleResponse.Builder.status(status)
				.withContentType(response.headers().firstValue("Content-Type").orElse(null)).withBody(response.body());
		assertThat(VALIDATOR.validateResponse(PATH, Request.Method.GET, actual.build()).getMessages())
				.as(response.body()).isEmpty();
	}
}
