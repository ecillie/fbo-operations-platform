package com.ecillie.fbomanager.identity;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * The OIDC provider for tests, loaded from the realm file and image that local
 * development uses. One container serves the whole test run; it starts on the
 * first call that needs it and Testcontainers removes it when the JVM exits.
 */
public final class KeycloakProvider {

	public static final String CLIENT_ID = "fbo-manager-local";
	public static final String CLIENT_SECRET = "replace-with-local-client-secret";
	public static final String REDIRECT_URI = "http://localhost:8080/login/oauth2/code/fbo";
	public static final String SUBJECT = "00000000-0000-4000-8000-000000000001";
	public static final String USERNAME = "fbo-test-user";
	public static final String PASSWORD = "replace-with-local-test-password";

	static final String IMAGE = "quay.io/keycloak/keycloak:26.8.4"
			+ "@sha256:d6fa62cdbf02f731d58ecc23d26dc90d3696a7bd839d6452189ad19b454bb165";

	private static final Pattern LOGIN_FORM_ACTION = Pattern.compile("id=\"kc-form-login\"[^>]*?action=\"([^\"]+)\"");

	private KeycloakProvider() {
	}

	public static String issuer() {
		var container = Container.INSTANCE;
		return "http://" + container.getHost() + ":" + container.getMappedPort(8080) + "/realms/fbo-local";
	}

	/**
	 * Signs the test user in at the provider and returns the callback URI that the
	 * provider redirects the browser to. The callback itself is not requested.
	 */
	public static URI signIn(URI authorizationRequest) throws IOException, InterruptedException {
		try (var browser = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
			var loginPage = browser.send(HttpRequest.newBuilder(authorizationRequest).build(),
					HttpResponse.BodyHandlers.ofString());
			Matcher action = LOGIN_FORM_ACTION.matcher(loginPage.body());
			if (loginPage.statusCode() != 200 || !action.find()) {
				throw new IllegalStateException("No login form, status " + loginPage.statusCode());
			}
			// Keycloak marks its cookies Secure even on http://localhost, so a Java
			// CookieManager would not send them back.
			Map<String, String> cookies = new LinkedHashMap<>();
			for (String header : loginPage.headers().allValues("Set-Cookie")) {
				String[] cookie = header.split(";", 2)[0].split("=", 2);
				cookies.put(cookie[0], cookie[1]);
			}
			var submit = HttpRequest.newBuilder(URI.create(action.group(1).replace("&amp;", "&")))
					.header("Content-Type", "application/x-www-form-urlencoded")
					.header("Cookie",
							cookies.entrySet().stream().map(cookie -> cookie.getKey() + "=" + cookie.getValue())
									.collect(Collectors.joining("; ")))
					.POST(HttpRequest.BodyPublishers.ofString(form(Map.of("username", USERNAME, "password", PASSWORD))))
					.build();
			var submitted = browser.send(submit, HttpResponse.BodyHandlers.discarding());
			return submitted.headers().firstValue("Location").map(URI::create).orElseThrow(
					() -> new IllegalStateException("Sign-in was not redirected, status " + submitted.statusCode()));
		}
	}

	static String form(Map<String, String> fields) {
		return fields.entrySet().stream()
				.map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
				.collect(Collectors.joining("&"));
	}

	private static final class Container {

		private static final GenericContainer<?> INSTANCE = start();

		private static GenericContainer<?> start() {
			// Published on loopback only, as compose.yaml does. Published on every
			// interface, Docker Desktop makes Keycloak demand HTTPS from the test.
			var container = new GenericContainer<>(DockerImageName.parse(IMAGE))
					.withCommand("start-dev", "--import-realm")
					.withCopyFileToContainer(MountableFile.forHostPath("keycloak/fbo-local-realm.json"),
							"/opt/keycloak/data/import/fbo-local-realm.json")
					.withExposedPorts(8080)
					.withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
							new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(8080))))
					.waitingFor(Wait.forHttp("/realms/fbo-local/.well-known/openid-configuration").forPort(8080)
							.withStartupTimeout(Duration.ofMinutes(3)));
			container.start();
			return container;
		}
	}
}
