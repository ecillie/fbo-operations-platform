package com.ecillie.fbomanager.identity.internal;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The browser and the database rows that tests with a signed-in worker share.
 */
public final class SignInFixture {

	/** The default of fbo.web.allowed-origin. */
	public static final String ORIGIN = "http://localhost:5173";

	static final String CALLBACK_PATH = "/login/oauth2/code/fbo";

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	private SignInFixture() {
	}

	public static PostgreSQLContainer postgres() {
		return new PostgreSQLContainer(POSTGRES_IMAGE).withDatabaseName("fbo_manager_test")
				.withUsername("fbo_sign_in_test").withPassword("sign-in-test-password");
	}

	public static void register(DynamicPropertyRegistry registry, PostgreSQLContainer postgres) {
		for (String prefix : List.of("fbo.database.", "spring.datasource.")) {
			registry.add(prefix + "url", postgres::getJdbcUrl);
			registry.add(prefix + "username", postgres::getUsername);
			registry.add(prefix + "password", postgres::getPassword);
		}
		registry.add("spring.flyway.url", postgres::getJdbcUrl);
		registry.add("spring.flyway.user", postgres::getUsername);
		registry.add("spring.flyway.password", postgres::getPassword);
		registry.add("spring.flyway.placeholders.applicationRole", postgres::getUsername);
	}

	static long worker(JdbcClient jdbc) {
		return worker(jdbc, "Line Technician");
	}

	static long worker(JdbcClient jdbc, String role) {
		jdbc.sql("INSERT INTO roles (name) VALUES (:role) ON CONFLICT DO NOTHING").param("role", role).update();
		return jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name, email)
				VALUES (:role, 'Synthetic', 'Worker', :email) RETURNING worker_id
				""").param("role", role).param("email", UUID.randomUUID() + "@example.test").query(Long.class).single();
	}

	/** The headers a browser sends with an unsafe request in a new session. */
	public static Map<String, String> sessionHeaders(JdbcClient jdbc, SessionService sessions) {
		String value = sessions.create(worker(jdbc), null).value();
		return Map.of("Cookie", BrowserCookies.SESSION + "=" + value, "Origin", ORIGIN, CsrfFilter.TOKEN_HEADER,
				sessions.csrfToken(value));
	}

	static void link(JdbcClient jdbc, String issuer, String subject, long workerId) {
		jdbc.sql("INSERT INTO worker_identities (worker_id, issuer, subject) VALUES (:worker, :issuer, :subject)")
				.param("worker", workerId).param("issuer", issuer).param("subject", subject).update();
	}

	/** Audit events cannot be deleted, so a test reads those of its own request. */
	static List<Map<String, Object>> events(JdbcClient jdbc, HttpResponse<?> response) {
		return jdbc.sql("""
				SELECT action, outcome, actor_subject, actor_worker_id, provider_issuer, provider_subject_hash,
				    source_network_class, error_code
				FROM audit_events WHERE request_id = :request ORDER BY action
				""").param("request", response.headers().firstValue("X-Request-Id").orElseThrow()).query().listOfRows();
	}

	static long sessions(JdbcClient jdbc) {
		return jdbc.sql("SELECT count(*) FROM application_sessions").query(Long.class).single();
	}

	static Map<String, String> query(URI uri) {
		Map<String, String> parameters = new LinkedHashMap<>();
		for (String pair : uri.getRawQuery().split("&")) {
			String[] parts = pair.split("=", 2);
			parameters.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return parameters;
	}

	/** Holds cookies as a browser does, and follows no redirect. */
	static final class Browser {

		private final int port;
		final Map<String, String> cookies = new LinkedHashMap<>();

		Browser(int port) {
			this.port = port;
		}

		HttpResponse<String> get(String pathAndQuery) throws Exception {
			return send("GET", pathAndQuery, Map.of());
		}

		HttpResponse<String> send(String method, String pathAndQuery, Map<String, String> headers) throws Exception {
			var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + pathAndQuery))
					.method(method, HttpRequest.BodyPublishers.noBody());
			headers.forEach(request::header);
			if (!this.cookies.isEmpty()) {
				request.header("Cookie", this.cookies.entrySet().stream()
						.map(cookie -> cookie.getKey() + "=" + cookie.getValue()).collect(Collectors.joining("; ")));
			}
			try (var client = HttpClient.newHttpClient()) {
				var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
				response.headers().allValues("Set-Cookie").forEach(this::store);
				return response;
			}
		}

		/** Starts a sign-in and returns the authorization request. */
		URI login() throws Exception {
			return URI.create(get("/auth/login").headers().firstValue("Location").orElseThrow());
		}

		private void store(String header) {
			String[] cookie = header.split(";", 2)[0].split("=", 2);
			if (header.contains("Max-Age=0")) {
				this.cookies.remove(cookie[0]);
			} else {
				this.cookies.put(cookie[0], cookie[1]);
			}
		}
	}
}
