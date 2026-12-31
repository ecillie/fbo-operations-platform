package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.identity.IdentityService;
import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.identity.internal.SignInFixture.Browser;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
@Import(SessionAuthenticationIntegrationTests.ActorController.class)
class SessionAuthenticationIntegrationTests {

	private static final String ACTOR_PATH = "/api/v1/test-actor";

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@LocalManagementPort
	private int managementPort;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	private Browser browser;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	@BeforeEach
	void openABrowser() {
		this.browser = new Browser(this.port);
	}

	@ParameterizedTest
	@ValueSource(strings = {ACTOR_PATH, "/api/v1/nothing-here", "/", "/error", "/actuator", "/auth/login/"})
	void aRequestWithoutASessionIsRefused(String path) throws Exception {
		assertUnauthenticated(this.browser.get(path));
		assertThat(this.browser.cookies).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {"POST", "PUT", "DELETE", "HEAD", "OPTIONS"})
	void noMethodAvoidsTheSession(String method) throws Exception {
		assertThat(send(method, "/auth/login").statusCode()).isEqualTo(401);
		assertThat(send(method, ACTOR_PATH).statusCode()).isEqualTo(401);
	}

	@Test
	void aRefusedPageRequestIsNotSentToSignIn() throws Exception {
		assertUnauthenticated(send("GET", ACTOR_PATH, "Accept", "text/html"));
	}

	@Test
	void aValueTheServerNeverIssuedIsRefused() throws Exception {
		for (String value : List.of("x".repeat(43), "synthetic", "")) {
			this.browser.cookies.put(BrowserCookies.SESSION, value);

			HttpResponse<String> response = this.browser.get(ACTOR_PATH);

			assertUnauthenticated(response);
			assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
		}
	}

	@Test
	void aRevokedSessionIsRefusedOnTheNextRequest() throws Exception {
		CreatedSession session = signIn("Line Technician");
		assertThat(this.browser.get(ACTOR_PATH).statusCode()).isEqualTo(200);

		this.sessions.revoke(session.sessionId(), null);

		assertUnauthenticated(this.browser.get(ACTOR_PATH));
	}

	@ParameterizedTest
	@ValueSource(strings = {"ADMINISTRATOR", "DISPATCHER", "FUEL_MANAGER", "WORKFORCE_MANAGER", "OPERATOR", "VIEWER"})
	void aSeededRoleHasExactlyItsRecordedCapabilities(String role) throws Exception {
		signIn(role);
		Set<Capability> recorded = recordedCapabilities(role);

		assertThat(recorded).isNotEmpty();
		assertActorHas(recorded);
	}

	@Test
	void theNextRequestReflectsAChangedRoleOrMapping() throws Exception {
		signIn("DISPATCHER");
		assertActorHas(recordedCapabilities("DISPATCHER"));

		// A role of its own, so that no other test sees the mapping change.
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Synthetic Grantee')").update();
		this.jdbc.sql("UPDATE workers SET role_name = 'Synthetic Grantee' WHERE worker_id = :id")
				.param("id", workerId()).update();
		assertActorHas(Set.of());

		this.jdbc.sql("INSERT INTO role_capabilities VALUES ('Synthetic Grantee', 'FUEL_READ')").update();
		assertActorHas(Set.of(Capability.FUEL_READ));

		this.jdbc.sql("DELETE FROM role_capabilities WHERE role_name = 'Synthetic Grantee'").update();
		assertActorHas(Set.of());
	}

	@Test
	void anAsynchronousAnswerStillHasTheSession() throws Exception {
		signIn("Line Technician");

		HttpResponse<String> response = this.browser.get(ACTOR_PATH + "/async");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("worker:" + workerId());
	}

	@Test
	void anIdentityLinkRecordsTheWorkerWhoChangedIt() throws Exception {
		// Another administrator can still sign in, so the link may be disabled.
		this.jdbc.sql("""
				WITH other AS (
				    INSERT INTO workers (role_name, first_name, last_name)
				    VALUES ('ADMINISTRATOR', 'Synthetic', 'Other') RETURNING worker_id)
				INSERT INTO worker_identities (worker_id, issuer, subject)
				SELECT worker_id, 'https://issuer.example.test', :subject FROM other
				""").param("subject", UUID.randomUUID().toString()).update();
		// Created last: the tests take the newest worker to be the signed-in one.
		signIn("ADMINISTRATOR");

		HttpResponse<String> linked = this.browser.get(ACTOR_PATH + "/link");
		assertThat(linked.statusCode()).isEqualTo(200);
		assertChangedByTheWorker(linked, "IDENTITY_LINK");

		this.jdbc.sql("UPDATE worker_identities SET updated_by_worker_id = NULL").update();
		HttpResponse<String> disabled = this.browser.get(ACTOR_PATH + "/disable?id=" + linked.body());
		assertThat(disabled.statusCode()).isEqualTo(200);
		assertChangedByTheWorker(disabled, "IDENTITY_DISABLE");
	}

	@Test
	void aDeniedChangeRecordsTheWorker() throws Exception {
		signIn("Line Technician");

		HttpResponse<String> response = this.browser.get(ACTOR_PATH + "/link");

		assertThat(response.statusCode()).isEqualTo(403);
		assertThat(SignInFixture.events(this.jdbc, response)).singleElement().satisfies(event -> assertThat(event)
				.containsEntry("outcome", "denied").containsEntry("actor_worker_id", workerId()));
	}

