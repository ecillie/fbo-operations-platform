package com.ecillie.fbomanager.administration;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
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
class AirportSettingsHttpIntegrationTests {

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
	void removeSettings() {
		this.jdbc.sql("DELETE FROM airport_settings").update();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = "SYN")
	void anAdministratorReadsTheSettings(String iataCode) throws Exception {
		this.jdbc.sql("""
				INSERT INTO airport_settings (icao_code, name, iata_code, timezone)
				VALUES ('KSYN', 'Synthetic Field', :iata, 'America/New_York')
				""").param("iata", iataCode).update();

		HttpResponse<String> response = get(administratorHeaders());

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$")).containsOnlyKeys("data", "meta");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data"))
				.containsOnlyKeys("icaoCode", "name", "iataCode", "timezone", "createdAt", "updatedAt")
				.containsEntry("icaoCode", "KSYN").containsEntry("name", "Synthetic Field")
				.containsEntry("iataCode", iataCode).containsEntry("timezone", "America/New_York");
		assertStoredTime(response, "$.data.createdAt", "created_at");
		assertStoredTime(response, "$.data.updatedAt", "updated_at");
		assertThat(JsonPath.<String>read(response.body(), "$.meta.requestId"))
				.isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
		assertThat(JsonPath.<String>read(response.body(), "$.meta.timestamp")).endsWith("Z");
	}

	@Test
	void settingsThatWereNeverSavedAreNotFound() throws Exception {
		assertRefused(get(administratorHeaders()), 404, "AIRPORT_SETTINGS_NOT_FOUND");
	}

	@Test
	void aRequestWithoutASessionIsRefused() throws Exception {
		assertRefused(get(Map.of()), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void aWorkerWithoutTheCapabilityIsRefused() throws Exception {
		assertRefused(get(SignInFixture.sessionHeaders(this.jdbc, this.sessions)), 403, "CAPABILITY_REQUIRED");
	}

	@Test
	void aViewerIsRefused() throws Exception {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("UPDATE workers SET role_name = 'VIEWER'").update();

		assertRefused(get(headers), 403, "CAPABILITY_REQUIRED");
	}

	@Test
	void aRefusedRequestLeavesOneDeniedRecord() throws Exception {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		long before = lastAuditEvent();

		HttpResponse<String> response = get(headers);

		assertRefused(response, 403, "CAPABILITY_REQUIRED");
		assertThat(this.jdbc.sql("""
				SELECT action, outcome, reason, error_code, request_id FROM audit_events
				WHERE audit_event_id > :before AND outcome = 'denied'
				""").param("before", before).query().listOfRows()).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "CAPABILITY_CHECK")
						.containsEntry("reason", "Missing capability ADMINISTRATION_READ")
						.containsEntry("error_code", "CAPABILITY_REQUIRED")
						.containsEntry("request_id", response.headers().firstValue("X-Request-Id").orElseThrow()));
	}

	@Test
	void anAdministratorSavesTheSettingsAndThenChangesThem() throws Exception {
		Map<String, String> headers = administratorHeaders();

		HttpResponse<String> first = put(headers, body("icaoCode", "\" ksyn \"", "iataCode", "\"syn\""));

		assertSaved(first, "KSYN", "Synthetic Field", "SYN", "America/New_York");
		assertThat(this.jdbc.sql("SELECT icao_code FROM airport_settings").query(String.class).single())
				.isEqualTo("KSYN");

		HttpResponse<String> change = put(headers,
				body("name", "\"Renamed Field\"", "iataCode", "null", "timezone", "\"US/Eastern\""));

		assertSaved(change, "KSYN", "Renamed Field", null, "US/Eastern");
		assertThat(JsonPath.<Map<String, Object>>read(get(headers).body(), "$.data"))
				.isEqualTo(JsonPath.<Map<String, Object>>read(change.body(), "$.data"));
	}

	@Test
	void theLongestNameAndReasonAreAccepted() throws Exception {
		// Characters outside the basic plane count once each, as in the database.
		String name = "\uD83D\uDEEB".repeat(160);

		HttpResponse<String> response = put(administratorHeaders(),
				body("name", "\" " + name + " \"", "reason", "\"" + "r".repeat(500) + "\""));

		assertSaved(response, "KSYN", name, null, "America/New_York");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
			icaoCode |
			icaoCode | null
			icaoCode | "  "
			icaoCode | "KSY"
			icaoCode | "KS-N"
			icaoCode | "KS\\u0131N"
			icaoCode | "K\\u017FYN"
			name     |
			name     | null
			name     | "  "
			name     | "Nul\\u0000Field"
			iataCode |
			iataCode | ""
			iataCode | "  "
			iataCode | "SY"
			iataCode | "S\\u0131N"
			iataCode | "\\u017FYN"
			timezone |
			timezone | null
			timezone | "  "
			timezone | "+05:00"
			timezone | "Mars/Olympus_Mons"
			reason   |
			reason   | null
			reason   | "  "
			reason   | "Nul\\u0000"
			""")
	void anUnacceptableFieldIsRefusedByName(String field, String value) throws Exception {
		assertFieldRefused(field, value);
	}

	@Test
	void aNameOrReasonThatIsTooLongIsRefused() throws Exception {
		assertFieldRefused("name", "\"" + "n".repeat(161) + "\"");
		assertFieldRefused("reason", "\"" + "r".repeat(501) + "\"");
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "null", "{", "{\"elevation\": 12}", "{\"name\": []}"})
	void aBodyThatIsNotTheSettingsIsRefused(String body) throws Exception {
		Map<String, String> headers = administratorHeaders();
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> before = storedSettings();

		HttpResponse<String> response = put(headers, body);

		assertRefused(response, 400, "INVALID_REQUEST");
		assertThat(storedSettings()).isEqualTo(before);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
			icaoCode | 1234
			icaoCode | true
			name     | 5
			name     | true
			iataCode | 123
			iataCode | true
			iataCode | {}
			timezone | 5
			timezone | true
			reason   | 5
			reason   | true
			""")
	void aValueThatIsNotAStringIsRefused(String field, String value) throws Exception {
		Map<String, String> headers = administratorHeaders();
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> before = storedSettings();

		HttpResponse<String> response = put(headers, body(field, value));

		assertRefused(response, 400, "INVALID_REQUEST");
		assertThat(storedSettings()).isEqualTo(before);
	}

	@Test
	void anUnacceptableResponseTypeSavesNothing() throws Exception {
		Map<String, String> headers = new HashMap<>(administratorHeaders());
		headers.put("Accept", "text/plain");

		assertRefused(put(headers, body()), 406, "NOT_ACCEPTABLE");
		assertThat(storedSettings()).isEmpty();
	}

	@Test
	void aViewersUpdateIsRefusedAndLeavesOneDeniedRecord() throws Exception {
		assertSaved(put(administratorHeaders(), body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> stored = storedSettings();
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		long viewer = lastWorker();
		this.jdbc.sql("UPDATE workers SET role_name = 'VIEWER' WHERE worker_id = :worker").param("worker", viewer)
				.update();
		long before = lastAuditEvent();

		HttpResponse<String> response = put(headers, body("name", "\"Renamed Field\""));

		assertRefused(response, 403, "CAPABILITY_REQUIRED");
		assertThat(storedSettings()).isEqualTo(stored);
		assertThat(this.jdbc.sql("""
				SELECT action, outcome, actor_worker_id, error_code, request_id FROM audit_events
				WHERE audit_event_id > :before AND outcome = 'denied'
				""").param("before", before).query().listOfRows()).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "CONFIGURATION_CHANGE")
						.containsEntry("actor_worker_id", viewer).containsEntry("error_code", "CAPABILITY_REQUIRED")
						.containsEntry("request_id", response.headers().firstValue("X-Request-Id").orElseThrow()));
	}

	// A null value leaves the header out. Without a cookie there is no session.
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			Cookie       |                      | 401 | AUTHENTICATION_REQUIRED
			X-CSRF-Token |                      | 403 | CSRF_TOKEN_INVALID
			X-CSRF-Token | wrong                | 403 | CSRF_TOKEN_INVALID
			Origin       |                      | 403 | CSRF_ORIGIN_DENIED
			Origin       | https://evil.example | 403 | CORS_ORIGIN_DENIED
			""")
	void anUpdateThatCannotBeTrustedChangesNothing(String header, String value, int status, String code)
			throws Exception {
		Map<String, String> headers = new HashMap<>(administratorHeaders());
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> stored = storedSettings();
		if (value == null) {
			headers.remove(header);
		} else {
			headers.put(header, value);
		}

		assertRefused(put(headers, body("name", "\"Renamed Field\"")), status, code);
		assertThat(storedSettings()).isEqualTo(stored);
	}

	@Test
	void anUpdateNamingAnotherAirportIsRefused() throws Exception {
		Map<String, String> headers = administratorHeaders();
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> stored = storedSettings();

		HttpResponse<String> response = put(headers, body("icaoCode", "\"KOTH\"", "name", "\"Other Field\""));

		assertRefused(response, 409, "AIRPORT_ALREADY_CONFIGURED");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$")).containsOnlyKeys("error");
		assertThat(storedSettings()).hasSize(1).isEqualTo(stored);
	}

	@Test
	void aSuccessfulUpdateRecordsWhoChangedWhatAndWhy() throws Exception {
		Map<String, String> headers = administratorHeaders();
		long administrator = lastWorker();
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		long before = lastAuditEvent();

		HttpResponse<String> response = put(headers,
				body("name", "\"Renamed Field\"", "iataCode", "\"SYN\"", "reason", "\" Synthetic rename \""));

		assertSaved(response, "KSYN", "Renamed Field", "SYN", "America/New_York");
		assertThat(this.jdbc.sql("""
				SELECT outcome, actor_worker_id, reason, request_id, array_to_string(changed_fields, ',') AS changed,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE audit_event_id > :before AND action = 'CONFIGURATION_CHANGE'
				""").param("before", before).query().listOfRows()).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("outcome", "success")
						.containsEntry("actor_worker_id", administrator).containsEntry("reason", "Synthetic rename")
						.containsEntry("request_id", response.headers().firstValue("X-Request-Id").orElseThrow())
						.containsEntry("changed", "name,iataCode")
						.containsEntry("before_text", "{\"name\": \"Synthetic Field\", \"iataCode\": null}")
						.containsEntry("after_text", "{\"name\": \"Renamed Field\", \"iataCode\": \"SYN\"}"));
	}

	private void assertFieldRefused(String field, String value) throws Exception {
		Map<String, String> headers = administratorHeaders();
		assertSaved(put(headers, body()), "KSYN", "Synthetic Field", null, "America/New_York");
		List<Map<String, Object>> before = storedSettings();

		HttpResponse<String> response = put(headers, body(field, value));

		assertRefused(response, 400, "REQUEST_VALIDATION_FAILED");
		assertThat(JsonPath.<List<String>>read(response.body(), "$.error.fieldErrors[*].field")).containsOnly(field);
		assertThat(response.body()).doesNotContainIgnoringCase("airport_settings").doesNotContain("SQL");
		assertThat(storedSettings()).isEqualTo(before);
	}

	// Valid settings with the given name and JSON value pairs applied; a null value
	// leaves the property out.
	private static String body(String... changes) {
		Map<String, String> properties = new LinkedHashMap<>();
		properties.put("icaoCode", "\"KSYN\"");
		properties.put("name", "\"Synthetic Field\"");
		properties.put("iataCode", "null");
		properties.put("timezone", "\"America/New_York\"");
		properties.put("reason", "\"Synthetic reason\"");
		for (int index = 0; index < changes.length; index += 2) {
			properties.put(changes[index], changes[index + 1]);
		}
		return properties.entrySet().stream().filter(property -> property.getValue() != null)
				.map(property -> "\"" + property.getKey() + "\": " + property.getValue())
				.collect(Collectors.joining(", ", "{", "}"));
	}

	private HttpResponse<String> put(Map<String, String> headers, String body) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + "/api/v1/airport-settings"))
				.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private List<Map<String, Object>> storedSettings() {
		return this.jdbc.sql("SELECT * FROM airport_settings").query().listOfRows();
	}

	private static void assertSaved(HttpResponse<String> response, String icaoCode, String name, String iataCode,
			String timezone) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$")).containsOnlyKeys("data", "meta");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data"))
				.containsOnlyKeys("icaoCode", "name", "iataCode", "timezone", "createdAt", "updatedAt")
				.containsEntry("icaoCode", icaoCode).containsEntry("name", name).containsEntry("iataCode", iataCode)
				.containsEntry("timezone", timezone);
	}

	private long lastAuditEvent() {
		return this.jdbc.sql("SELECT coalesce(max(audit_event_id), 0) FROM audit_events").query(Long.class).single();
	}

	private long lastWorker() {
		return this.jdbc.sql("SELECT max(worker_id) FROM workers").query(Long.class).single();
	}

	// The fixture signs in a worker without capabilities; the role is read on each
	// request.
	private Map<String, String> administratorHeaders() {
		Map<String, String> headers = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		this.jdbc.sql("UPDATE workers SET role_name = 'ADMINISTRATOR'").update();
		return headers;
	}

	private HttpResponse<String> get(Map<String, String> headers) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + "/api/v1/airport-settings"));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private void assertStoredTime(HttpResponse<String> response, String path, String column) {
		String time = JsonPath.read(response.body(), path);
		assertThat(time).endsWith("Z");
		assertThat(Instant.parse(time)).isEqualTo(this.jdbc.sql("SELECT " + column + " FROM airport_settings")
				.query((row, number) -> row.getTimestamp(1).toInstant()).single());
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(JsonPath.<String>read(response.body(), "$.error.code")).isEqualTo(code);
	}
}
