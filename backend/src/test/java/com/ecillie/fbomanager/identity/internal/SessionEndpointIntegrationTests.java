package com.ecillie.fbomanager.identity.internal;

import static com.ecillie.fbomanager.identity.internal.SignInFixture.ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.identity.internal.SignInFixture.Browser;
import com.ecillie.fbomanager.shared.AirportTime;
import com.ecillie.fbomanager.shared.AuthenticationProperties;
import com.jayway.jsonpath.JsonPath;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Nothing listens on the provider's port. */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0", "fbo.auth.oidc.issuer=http://127.0.0.1:1/realms/down"})
@Import(SessionEndpointIntegrationTests.ChangeController.class)
class SessionEndpointIntegrationTests {

	private static final String SESSION_PATH = "/api/v1/session";
	private static final String CHANGE_PATH = "/api/v1/test-change";
	private static final String LOGOUT_PATH = "/auth/logout";
	private static final String PREVIOUS_KEY = key(2);

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	@Autowired
	private ChangeController changes;

	@Autowired
	private AirportTime airportTime;

	private Browser browser;
	private long workerId;
	private CreatedSession session;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
		registry.add("fbo.auth.session.previous-key", () -> PREVIOUS_KEY);
	}

	@BeforeEach
	void signIn() {
		signIn("Line Technician");
	}

	@Test
	void theSessionNamesTheWorkerTheRoleAndTheCapabilities() throws Exception {
		HttpResponse<String> response = this.browser.get(SESSION_PATH);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$")).containsOnlyKeys("data", "meta");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.data"))
				.containsOnlyKeys("workerId", "role", "capabilities", "csrfToken", "airportTimezone")
				.containsEntry("workerId", Long.toString(this.workerId)).containsEntry("role", "Line Technician")
				.containsEntry("capabilities", List.of())
				.containsEntry("airportTimezone", this.airportTime.zoneId().getId());
		assertThat(JsonPath.<String>read(response.body(), "$.meta.requestId"))
				.isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
		assertThat(JsonPath.<String>read(response.body(), "$.meta.timestamp")).endsWith("Z");

		signIn("ADMINISTRATOR");
		assertThat(JsonPath.<List<String>>read(this.browser.get(SESSION_PATH).body(), "$.data.capabilities"))
				.containsExactly("ADMINISTRATION_READ", "ADMINISTRATION_WRITE", "AIRCRAFT_READ", "AIRCRAFT_WRITE",
						"PARKING_READ", "PARKING_WRITE", "VISITS_READ", "VISITS_WRITE", "SERVICES_READ",
						"SERVICES_WRITE", "FLEET_READ", "FLEET_WRITE", "FUEL_READ", "FUEL_WRITE", "WORKFORCE_READ",
						"WORKFORCE_WRITE", "TASKS_READ", "TASKS_WRITE", "OPERATIONS_READ");

		signIn("VIEWER");
		assertThat(JsonPath.<String>read(this.browser.get(SESSION_PATH).body(), "$.data.airportTimezone"))
				.isEqualTo(this.airportTime.zoneId().getId());
	}

	@Test
	void theSessionEndpointNeedsASession() throws Exception {
		this.browser.cookies.clear();

		assertRefused(this.browser.get(SESSION_PATH), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void theTokenIsTheSameInEveryTabAndDiffersBetweenSessions(CapturedOutput output) throws Exception {
		String token = fetchToken();

		assertThat(fetchToken()).isEqualTo(token);
		assertThat(change(ORIGIN, token).statusCode()).isEqualTo(200);
		assertThat(this.sessions.create(this.workerId, null).value())
				.satisfies(other -> assertThat(this.sessions.csrfToken(other)).isNotEqualTo(token));
		assertThat(output).doesNotContain(token, this.session.value());
		assertThat(this.jdbc.sql("SELECT count(*) FROM application_sessions WHERE :token IN (session_hash, csrf_hash)")
				.param("token", token).query(Long.class).single()).isZero();
	}

	@Test
	void theTokenChangesWhenTheSessionValueRotates() throws Exception {
		String before = fetchToken();
		requireRotation();

		// The response that rotates the value already carries the new value's token.
		String after = fetchToken();

		assertThat(this.browser.cookies.get(BrowserCookies.SESSION)).isNotEqualTo(this.session.value());
		assertThat(after).isNotEqualTo(before);
		assertRefused(change(ORIGIN, before), 403, "CSRF_TOKEN_INVALID");
		assertThat(change(ORIGIN, after).statusCode()).isEqualTo(200);
	}

	@Test
	void anUnsafeRequestThatRotatesTheValueKeepsItsToken() throws Exception {
		String token = fetchToken();
		requireRotation();

		assertThat(change(ORIGIN, token).statusCode()).isEqualTo(200);
		assertRefused(change(ORIGIN, token), 403, "CSRF_TOKEN_INVALID");
	}

	@Test
	void aTokenOfThePreviousKeyIsAcceptedAndOfAnyOtherKeyRefused() throws Exception {
		assertThat(change(ORIGIN, tokenWithKey(PREVIOUS_KEY)).statusCode()).isEqualTo(200);
		assertRefused(change(ORIGIN, tokenWithKey(key(3))), 403, "CSRF_TOKEN_INVALID");
	}

	@ParameterizedTest
	@ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
	void anUnsafeRequestWithoutItsTokenOrOriginChangesNothing(String method) throws Exception {
		String token = fetchToken();
		String otherToken = this.sessions.csrfToken(this.sessions.create(this.workerId, null).value());
		int before = this.changes.count.get();

		assertRefused(send(method, CHANGE_PATH, ORIGIN, null), 403, "CSRF_TOKEN_INVALID");
		assertRefused(send(method, CHANGE_PATH, ORIGIN, ""), 403, "CSRF_TOKEN_INVALID");
		assertRefused(send(method, CHANGE_PATH, ORIGIN, otherToken), 403, "CSRF_TOKEN_INVALID");
		assertRefused(send(method, CHANGE_PATH, null, token), 403, "CSRF_ORIGIN_DENIED");
		assertRefused(send(method, CHANGE_PATH, "null", token), 403, "CORS_ORIGIN_DENIED");
		assertRefused(send(method, CHANGE_PATH, "https://evil.example", token), 403, "CORS_ORIGIN_DENIED");

		assertThat(this.changes.count).hasValue(before);
	}

	@Test
	void theFirewallRejectsAMethodItDoesNotKnow() throws Exception {
		int before = this.changes.count.get();

		assertThat(send("PROPFIND", CHANGE_PATH, ORIGIN, fetchToken()).statusCode()).isEqualTo(400);

		assertThat(this.changes.count).hasValue(before);
	}

	@ParameterizedTest
	@ValueSource(strings = {"GET", "HEAD", "OPTIONS"})
	void aSafeRequestNeedsNoToken(String method) throws Exception {
		assertThat(send(method, CHANGE_PATH, null, null).statusCode()).isEqualTo(200);
	}

	@Test
	void logoutEndsTheSessionWhileTheProviderIsDown() throws Exception {
		assertThat(new Browser(this.port).get("/auth/login").headers().firstValue("Location"))
				.hasValue("/sign-in-required?reason=unavailable");
		String token = fetchToken();

		HttpResponse<String> response = send("POST", LOGOUT_PATH, ORIGIN, token);

		assertThat(response.statusCode()).isEqualTo(204);
		assertThat(response.headers().allValues("Set-Cookie")).singleElement().asString()
				.startsWith("__Host-fbo_session=; Path=/; Max-Age=0; ").endsWith("; Secure; HttpOnly; SameSite=Lax")
				.doesNotContain("Domain");
		assertThat(this.browser.cookies).isEmpty();
		assertThat(SignInFixture.events(this.jdbc, response)).extracting(event -> event.get("action"))
				.containsExactly("SESSION_REVOKE", "SIGN_OUT");
		assertThat(SignInFixture.events(this.jdbc, response)).allSatisfy(event -> assertThat(event)
				.containsEntry("outcome", "success").containsEntry("actor_worker_id", this.workerId)
				.containsEntry("source_network_class", "LOOPBACK"));

		this.browser.cookies.put(BrowserCookies.SESSION, this.session.value());
		assertRefused(this.browser.get(SESSION_PATH), 401, "AUTHENTICATION_REQUIRED");
		assertRefused(send("POST", LOGOUT_PATH, ORIGIN, token), 401, "AUTHENTICATION_REQUIRED");
	}

	@Test
	void aLogoutThatRotatesTheValueStillClearsTheCookie() throws Exception {
		String token = fetchToken();
		requireRotation();

		assertThat(send("POST", LOGOUT_PATH, ORIGIN, token).statusCode()).isEqualTo(204);

		assertThat(this.browser.cookies).isEmpty();
		assertThat(revoked()).isTrue();
	}

	@Test
	void aForgedLogoutLeavesTheSession() throws Exception {
		String token = fetchToken();

		assertRefused(send("POST", LOGOUT_PATH, ORIGIN, null), 403, "CSRF_TOKEN_INVALID");
		assertRefused(send("POST", LOGOUT_PATH, null, token), 403, "CSRF_ORIGIN_DENIED");
		assertRefused(send("POST", LOGOUT_PATH, "https://evil.example", token), 403, "CSRF_ORIGIN_DENIED");
		assertThat(this.browser.get(LOGOUT_PATH).statusCode()).isEqualTo(404);

		assertThat(this.browser.cookies).containsEntry(BrowserCookies.SESSION, this.session.value());
		assertThat(revoked()).isFalse();
	}

	@Test
	void aLogoutWhoseAuditRowCannotBeStoredLeavesTheSession() throws Exception {
		String token = fetchToken();
		this.jdbc.sql(
				"ALTER TABLE audit_events ADD CONSTRAINT synthetic_block_ck CHECK (action <> 'SIGN_OUT') NOT VALID")
				.update();
		HttpResponse<String> response;
		try {
			response = send("POST", LOGOUT_PATH, ORIGIN, token);
		} finally {
			this.jdbc.sql("ALTER TABLE audit_events DROP CONSTRAINT synthetic_block_ck").update();
		}

		assertRefused(response, 422, "DOMAIN_RULE_VIOLATION");
		assertThat(this.browser.cookies).containsEntry(BrowserCookies.SESSION, this.session.value());
		assertThat(revoked()).isFalse();
		assertThat(SignInFixture.events(this.jdbc, response)).isEmpty();
	}

	private void signIn(String role) {
		this.browser = new Browser(this.port);
		this.workerId = SignInFixture.worker(this.jdbc, role);
		this.session = this.sessions.create(this.workerId, null);
		this.browser.cookies.put(BrowserCookies.SESSION, this.session.value());
	}

	private String fetchToken() throws Exception {
		return JsonPath.read(this.browser.get(SESSION_PATH).body(), "$.data.csrfToken");
	}

	private HttpResponse<String> change(String origin, String token) throws Exception {
		return send("POST", CHANGE_PATH, origin, token);
	}

	private HttpResponse<String> send(String method, String path, String origin, String token) throws Exception {
		Map<String, String> headers = new HashMap<>();
		if (origin != null) {
			headers.put("Origin", origin);
		}
		if (token != null) {
			headers.put(CsrfFilter.TOKEN_HEADER, token);
		}
		return this.browser.send(method, path, headers);
	}

	private void requireRotation() {
		this.jdbc.sql("UPDATE application_sessions SET rotation_required = TRUE WHERE application_session_id = :id")
				.param("id", this.session.sessionId()).update();
	}

	private boolean revoked() {
		return this.jdbc
				.sql("SELECT revoked_at IS NOT NULL FROM application_sessions WHERE application_session_id = :id")
				.param("id", this.session.sessionId()).query(Boolean.class).single();
	}

	private String tokenWithKey(String key) {
		return new SessionService(null, null, null, null,
				new AuthenticationProperties(null, new AuthenticationProperties.Session(key, null)))
				.csrfToken(this.session.value());
	}

	private static void assertRefused(HttpResponse<String> response, int status, String code) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$.error")).containsEntry("status", status)
				.containsEntry("code", code)
				.containsEntry("requestId", response.headers().firstValue("X-Request-Id").orElseThrow());
	}

	private static String key(int fill) {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, (byte) fill);
		return Base64.getEncoder().encodeToString(bytes);
	}

	@RestController
	static class ChangeController {

		private final AtomicInteger count = new AtomicInteger();

		@RequestMapping(CHANGE_PATH)
		void change() {
			this.count.incrementAndGet();
		}
	}
}
