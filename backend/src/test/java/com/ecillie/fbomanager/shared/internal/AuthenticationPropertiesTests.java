package com.ecillie.fbomanager.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.shared.AuthenticationProperties;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@ExtendWith(OutputCaptureExtension.class)
class AuthenticationPropertiesTests {

	private static final String CLIENT_SECRET = "synthetic-client-secret-value";
	private static final String CURRENT_KEY = key("synthetic-current-key-0123456789");
	private static final String PREVIOUS_KEY = key("synthetic-previous-key-012345678");
	private static final String SHORT_KEY = key("synthetic-short-key");

	@Test
	void bindsSettingsWithoutContactingTheProviderAndRedactsSecrets() {
		web(settings()).run(context -> {
			assertThat(context).hasNotFailed();

			AuthenticationProperties properties = context.getBean(AuthenticationProperties.class);
			assertThat(properties.oidc().issuer()).isEqualTo(URI.create("https://identity.invalid/realms/test"));
			assertThat(properties.oidc().clientId()).isEqualTo("test-only-client");
			assertThat(properties.oidc().clientSecret()).isEqualTo(CLIENT_SECRET);
			assertThat(properties.oidc().redirectUri())
					.isEqualTo(URI.create("http://localhost:8080/login/oauth2/code/fbo"));
			assertThat(properties.session().currentKey()).isEqualTo(CURRENT_KEY);
			assertThat(properties.session().previousKey()).isNull();
			assertThat(properties.toString()).contains("<redacted>").doesNotContain(CLIENT_SECRET, CURRENT_KEY);
		});
	}

	@Test
	void acceptsAPreviousKeyAndLoopbackIssuers() {
		for (String issuer : new String[]{"http://localhost:8180/realms/a", "http://127.0.0.1:8180/realms/a",
				"http://[::1]:8180/realms/a"}) {
			Map<String, String> settings = settings();
			settings.put("fbo.auth.oidc.issuer", issuer);
			settings.put("fbo.auth.session.previous-key", PREVIOUS_KEY);

			web(settings).run(context -> {
				assertThat(context).hasNotFailed();
				AuthenticationProperties properties = context.getBean(AuthenticationProperties.class);
				assertThat(properties.session().previousKey()).isEqualTo(PREVIOUS_KEY);
				assertThat(properties.toString()).doesNotContain(PREVIOUS_KEY);
			});
		}
	}

	@ParameterizedTest
	@CsvSource({"oidc.issuer, FBO_OIDC_ISSUER", "oidc.client-id, FBO_OIDC_CLIENT_ID",
			"oidc.client-secret, FBO_OIDC_CLIENT_SECRET", "oidc.redirect-uri, FBO_OIDC_REDIRECT_URI",
			"session.current-key, FBO_SESSION_KEY"})
	void rejectsAMissingSetting(String name, String variable, CapturedOutput output) {
		Map<String, String> settings = settings();
		settings.put("fbo.auth." + name, "");

		assertRejected(settings, variable, output);
	}

	@ParameterizedTest
	@CsvSource({"oidc.issuer, http://identity.invalid/realms/test, FBO_OIDC_ISSUER",
			"oidc.issuer, https://user:password@identity.invalid, FBO_OIDC_ISSUER",
			"oidc.issuer, https://identity.invalid?realm=test, FBO_OIDC_ISSUER",
			"oidc.issuer, identity.invalid, FBO_OIDC_ISSUER",
			"oidc.redirect-uri, http://127.0.0.1.identity.invalid/callback, FBO_OIDC_REDIRECT_URI",
			"oidc.redirect-uri, https://identity.invalid/callback#fragment, FBO_OIDC_REDIRECT_URI"})
	void rejectsAnUnusableUrl(String name, String value, String variable, CapturedOutput output) {
		Map<String, String> settings = settings();
		settings.put("fbo.auth." + name, value);

		assertRejected(settings, variable, output);
	}

	@Test
	void rejectsAnUnusableSessionKeyWithoutRepeatingIt(CapturedOutput output) {
		for (String unusable : new String[]{SHORT_KEY, "synthetic-key-that-is-not-base64!"}) {
			Map<String, String> current = settings();
			current.put("fbo.auth.session.current-key", unusable);
			assertRejected(current, "FBO_SESSION_KEY", output, unusable);

			Map<String, String> previous = settings();
			previous.put("fbo.auth.session.previous-key", unusable);
			assertRejected(previous, "FBO_SESSION_PREVIOUS_KEY", output, unusable);
		}
	}

	@Test
	void theStartupLogNamesNoSecretValue(CapturedOutput output) {
		assertThatThrownBy(() -> new SpringApplicationBuilder(WebServerApplication.class)
				.web(WebApplicationType.SERVLET).run("--server.port=0",
						"--fbo.auth.oidc.client-secret=" + CLIENT_SECRET, "--fbo.auth.session.current-key=" + SHORT_KEY,
						"--fbo.auth.session.previous-key=" + PREVIOUS_KEY))
				.hasStackTraceContaining("FBO_SESSION_KEY");

		// The formatter drops the failure report text, so only its logger shows.
		assertThat(output.getAll()).contains("\"level\":\"ERROR\"", "LoggingFailureAnalysisReporter")
				.doesNotContain(CLIENT_SECRET, SHORT_KEY, PREVIOUS_KEY);
	}

	@Test
	void anApplicationWithoutAWebServerNeedsNoneOfTheSettings() {
		new ApplicationContextRunner().withUserConfiguration(AuthenticationConfiguration.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(AuthenticationProperties.class);
		});
	}

	private static void assertRejected(Map<String, String> settings, String variable, CapturedOutput output,
			String... secrets) {
		web(settings).run(context -> {
			assertThat(context).hasFailed();
			StringWriter trace = new StringWriter();
			context.getStartupFailure().printStackTrace(new PrintWriter(trace));
			assertThat(trace.toString()).contains(variable).doesNotContain(CLIENT_SECRET, CURRENT_KEY, PREVIOUS_KEY);
			for (String secret : secrets) {
				assertThat(trace.toString()).doesNotContain(secret);
			}
		});
		assertThat(output.getAll()).doesNotContain(CLIENT_SECRET, CURRENT_KEY, PREVIOUS_KEY);
	}

	private static Map<String, String> settings() {
		Map<String, String> settings = new LinkedHashMap<>();
		settings.put("fbo.auth.oidc.issuer", "https://identity.invalid/realms/test");
		settings.put("fbo.auth.oidc.client-id", "test-only-client");
		settings.put("fbo.auth.oidc.client-secret", CLIENT_SECRET);
		settings.put("fbo.auth.oidc.redirect-uri", "http://localhost:8080/login/oauth2/code/fbo");
		settings.put("fbo.auth.session.current-key", CURRENT_KEY);
		settings.put("fbo.auth.session.previous-key", "");
		return settings;
	}

	private static WebApplicationContextRunner web(Map<String, String> settings) {
		return new WebApplicationContextRunner().withUserConfiguration(AuthenticationConfiguration.class)
				.withPropertyValues(settings.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
						.toArray(String[]::new));
	}

	private static String key(String text) {
		return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
	}

	@Configuration(proxyBeanMethods = false)
	@Import(AuthenticationConfiguration.class)
	static class WebServerApplication {

		@Bean
		TomcatServletWebServerFactory webServerFactory() {
			return new TomcatServletWebServerFactory();
		}
	}
}
