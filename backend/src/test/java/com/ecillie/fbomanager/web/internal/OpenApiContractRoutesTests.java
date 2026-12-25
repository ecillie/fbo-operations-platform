package com.ecillie.fbomanager.web.internal;

import static com.ecillie.fbomanager.web.internal.OpenApiContractConformanceTests.assertMatches;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SessionService;
import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.jayway.jsonpath.JsonPath;
import io.swagger.v3.parser.OpenAPIV3Parser;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The routes of the backend and of the contract are the same, in both
 * directions.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
class OpenApiContractRoutesTests {

	// Security filters answer these, so no handler mapping lists them. Each one
	// also needs a request in everyFilterRouteIsServed.
	private static final List<String> FILTER_ROUTES = List.of("GET /auth/login", "GET /login/oauth2/code/fbo",
			"POST /auth/logout");

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionService sessions;

	@Autowired
	@Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlers;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	@Test
	void theContractListsExactlyTheRoutesOfTheBackend() {
		List<String> served = new ArrayList<>(FILTER_ROUTES);
		served.addAll(controllerRoutes());

		List<String> documented = new ArrayList<>();
		new OpenAPIV3Parser().read(OpenApiContractConformanceTests.CONTRACT.toString()).getPaths()
				.forEach((path, item) -> item.readOperationsMap().keySet()
						.forEach(method -> documented.add(method.name() + " " + path)));

		assertThat(documented).as("contract routes against backend routes").containsExactlyInAnyOrderElementsOf(served);
	}

	// Without a session, any path that no filter serves answers
	// AUTHENTICATION_REQUIRED.
	@Test
	void everyFilterRouteIsServed() throws Exception {
		Map<String, String> session = SignInFixture.sessionHeaders(this.jdbc, this.sessions);
		// The test issuer cannot be discovered.
		HttpResponse<String> login = send("GET", "/auth/login", Map.of());
		HttpResponse<String> callback = send("GET", "/login/oauth2/code/fbo?code=synthetic&state=synthetic", Map.of());
		HttpResponse<String> logout = send("POST", "/auth/logout", session);

		assertMatches(login, 503);
		assertThat(JsonPath.<String>read(login.body(), "$.error.code")).isEqualTo("SIGN_IN_UNAVAILABLE");
		assertMatches(callback, 401);
		assertThat(JsonPath.<String>read(callback.body(), "$.error.code")).isEqualTo("SIGN_IN_FAILED");
		assertMatches(logout, 204);
		assertThat(List.of(login, callback, logout))
				.extracting(response -> response.request().method() + " " + response.uri().getPath())
				.containsExactlyElementsOf(FILTER_ROUTES);
	}

	private List<String> controllerRoutes() {
		URL testClasses = location(getClass());
		List<String> routes = new ArrayList<>();
		this.handlers.getHandlerMethods().forEach((mapping, handler) -> {
			// Test controllers are not the backend's, and /error only renders failures.
			if (testClasses.equals(location(handler.getBeanType())) || mapping.getPatternValues().contains("/error")) {
				return;
			}
			var methods = mapping.getMethodsCondition().getMethods();
			for (String path : mapping.getPatternValues()) {
				if (methods.isEmpty()) {
					routes.add("ANY " + path);
				}
				methods.forEach(method -> routes.add(method.name() + " " + path));
			}
		});
		return routes;
	}

	private static URL location(Class<?> type) {
		return type.getProtectionDomain().getCodeSource().getLocation();
	}

	private HttpResponse<String> send(String method, String pathAndQuery, Map<String, String> headers)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + pathAndQuery)).method(method,
				HttpRequest.BodyPublishers.noBody());
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}
}
