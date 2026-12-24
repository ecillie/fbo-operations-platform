package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Nothing listens on the provider's or the database's port. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"fbo.auth.oidc.issuer=http://127.0.0.1:1/realms/down", "fbo.database.password=test-only-password",
		"fbo.database.url=jdbc:postgresql://127.0.0.1:1/unavailable",
		"spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unavailable", "spring.datasource.username=fbo_app",
		"spring.datasource.password=test-only-password", "spring.datasource.hikari.connection-timeout=1000",
		"spring.datasource.hikari.initialization-fail-timeout=-1", "spring.jpa.hibernate.ddl-auto=none",
		"spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
		"spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false", "management.server.port=0"})
class SignInOutageTests {

	@LocalServerPort
	private int port;

	@Test
	void loginAnswersInTheErrorFormatWhenTheProviderIsDown() throws Exception {
		HttpResponse<String> response = get("/auth/login");

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
		assertThat(response.headers().firstValue("X-Request-Id")).isPresent();
		assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
		assertThat(response.body()).contains("\"code\":\"SIGN_IN_UNAVAILABLE\"", "\"retryable\":true");
	}

	@Test
	void aFailedCallbackIsStillRefusedWhenItsAuditRowCannotBeStored(CapturedOutput output) throws Exception {
		HttpResponse<String> response = get("/login/oauth2/code/fbo?code=synthetic&state=synthetic");

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.body()).contains("\"code\":\"SIGN_IN_FAILED\"");
		assertThat(output).contains("A denial audit event was not confirmed as stored");
	}

	@Test
	void aSessionThatCannotBeCheckedIsNotReportedAsMissing(CapturedOutput output) throws Exception {
		String value = "x".repeat(43);

		HttpResponse<String> response = send(
				request("/api/v1/nothing-here").header("Cookie", "__Host-fbo_session=" + value));

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.body()).contains("\"code\":\"AUTHENTICATION_UNAVAILABLE\"", "\"retryable\":true");
		assertThat(output).contains("A session could not be checked").doesNotContain(value);
	}

	private HttpResponse<String> get(String path) throws Exception {
		return send(request(path));
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path));
	}

	private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}
}
