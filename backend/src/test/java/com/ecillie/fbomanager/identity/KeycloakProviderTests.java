package com.ecillie.fbomanager.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class KeycloakProviderTests {

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void signsTheTestUserInWithAuthorizationCodeAndPkce() throws Exception {
		String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
		String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier));
		String nonce = UUID.randomUUID().toString();
		JsonNode discovery = discovery();
		assertThat(discovery.get("issuer").asString()).isEqualTo(KeycloakProvider.issuer());

		URI callback = KeycloakProvider.signIn(authorizationRequest(discovery, Map.of("state", "test-state", "nonce",
				nonce, "code_challenge", challenge, "code_challenge_method", "S256")));

		assertThat(callback.toString()).startsWith(KeycloakProvider.REDIRECT_URI + "?");
		Map<String, String> parameters = query(callback);
		assertThat(parameters).containsEntry("state", "test-state").containsKey("code");
		var exchange = HttpRequest.newBuilder(URI.create(discovery.get("token_endpoint").asString()))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(KeycloakProvider.form(Map.of("grant_type",
						"authorization_code", "client_id", KeycloakProvider.CLIENT_ID, "client_secret",
						KeycloakProvider.CLIENT_SECRET, "redirect_uri", KeycloakProvider.REDIRECT_URI, "code",
						parameters.get("code"), "code_verifier", verifier))))
				.build();
		var tokens = send(exchange);
		assertThat(tokens.statusCode()).isEqualTo(200);
		String payload = json.readTree(tokens.body()).get("id_token").asString().split("\\.")[1];
		JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(payload));
		assertThat(claims.get("iss").asString()).isEqualTo(KeycloakProvider.issuer());
		assertThat(claims.get("sub").asString()).isEqualTo(KeycloakProvider.SUBJECT);
		assertThat(claims.get("aud").asString()).isEqualTo(KeycloakProvider.CLIENT_ID);
		assertThat(claims.get("nonce").asString()).isEqualTo(nonce);
	}

	@Test
	void refusesAnAuthorizationRequestWithoutPkce() throws Exception {
		var response = send(
				HttpRequest.newBuilder(authorizationRequest(discovery(), Map.of("state", "test-state"))).build());

		assertThat(response.statusCode()).isEqualTo(302);
		URI location = URI.create(response.headers().firstValue("Location").orElseThrow());
		assertThat(query(location)).containsEntry("error", "invalid_request").doesNotContainKey("code");
	}

	@Test
	void localDevelopmentUsesTheSameImageAndSettings() throws IOException {
		assertThat(Files.readString(Path.of("compose.yaml"))).contains("image: " + KeycloakProvider.IMAGE);
		assertThat(Files.readAllLines(Path.of(".env.example"))).contains(
				"FBO_OIDC_ISSUER=http://localhost:8180/realms/fbo-local",
				"FBO_OIDC_CLIENT_ID=" + KeycloakProvider.CLIENT_ID,
				"FBO_OIDC_CLIENT_SECRET=" + KeycloakProvider.CLIENT_SECRET,
				"FBO_OIDC_REDIRECT_URI=" + KeycloakProvider.REDIRECT_URI);
	}

	private JsonNode discovery() throws IOException, InterruptedException {
		var request = HttpRequest
				.newBuilder(URI.create(KeycloakProvider.issuer() + "/.well-known/openid-configuration")).build();
		return json.readTree(send(request).body());
	}

	private static URI authorizationRequest(JsonNode discovery, Map<String, String> extra) {
		Map<String, String> parameters = new LinkedHashMap<>(extra);
		parameters.put("response_type", "code");
		parameters.put("scope", "openid");
		parameters.put("client_id", KeycloakProvider.CLIENT_ID);
		parameters.put("redirect_uri", KeycloakProvider.REDIRECT_URI);
		return URI.create(discovery.get("authorization_endpoint").asString() + "?" + KeycloakProvider.form(parameters));
	}

	private static HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request, HttpResponse.BodyHandlers.ofString());
		}
	}

	private static Map<String, String> query(URI uri) {
		Map<String, String> parameters = new LinkedHashMap<>();
		for (String pair : uri.getQuery().split("&")) {
			String[] parts = pair.split("=", 2);
			parameters.put(parts[0], parts[1]);
		}
		return parameters;
	}

	private static byte[] sha256(String value) throws NoSuchAlgorithmException {
		return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
	}
}
