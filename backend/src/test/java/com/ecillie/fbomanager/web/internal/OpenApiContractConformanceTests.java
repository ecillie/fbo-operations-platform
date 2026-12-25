package com.ecillie.fbomanager.web.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SessionService.ActiveSession;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainUnavailableException;
import com.ecillie.fbomanager.shared.DomainUnexpectedException;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Holds real responses to contracts/openapi/v1.yaml. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0", "fbo.web.maximum-body-size=1KB"})
class OpenApiContractConformanceTests {

	static final Path CONTRACT = Path.of("../contracts/openapi/v1.yaml");

	private static final OpenApiInteractionValidator VALIDATOR = OpenApiInteractionValidator
			.createForSpecificationUrl(CONTRACT.toUri().toString()).build();

	private static final String SETTINGS_PATH = "/api/v1/airport-settings";
	private static final String SESSION_PATH = "/api/v1/session";
	private static final String LOGOUT_PATH = "/auth/logout";
	private static final String SETTINGS_UPDATE = """
			{"icaoCode": "KSYN", "name": "Synthetic Field", "iataCode": null, "timezone": "America/New_York",
			 "reason": "Synthetic reason"}
			""";

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@MockitoSpyBean
	private SessionService sessions;

	@MockitoSpyBean
	private AdministrationService administration;

	@MockitoSpyBean
	private Clock clock;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	@BeforeEach
	void removeSettings() {
		this.jdbc.sql("DELETE FROM airport_settings").update();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = "SYN")
	void theSettingsMatchTheContract(String iataCode) throws Exception {
		saveSettings(iataCode);

		assertMatches(get(SETTINGS_PATH, administratorHeaders()), 200);
	}

	@Test
	void theSettingsUpdateMatchesTheContract() throws Exception {
		Map<String, String> headers = administratorHeaders();

		assertMatches(put(headers, SETTINGS_UPDATE), 200);
		assertMatches(put(headers, SETTINGS_UPDATE.replace("null", "\"SYN\"")), 200);
	}

	@Test
	void theRefusalsOfAnUpdateMatchTheContract() throws Exception {
		Map<String, String> administrator = administratorHeaders();
		assertMatches(put(administrator, SETTINGS_UPDATE), 200);

		assertMatches(put(administrator, SETTINGS_UPDATE.replace("KSYN", "KS")), 400);
		assertMatches(put(administrator, "{"), 400);
		assertMatches(put(Map.of(), SETTINGS_UPDATE), 401);
		assertMatches(put(sessionHeaders(), SETTINGS_UPDATE), 403);
		assertMatches(put(with(administrator, "X-CSRF-Token", "wrong"), SETTINGS_UPDATE), 403);
		assertMatches(put(with(administrator, "Origin", "https://evil.example"), SETTINGS_UPDATE), 403);
		assertMatches(put(administrator, SETTINGS_UPDATE.replace("KSYN", "KOTH")), 409);
	}

	@ParameterizedTest
	@MethodSource("failures")
	void aFailedSettingsUpdateMatchesTheContract(RuntimeException failure, int status) throws Exception {
		doThrow(failure).when(this.administration).saveAirportSettings(any(), any(), any());

		assertMatches(put(administratorHeaders(), SETTINGS_UPDATE), status);
	}

	@Test
	void theSessionMatchesTheContractWithAndWithoutCapabilities() throws Exception {
		assertMatches(get(SESSION_PATH, sessionHeaders()), 200);
		assertMatches(get(SESSION_PATH, administratorHeaders()), 200);
	}

	@Test
	void logoutMatchesTheContract() throws Exception {
		assertMatches(send("POST", LOGOUT_PATH, sessionHeaders(), 0), 204);
	}

	@Test
	void theSettingsRefusalsMatchTheContract() throws Exception {
		assertMatches(get(SETTINGS_PATH, administratorHeaders()), 404);
		assertMatches(get(SETTINGS_PATH, sessionHeaders()), 403);
	}

	@ParameterizedTest
	@ValueSource(strings = {SETTINGS_PATH, SESSION_PATH})
	void theRefusalsOfAReadMatchTheContract(String path) throws Exception {
		// Without settings the read fails before content negotiation.
		saveSettings("SYN");
		assertMatches(get(path, Map.of()), 401);
		assertMatches(get(path, with(sessionHeaders(), "Origin", "https://evil.example")), 403);
		assertMatches(get(path, with(administratorHeaders(), "Accept", "text/plain")), 406);
		assertMatches(send("GET", path, sessionHeaders(), 2048), 413);
	}

	@Test
	void theLogoutRefusalsMatchTheContract() throws Exception {
		assertMatches(send("POST", LOGOUT_PATH, Map.of(), 0), 401);
		assertMatches(send("POST", LOGOUT_PATH, with(sessionHeaders(), "Origin", "https://evil.example"), 0), 403);
		assertMatches(send("POST", LOGOUT_PATH, with(sessionHeaders(), "X-CSRF-Token", "wrong"), 0), 403);
	}

	static List<Object[]> failures() {
		return List.of(
				new Object[]{new DomainUnavailableException("DATABASE_UNAVAILABLE", "The database is unavailable.",
						Duration.ofSeconds(1), null), 503},
				new Object[]{new DomainUnexpectedException("PERSISTENCE_FAILURE", "The operation failed.", null), 500});
	}

	@ParameterizedTest
	@MethodSource("failures")
	void aFailedSettingsReadMatchesTheContract(RuntimeException failure, int status) throws Exception {
		doThrow(failure).when(this.administration).airportSettings(any());

		assertMatches(get(SETTINGS_PATH, administratorHeaders()), status);
	}

