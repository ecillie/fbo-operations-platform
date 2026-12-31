package com.ecillie.fbomanager.identity.internal;

import static com.ecillie.fbomanager.identity.internal.SignInFixture.CALLBACK_PATH;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SignInFixture.Browser;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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

/** Runs against a provider that answers with whatever token a test wants. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
class SignInTokenValidationTests {

	private static final String CLIENT_ID = "test-only-client";
	private static final String CLIENT_SECRET = "test-only-client-secret-of-enough-length";
	private static final String SUBJECT = "synthetic-subject";
	private static final RSAKey PROVIDER_KEY = key();
	private static final RSAKey OTHER_KEY = key();

	private static final HttpServer PROVIDER = provider();
	private static final String ISSUER = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();

	private static volatile String tokenResponse;
	private static volatile int tokenStatus;
	private static volatile String keysResponse;
	private static volatile int keysStatus;

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	private Browser browser;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
		registry.add("fbo.auth.oidc.issuer", () -> ISSUER);
		registry.add("fbo.auth.oidc.client-id", () -> CLIENT_ID);
		registry.add("fbo.auth.oidc.client-secret", () -> CLIENT_SECRET);
	}

	@BeforeEach
	void linkAWorker() {
		this.browser = new Browser(this.port);
		tokenStatus = 200;
		keysStatus = 200;
		keysResponse = new JWKSet(PROVIDER_KEY.toPublicJWK()).toString();
		this.jdbc.sql("DELETE FROM worker_identities").update();
		SignInFixture.link(this.jdbc, ISSUER, SUBJECT, SignInFixture.worker(this.jdbc));
	}

	@AfterAll
	static void stopProvider() {
		PROVIDER.stop(0);
	}

	@Test
	void aValidTokenSignsTheWorkerIn() throws Exception {
		HttpResponse<String> response = callBackWithAValidToken();

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(this.browser.cookies).containsOnlyKeys("__Host-fbo_session");
	}

	static Stream<Arguments> invalidTokenResponses() {
		Date past = Date.from(Instant.now().minus(Duration.ofHours(1)));
		return Stream.of(
				invalid("signed with another key", nonce -> withIdToken(signed(claims(nonce).build(), OTHER_KEY))),
				invalid("unsigned", nonce -> withIdToken(new PlainJWT(claims(nonce).build()).serialize())),
				invalid("signed with the client secret", nonce -> withIdToken(signedWithSecret(claims(nonce).build()))),
				invalid("another issuer",
						nonce -> withIdToken(signed(claims(nonce).issuer(ISSUER + "/other").build(), PROVIDER_KEY))),
				invalid("another audience",
						nonce -> withIdToken(signed(claims(nonce).audience("other-client").build(), PROVIDER_KEY))),
				invalid("another nonce", nonce -> withIdToken(signed(claims("other").build(), PROVIDER_KEY))),
				invalid("no nonce", nonce -> withIdToken(signed(claims(null).build(), PROVIDER_KEY))),
				invalid("expired",
						nonce -> withIdToken(signed(claims(nonce).expirationTime(past).build(), PROVIDER_KEY))),
				invalid("no subject", nonce -> withIdToken(signed(claims(nonce).subject(null).build(), PROVIDER_KEY))),
				invalid("blank subject",
						nonce -> withIdToken(signed(claims(nonce).subject(" ").build(), PROVIDER_KEY))),
				invalid("not a token", nonce -> withIdToken("synthetic")),
				invalid("a blank token", nonce -> withIdToken("")),
				invalid("no token", nonce -> "{\"access_token\":\"synthetic\",\"token_type\":\"Bearer\"}"),
				invalid("not JSON", nonce -> "synthetic"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidTokenResponses")
	void anInvalidTokenIsRefused(String ignored, Function<String, String> response) throws Exception {
		assertRefused(callBackWith(response));
	}

	@Test
	void anErrorFromTheProviderIsRefused() throws Exception {
		String state = SignInFixture.query(this.browser.login()).get("state");

		assertRefused(this.browser.get(CALLBACK_PATH + "?error=access_denied&state=" + encode(state)));
	}

	@Test
	void aCallbackWithoutParametersIsRefused() throws Exception {
		assertRefused(this.browser.get(CALLBACK_PATH));
	}

	// The token endpoint drops the connection; the audit record is a refusal's.
	@Test
	void aProviderThatCannotBeReachedForTheTokenIsUnavailable() throws Exception {
		assertFailed(callBackWith(nonce -> null), "unavailable");
	}

	@ParameterizedTest
	@ValueSource(ints = {500, 502, 503, 504})
	void aServerErrorFromTheTokenEndpointIsUnavailable(int status) throws Exception {
		tokenStatus = status;

		assertFailed(callBackWith(nonce -> "synthetic"), "unavailable");
	}

	@ParameterizedTest
	@ValueSource(ints = {400, 401, 403, 404})
	void aClientErrorFromTheTokenEndpointIsRefused(int status) throws Exception {
		tokenStatus = status;

		assertRefused(callBackWith(nonce -> "{\"error\":\"invalid_grant\"}"));
	}

	@ParameterizedTest
	@ValueSource(ints = {500, 503})
	void aServerErrorFromTheKeyEndpointIsUnavailable(int status) throws Exception {
		keysStatus = status;

		assertFailed(callBackWithAValidToken(), "unavailable");
	}

	@Test
	void aProviderThatCannotBeReachedForItsKeysIsUnavailable() throws Exception {
		keysResponse = null;

		assertFailed(callBackWithAValidToken(), "unavailable");
	}

	@Test
	void aClientErrorFromTheKeyEndpointIsRefused() throws Exception {
		keysStatus = 404;

		assertRefused(callBackWithAValidToken());
	}

	private void assertRefused(HttpResponse<String> response) {
		assertFailed(response, "failed");
	}

	private void assertFailed(HttpResponse<String> response, String reason) {
		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValue("/sign-in-required?reason=" + reason);
		assertThat(response.body()).isEmpty();
		assertThat(this.browser.cookies).doesNotContainKey("__Host-fbo_session");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM application_sessions JOIN worker_identities USING (worker_id)
				""").query(Long.class).single()).isZero();
		assertThat(SignInFixture.events(this.jdbc, response)).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("action", "SIGN_IN")
						.containsEntry("outcome", "failure").containsEntry("error_code", "SIGN_IN_REJECTED")
						.containsEntry("provider_issuer", ISSUER).containsEntry("source_network_class", "LOOPBACK"));
	}

	private HttpResponse<String> callBackWith(Function<String, String> response) throws Exception {
		Map<String, String> request = SignInFixture.query(this.browser.login());
		tokenResponse = response.apply(request.get("nonce"));
		return this.browser.get(CALLBACK_PATH + "?code=synthetic&state=" + encode(request.get("state")));
	}

	private HttpResponse<String> callBackWithAValidToken() throws Exception {
		return callBackWith(nonce -> withIdToken(signed(claims(nonce).build(), PROVIDER_KEY)));
	}

	private static Arguments invalid(String name, Function<String, String> response) {
		return Arguments.of(name, response);
	}

	private static JWTClaimsSet.Builder claims(String nonce) {
		Instant now = Instant.now();
		return new JWTClaimsSet.Builder().issuer(ISSUER).subject(SUBJECT).audience(CLIENT_ID).issueTime(Date.from(now))
				.expirationTime(Date.from(now.plusSeconds(300))).claim("nonce", nonce);
	}

	private static String signed(JWTClaimsSet claims, RSAKey key) {
		try {
			// Always names the published key, so that only the signature gives it away.
			var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("provider").build(), claims);
			token.sign(new RSASSASigner(key));
			return token.serialize();
		} catch (JOSEException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static String signedWithSecret(JWTClaimsSet claims) {
		try {
			var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
			token.sign(new MACSigner(CLIENT_SECRET));
			return token.serialize();
		} catch (JOSEException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static String withIdToken(String idToken) {
		return "{\"access_token\":\"synthetic\",\"token_type\":\"Bearer\",\"expires_in\":60,\"id_token\":\"" + idToken
				+ "\"}";
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	private static RSAKey key() {
		try {
			return new RSAKeyGenerator(2048).keyID("provider").generate();
		} catch (JOSEException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static HttpServer provider() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			String issuer = "http://127.0.0.1:" + server.getAddress().getPort();
			answer(server, "/.well-known/openid-configuration", () -> """
					{"issuer":"%1$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",
					"jwks_uri":"%1$s/keys","subject_types_supported":["public"],"response_types_supported":["code"],
					"id_token_signing_alg_values_supported":["RS256"]}
					""".formatted(issuer), () -> 200);
			answer(server, "/keys", () -> keysResponse, () -> keysStatus);
			answer(server, "/token", () -> tokenResponse, () -> tokenStatus);
			server.start();
			return server;
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}

	// A null body drops the connection.
	private static void answer(HttpServer server, String path, Supplier<String> body, IntSupplier status) {
		server.createContext(path, exchange -> {
			String answer = body.get();
			if (answer == null) {
				exchange.close();
				return;
			}
			byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(status.getAsInt(), bytes.length);
			try (exchange) {
				exchange.getResponseBody().write(bytes);
			}
		});
	}
}
