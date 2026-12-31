package com.ecillie.fbomanager.identity.internal;

import static com.ecillie.fbomanager.identity.internal.SignInFixture.CALLBACK_PATH;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.KeycloakProvider;
import com.ecillie.fbomanager.identity.internal.SignInFixture.Browser;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import java.net.URI;
import java.net.http.HttpResponse;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
@Import(SignInIntegrationTests.HttpSessions.class)
class SignInIntegrationTests {

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	@Autowired
	private HttpSessionCounter httpSessions;

	@Autowired
	private ApplicationContext context;

	private Browser browser;
	private long workerId;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
		registry.add("fbo.auth.oidc.issuer", KeycloakProvider::issuer);
		registry.add("fbo.auth.oidc.client-id", () -> KeycloakProvider.CLIENT_ID);
		registry.add("fbo.auth.oidc.client-secret", () -> KeycloakProvider.CLIENT_SECRET);
		registry.add("fbo.auth.oidc.redirect-uri", () -> KeycloakProvider.REDIRECT_URI);
	}

	@BeforeEach
	void linkAWorker() {
		this.browser = new Browser(this.port);
		this.jdbc.sql("DELETE FROM worker_identities").update();
		this.workerId = SignInFixture.worker(this.jdbc);
		SignInFixture.link(this.jdbc, KeycloakProvider.issuer(), KeycloakProvider.SUBJECT, this.workerId);
	}

	@Test
	void loginRedirectsToTheProviderWithPkce() throws Exception {
		HttpResponse<String> response = this.browser.get("/auth/login");

		assertThat(response.statusCode()).isEqualTo(302);
		URI location = URI.create(response.headers().firstValue("Location").orElseThrow());
		assertThat(location.toString()).startsWith(KeycloakProvider.issuer() + "/protocol/openid-connect/auth?");
		Map<String, String> parameters = SignInFixture.query(location);
		assertThat(parameters).containsEntry("response_type", "code").containsEntry("scope", "openid")
				.containsEntry("client_id", KeycloakProvider.CLIENT_ID)
				.containsEntry("redirect_uri", KeycloakProvider.REDIRECT_URI)
				.containsEntry("code_challenge_method", "S256");
		assertThat(parameters.get("code_challenge")).hasSize(43);
		// 128 bits take 22 base64 characters.
		assertThat(parameters.get("state")).hasSizeGreaterThanOrEqualTo(22);
		assertThat(parameters.get("nonce")).hasSizeGreaterThanOrEqualTo(22);
		assertThat(response.headers().allValues("Set-Cookie")).singleElement().asString()
				.startsWith("__Host-fbo_sign_in=").contains("; Path=/", "; Secure", "; HttpOnly", "; SameSite=Lax")
				.doesNotContain("Domain", parameters.get("state"), parameters.get("nonce"));
	}

	@Test
	void aLinkedWorkerEndsWithOnlyTheApplicationSession(CapturedOutput output) throws Exception {
		String callback = signInAtTheProvider();

		HttpResponse<String> response = this.browser.get(callback);

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/");
		assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
		assertThat(this.browser.cookies).containsOnlyKeys("__Host-fbo_session");
		String value = this.browser.cookies.get("__Host-fbo_session");
		assertThat(response.headers().allValues("Set-Cookie"))
				.contains("__Host-fbo_session=" + value + "; Path=/; Secure; HttpOnly; SameSite=Lax");
		assertThat(this.sessions.check(value, null).orElseThrow().workerId()).isEqualTo(this.workerId);
		assertThat(this.jdbc
				.sql("SELECT last_authenticated_at IS NOT NULL FROM worker_identities WHERE worker_id = :worker")
				.param("worker", this.workerId).query(Boolean.class).single()).isTrue();

		assertThat(this.httpSessions.created).hasValue(0);
		assertThat(this.context.getBeanNamesForType(OAuth2AuthorizedClientService.class)).isEmpty();
		assertThat(this.context.getBeanNamesForType(OAuth2AuthorizedClientRepository.class)).isEmpty();
		assertThat(this.context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
		Map<String, String> parameters = SignInFixture.query(URI.create(callback));
		assertThat(output).doesNotContain(value, parameters.get("code"), parameters.get("state"),
				KeycloakProvider.SUBJECT, KeycloakProvider.CLIENT_SECRET);
	}

	@Test
	void aSignInReturnsToTheLocalRouteItStartedWith() throws Exception {
		HttpResponse<String> response = this.browser
				.get(signInAtTheProvider("/auth/login?returnTo=%2Fcustomers%2F42%3Ftab%3Dopen%26page%3D2"));

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/customers/42?tab=open&page=2");
		assertThat(this.browser.cookies).containsOnlyKeys("__Host-fbo_session");
	}

	@ParameterizedTest
	@ValueSource(strings = {"https%3A%2F%2Fexample.test%2F", "%2F%2Fexample.test", "%2F%5Cexample.test",
			"%2F%09%2Fexample.test", "%2Fcustomers%0D%0ASet-Cookie%3A%20a%3Db"})
	void aSignInNeverReturnsToARouteThatIsNotLocal(String returnTo) throws Exception {
		HttpResponse<String> response = this.browser.get(signInAtTheProvider("/auth/login?returnTo=" + returnTo));

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/");
		assertThat(this.browser.cookies).containsOnlyKeys("__Host-fbo_session");
	}

	@Test
	void aSignInLeavesTwoAuditRows() throws Exception {
		HttpResponse<String> response = this.browser.get(signInAtTheProvider());

		List<Map<String, Object>> events = SignInFixture.events(this.jdbc, response);
		assertThat(events).extracting(event -> event.get("action")).containsExactly("SESSION_CREATE", "SIGN_IN");
		assertThat(events).allSatisfy(event -> assertThat(event).containsEntry("outcome", "success")
				.containsEntry("actor_worker_id", this.workerId).containsEntry("source_network_class", "LOOPBACK"));
		assertThat(events.get(1)).containsEntry("provider_issuer", KeycloakProvider.issuer());
		assertThat((String) events.get(1).get("provider_subject_hash")).matches("[0-9a-f]{64}");
	}

	@Test
	void everyRefusedIdentityGetsTheSameAnswerAsAForgedCallback() throws Exception {
		HttpResponse<String> forged = refused(CALLBACK_PATH + "?code=synthetic&state=synthetic", "SIGN_IN_REJECTED");
		assertThat(forged.body()).isEmpty();

		this.jdbc.sql("UPDATE workers SET is_active = FALSE WHERE worker_id = :id").param("id", this.workerId).update();
		HttpResponse<String> inactive = refused(signInAtTheProvider(), "IDENTITY_NOT_ACCEPTED");
		this.jdbc.sql("UPDATE workers SET is_active = TRUE WHERE worker_id = :id").param("id", this.workerId).update();
		this.jdbc.sql("UPDATE worker_identities SET disabled_at = CURRENT_TIMESTAMP").update();
		HttpResponse<String> disabled = refused(signInAtTheProvider(), "IDENTITY_NOT_ACCEPTED");
		this.jdbc.sql("DELETE FROM worker_identities").update();
		HttpResponse<String> unlinked = refused(signInAtTheProvider(), "IDENTITY_NOT_ACCEPTED");

		assertThat(List.of(inactive, disabled, unlinked))
				.allSatisfy(response -> assertThat(comparable(response)).isEqualTo(comparable(forged)));
		// The same subject can be followed from one refusal to the next.
		assertThat(List.of(inactive, disabled, unlinked))
				.extracting(response -> SignInFixture.events(this.jdbc, response).get(0).get("provider_subject_hash"))
				.doesNotContainNull()
				.containsOnly(this.sessions.subjectHash(KeycloakProvider.issuer(), KeycloakProvider.SUBJECT));
		assertThat(SignInFixture.events(this.jdbc, forged).get(0).get("provider_subject_hash")).isNull();
	}

	@Test
	void aCallbackWithAnotherStateIsRefusedAndTheRightOneStillWorks() throws Exception {
		String callback = signInAtTheProvider();
		String state = SignInFixture.query(URI.create(callback)).get("state");

		refused(CALLBACK_PATH + "?code=synthetic&state=x" + state.replace("=", ""), "SIGN_IN_REJECTED");

		assertThat(this.browser.get(callback).statusCode()).isEqualTo(302);
	}

	@Test
	void aCallbackInAnotherBrowserIsRefused() throws Exception {
		String callback = signInAtTheProvider();
		this.browser = new Browser(this.port);
		this.browser.login();

		refused(callback, "SIGN_IN_REJECTED");
	}

	@Test
	void aReplayedCallbackIsRefused() throws Exception {
		String callback = signInAtTheProvider();
		Map<String, String> before = Map.copyOf(this.browser.cookies);
		assertThat(this.browser.get(callback).statusCode()).isEqualTo(302);

		this.browser.cookies.clear();
		this.browser.cookies.putAll(before);
		refused(callback, "SIGN_IN_REJECTED");
	}

	@Test
	void aSignInWhoseAuditRowCannotBeStoredCreatesNoSession() throws Exception {
		String callback = signInAtTheProvider();
		long before = SignInFixture.sessions(this.jdbc);
		this.jdbc.sql("""
				ALTER TABLE audit_events ADD CONSTRAINT synthetic_block_ck
				    CHECK (action <> 'SIGN_IN' OR outcome <> 'success') NOT VALID
				""").update();
		HttpResponse<String> response;
		try {
			response = this.browser.get(callback);
		} finally {
			this.jdbc.sql("ALTER TABLE audit_events DROP CONSTRAINT synthetic_block_ck").update();
		}

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/sign-in-required?reason=unavailable");
		assertThat(this.browser.cookies).isEmpty();
		assertThat(SignInFixture.sessions(this.jdbc)).isEqualTo(before);
		assertThat(SignInFixture.events(this.jdbc, response)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "SIGN_IN")
						.containsEntry("outcome", "failure").containsEntry("error_code", "SIGN_IN_UNAVAILABLE"));
	}

	@Test
	void theFrameworksOwnSignInPathsNeedASession() throws Exception {
		assertThat(this.browser.get("/login").statusCode()).isEqualTo(401);
		assertThat(this.browser.get("/oauth2/authorization/fbo").statusCode()).isEqualTo(401);
		assertThat(this.browser.cookies).isEmpty();
		assertThat(this.httpSessions.created).hasValue(0);
	}

	/** The callback as the provider sends it, without the host it names. */
	private String signInAtTheProvider() throws Exception {
		return atTheProvider(this.browser.login());
	}

	private String signInAtTheProvider(String login) throws Exception {
		return atTheProvider(URI.create(this.browser.get(login).headers().firstValue("Location").orElseThrow()));
	}

	private static String atTheProvider(URI authorizationRequest) throws Exception {
		URI callback = KeycloakProvider.signIn(authorizationRequest);
		return callback.getRawPath() + "?" + callback.getRawQuery();
	}

	private HttpResponse<String> refused(String callback, String errorCode) throws Exception {
		long before = SignInFixture.sessions(this.jdbc);

		HttpResponse<String> response = this.browser.get(callback);

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/sign-in-required?reason=failed");
		assertThat(response.headers().allValues("Set-Cookie")).noneMatch(cookie -> cookie.contains("fbo_session"));
		assertThat(SignInFixture.sessions(this.jdbc)).isEqualTo(before);
		assertThat(SignInFixture.events(this.jdbc, response)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "SIGN_IN")
						.containsEntry("outcome", "failure").containsEntry("error_code", errorCode)
						.containsEntry("provider_issuer", KeycloakProvider.issuer())
						.containsEntry("source_network_class", "LOOPBACK").containsEntry("actor_worker_id", null));
		return response;
	}

	private static List<Object> comparable(HttpResponse<String> response) {
		return List.of(response.statusCode(), response.headers().allValues("Location"), response.body());
	}

	static final class HttpSessionCounter implements HttpSessionListener {

		private final AtomicInteger created = new AtomicInteger();

		@Override
		public void sessionCreated(HttpSessionEvent event) {
			this.created.incrementAndGet();
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class HttpSessions {

		@Bean
		HttpSessionCounter httpSessionCounter() {
			return new HttpSessionCounter();
		}
	}
}
