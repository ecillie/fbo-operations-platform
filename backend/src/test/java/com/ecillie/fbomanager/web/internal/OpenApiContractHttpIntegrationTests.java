package com.ecillie.fbomanager.web.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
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
class OpenApiContractHttpIntegrationTests {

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

	@Test
	void aSignedInWorkerReadsTheCommittedContract() throws Exception {
		HttpResponse<byte[]> response = get(SignInFixture.sessionHeaders(this.jdbc, this.sessions));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/yaml");
		assertThat(response.body()).isEqualTo(Files.readAllBytes(Path.of("../contracts/openapi/v1.yaml")));
	}

	@Test
	void aRequestWithoutASessionIsRefused() throws Exception {
		HttpResponse<byte[]> response = get(Map.of());

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(JsonPath.<String>read(new String(response.body(), StandardCharsets.UTF_8), "$.error.code"))
				.isEqualTo("AUTHENTICATION_REQUIRED");
	}

	private HttpResponse<byte[]> get(Map<String, String> headers) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + "/api/v1/openapi.yaml"));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
		}
	}
}