	@ParameterizedTest
	@MethodSource("failures")
	void aFailedLogoutMatchesTheContract(RuntimeException failure, int status) throws Exception {
		doThrow(failure).when(this.sessions).signOut(anyLong(), anyLong(), any());

		assertMatches(send("POST", LOGOUT_PATH, sessionHeaders(), 0), status);
	}

	@Test
	void aConflictingLogoutMatchesTheContract() throws Exception {
		doThrow(new DomainConflictException("CONCURRENT_MODIFICATION", "Try again.", Map.of(), true,
				Duration.ofSeconds(1))).when(this.sessions).signOut(anyLong(), anyLong(), any());

		assertMatches(send("POST", LOGOUT_PATH, sessionHeaders(), 0), 409);
	}

	@ParameterizedTest
	@ValueSource(strings = {SETTINGS_PATH, SESSION_PATH, LOGOUT_PATH})
	void aSessionThatCannotBeCheckedMatchesTheContract(String path) throws Exception {
		Map<String, String> headers = sessionHeaders();
		doThrow(new IllegalStateException("synthetic")).when(this.sessions).check(any(), any());

		assertMatches(send(path.equals(LOGOUT_PATH) ? "POST" : "GET", path, headers, 0), 503);
	}

	@Test
	void aSessionThatCannotBeCheckedForAnUpdateMatchesTheContract() throws Exception {
		Map<String, String> headers = sessionHeaders();
		doThrow(new IllegalStateException("synthetic")).when(this.sessions).check(any(), any());

		assertMatches(put(headers, SETTINGS_UPDATE), 503);
	}

	@Test
	void aFailedSessionReadMatchesTheContract() throws Exception {
		Map<String, String> headers = sessionHeaders();
		// The real check reads the clock too, which would take the one failure.
		doReturn(Optional.of(new ActiveSession(1, 1, "SYNTHETIC", Set.of(), null))).when(this.sessions).check(any(),
				any());
		// Only once: the error response takes its timestamp from the same clock.
		doThrow(new IllegalStateException("synthetic")).doCallRealMethod().when(this.clock).instant();

		assertMatches(get(SESSION_PATH, headers), 500);
	}

	@Test
	void aResponseThatDiffersFromTheContractFails() throws Exception {
		saveSettings("SYN");
		HttpResponse<String> response = get(SETTINGS_PATH, administratorHeaders());
		String body = response.body();

		List<String> wrongBodies = List.of(JsonPath.parse(body).put("$.data", "elevation", 12).jsonString(),
				JsonPath.parse(body).delete("$.data.name").jsonString(),
				JsonPath.parse(body).set("$.data.createdAt", "yesterday").jsonString());
		for (String method : List.of("GET", "PUT")) {
			assertConforms(method, SETTINGS_PATH, 200, "application/json", body);
			for (String wrong : wrongBodies) {
				assertThatThrownBy(() -> assertConforms(method, SETTINGS_PATH, 200, "application/json", wrong))
						.isInstanceOf(AssertionError.class);
			}
			assertThatThrownBy(() -> assertConforms(method, SETTINGS_PATH, 201, "application/json", body))
					.isInstanceOf(AssertionError.class);
		}
	}

	/** Fails unless the response has this status and is one the contract allows. */
	static void assertMatches(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertConforms(response.request().method(), response.uri().getPath(), status,
				response.headers().firstValue("Content-Type").orElse(null), response.body());
	}

	private static void assertConforms(String method, String path, int status, String contentType, String body) {
		var response = SimpleResponse.Builder.status(status);
		if (contentType != null) {
			response.withContentType(contentType);
		}
		if (!body.isEmpty()) {
			response.withBody(body);
		}
		ValidationReport report = VALIDATOR.validateResponse(path, Request.Method.valueOf(method), response.build());
		assertThat(report.getMessages()).as("%s %s %d %s", method, path, status, body).isEmpty();
	}

	private void saveSettings(String iataCode) {
		this.jdbc.sql("""
				INSERT INTO airport_settings (icao_code, name, iata_code, timezone)
				VALUES ('KSYN', 'Synthetic Field', :iata, 'America/New_York')
				""").param("iata", iataCode).update();
	}

	private Map<String, String> sessionHeaders() {
		return SignInFixture.sessionHeaders(this.jdbc, this.sessions);
	}

	// The fixture signs in a worker without capabilities; the role is read on each
	// request.
	private Map<String, String> administratorHeaders() {
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('ADMINISTRATOR') ON CONFLICT DO NOTHING").update();
		Map<String, String> headers = sessionHeaders();
		this.jdbc.sql("UPDATE workers SET role_name = 'ADMINISTRATOR'").update();
		return headers;
	}

	private static Map<String, String> with(Map<String, String> headers, String name, String value) {
		Map<String, String> changed = new HashMap<>(headers);
		changed.put(name, value);
		return changed;
	}

	private HttpResponse<String> get(String path, Map<String, String> headers) throws Exception {
		return send("GET", path, headers, 0);
	}

	private HttpResponse<String> put(Map<String, String> headers, String body) throws Exception {
		return send("PUT", SETTINGS_PATH, with(headers, "Content-Type", "application/json"), body);
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, int bodySize)
			throws Exception {
		return send(method, path, headers, "x".repeat(bodySize));
	}

	private HttpResponse<String> send(String method, String path, Map<String, String> headers, String body)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path)).method(method,
				HttpRequest.BodyPublishers.ofString(body));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}
}