	@Test
	void aRotatedSessionReachesTheBrowserInTheSameResponse() throws Exception {
		CreatedSession session = signIn("Line Technician");
		this.jdbc.sql("UPDATE application_sessions SET rotation_required = TRUE WHERE application_session_id = :id")
				.param("id", session.sessionId()).update();

		HttpResponse<String> response = this.browser.get(ACTOR_PATH);

		assertThat(response.statusCode()).isEqualTo(200);
		String value = this.browser.cookies.get(BrowserCookies.SESSION);
		assertThat(value).isNotEqualTo(session.value());
		assertThat(response.headers().allValues("Set-Cookie"))
				.containsExactly("__Host-fbo_session=" + value + "; Path=/; Secure; HttpOnly; SameSite=Lax");
		assertThat(SignInFixture.events(this.jdbc, response)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "SESSION_ROTATE")
						.containsEntry("source_network_class", "LOOPBACK")
						.containsEntry("actor_worker_id", workerId()));
		HttpResponse<String> next = this.browser.get(ACTOR_PATH);
		assertThat(next.statusCode()).isEqualTo(200);
		assertThat(next.headers().allValues("Set-Cookie")).isEmpty();
	}

	@Test
	void everyLogLineOfTheRequestNamesTheWorkerOnly(CapturedOutput output) throws Exception {
		CreatedSession session = signIn("Line Technician");

		List<String> lines = logLines(output, this.browser.get(ACTOR_PATH));

		assertThat(lines).hasSize(3).allSatisfy(line -> assertThat(line).contains("\"workerId\":\"" + workerId() + "\"")
				.doesNotContain("sessionId", "Line Technician", "worker:"));
		assertThat(output).doesNotContain(session.value());

		this.browser.cookies.clear();
		assertThat(logLines(output, this.browser.get(ACTOR_PATH))).singleElement().asString()
				.doesNotContain("workerId");
	}

	@Test
	void healthAnswersOnlyOnTheManagementPort() throws Exception {
		signIn("ADMINISTRATOR");

		assertThat(new Browser(this.managementPort).get("/actuator/health/liveness").statusCode()).isEqualTo(200);
		assertThat(new Browser(this.managementPort).get("/actuator/health/readiness").statusCode()).isEqualTo(200);
		assertThat(this.browser.get("/actuator/health/liveness").statusCode()).isEqualTo(404);
	}

	@Test
	void aPathTheFirewallRejectsIsABadRequest() throws Exception {
		HttpResponse<String> response = this.browser.get("/api/v1/test-actor;synthetic=1");

		assertThat(response.statusCode()).isEqualTo(400);
	}

	private CreatedSession signIn(String role) {
		CreatedSession session = this.sessions.create(SignInFixture.worker(this.jdbc, role), null);
		this.browser.cookies.put(BrowserCookies.SESSION, session.value());
		return session;
	}

	/** Each test signs in the newest worker. */
	private long workerId() {
		return this.jdbc.sql("SELECT max(worker_id) FROM workers").query(Long.class).single();
	}

	private Set<Capability> recordedCapabilities(String role) {
		return this.jdbc.sql("SELECT capability FROM role_capabilities WHERE role_name = :role").param("role", role)
				.query(String.class).list().stream().map(Capability::valueOf).collect(Collectors.toSet());
	}

	private void assertActorHas(Set<Capability> capabilities) throws Exception {
		HttpResponse<String> response = this.browser.get(ACTOR_PATH);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body())
				.isEqualTo("worker:" + workerId() + " " + workerId() + " " + new TreeSet<>(capabilities));
	}

	private void assertChangedByTheWorker(HttpResponse<String> response, String action) {
		assertThat(SignInFixture.events(this.jdbc, response)).filteredOn(event -> action.equals(event.get("action")))
				.singleElement().satisfies(event -> assertThat(event).containsEntry("actor_worker_id", workerId()));
		assertThat(this.jdbc.sql("SELECT updated_by_worker_id FROM worker_identities WHERE worker_id = :worker")
				.param("worker", workerId()).query(Long.class).single()).isEqualTo(workerId());
	}

	private static void assertUnauthenticated(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
		String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
		assertThat(response.body()).contains("\"status\":401", "\"code\":\"AUTHENTICATION_REQUIRED\"",
				"\"requestId\":\"" + requestId + "\"");
	}

	private HttpResponse<String> send(String method, String path, String... headers) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path))
				.method(method, HttpRequest.BodyPublishers.noBody());
		if (headers.length > 0) {
			request.headers(headers);
		}
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	// The completed-request line, always the last, follows the response.
	private static List<String> logLines(CapturedOutput output, HttpResponse<String> response) {
		String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (true) {
			List<String> lines = output.getOut().lines().filter(line -> line.contains(requestId)).toList();
			if (lines.stream().anyMatch(line -> line.contains("http.request.completed"))) {
				return lines;
			}
			assertThat(Instant.now()).as("the request was never logged").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	@RestController
	@RequestMapping(ACTOR_PATH)
	static class ActorController {

		private final IdentityService identities;

		ActorController(IdentityService identities) {
			this.identities = identities;
		}

		@GetMapping
		String actor(ActorContext actor) {
			LoggerFactory.getLogger(ActorController.class).info("A platform line");
			LoggerFactory.getLogger("org.example.framework").info("A framework line");
			return actor.subject() + " " + actor.workerId() + " " + new TreeSet<>(actor.capabilities());
		}

		@GetMapping("/async")
		Callable<String> later(ActorContext actor) {
			return actor::subject;
		}

		@GetMapping("/link")
		String link(ActorContext actor) {
			IdentityLink link = this.identities.link("https://issuer.example.test", UUID.randomUUID().toString(),
					actor.workerId(), "setup", actor);
			return Long.toString(link.workerIdentityId());
		}

		@GetMapping("/disable")
		void disable(long id, ActorContext actor) {
			this.identities.disable(id, "left", actor);
		}
	}
}
