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
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

	private long lastAuditEvent() {
		return this.jdbc.sql("SELECT coalesce(max(audit_event_id), 0) FROM audit_events").query(Long.class).single();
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
