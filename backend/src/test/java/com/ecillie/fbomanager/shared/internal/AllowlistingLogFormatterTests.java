package com.ecillie.fbomanager.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.MarkerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts a bare application from the real {@code application.yml} and reads
 * what it writes to the console.
 */
@ExtendWith(OutputCaptureExtension.class)
class AllowlistingLogFormatterTests {

	private static final Logger LOG = LoggerFactory.getLogger(AllowlistingLogFormatterTests.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final List<String> BASE_FIELDS = List.of("@timestamp", "@version", "message", "logger_name",
			"thread_name", "level", "level_value", "service", "environment", "version", "instanceId");

	@Test
	void aLineHoldsTheBaseFieldsAndNothingElse(CapturedOutput output) {
		try (ConfigurableApplicationContext application = start()) {
			LOG.info("A {} event", "secret-argument");
		}

		Map<String, Object> line = line(output, "A {} event");
		assertThat(output).doesNotContain("secret-argument");
		assertThat(line).containsOnlyKeys(BASE_FIELDS.toArray(String[]::new)).containsEntry("level", "INFO")
				.containsEntry("logger_name", AllowlistingLogFormatterTests.class.getName())
				.containsEntry("service", "fbo-manager").containsEntry("environment", "ci")
				.containsEntry("version", "1.2.3").containsEntry("instanceId", "instance-7");
		assertThat(OffsetDateTime.parse((String) line.get("@timestamp"))).isNotNull();
	}

	@Test
	void onlyAllowlistedKeyValuesAndContextFieldsAreWritten(CapturedOutput output) {
		try (ConfigurableApplicationContext application = start()) {
			MDC.put("requestId", "request-1");
			MDC.put("sessionId", "secret-session");
			LOG.atInfo().addMarker(MarkerFactory.getMarker("secret-marker"))
					.addKeyValue("route", "/api/v1/workers/{id}").addKeyValue("status", 200)
					.addKeyValue("email", "secret@example.com").addKeyValue("requestId", "overridden")
					.addKeyValue("code", Map.of("password", "secret-password")).log("Request finished");
		} finally {
			MDC.clear();
		}

		assertThat(line(output, "Request finished"))
				.containsOnlyKeys(Stream.concat(BASE_FIELDS.stream(), Stream.of("requestId", "route", "status"))
						.toArray(String[]::new))
				.containsEntry("requestId", "request-1").containsEntry("route", "/api/v1/workers/{id}")
				.containsEntry("status", 200);
		assertThat(output).doesNotContain("secret");
	}

	@Test
	void anExceptionIsNotWritten(CapturedOutput output) {
		try (ConfigurableApplicationContext application = start()) {
			LOG.error("The command failed", new IllegalStateException("secret-value"));
		}

		assertThat(line(output, "The command failed")).containsOnlyKeys(BASE_FIELDS.toArray(String[]::new));
		assertThat(output).doesNotContain("secret-value");
	}

	@Test
	void aFrameworkLineKeepsClassNamesAndFramesButNoMessage(CapturedOutput output) {
		IllegalStateException failure = new IllegalStateException("secret-outer",
				new IllegalArgumentException("secret-cause"));
		failure.addSuppressed(new UnsupportedOperationException("secret-suppressed"));
		try (ConfigurableApplicationContext application = start()) {
			MDC.put("requestId", "request-1");
			MDC.put("workerId", "7");
			MDC.put("sessionId", "secret-session");
			LoggerFactory.getLogger("org.example.framework").atError().addKeyValue("code", "secret-code")
					.setCause(failure).log("secret-message {}", "secret-argument");
		} finally {
			MDC.clear();
		}

		Map<String, Object> line = lineFrom(output, "org.example.framework");
		assertThat(line)
				.containsOnlyKeys(Stream.concat(BASE_FIELDS.stream().filter((name) -> !name.equals("message")),
						Stream.of("requestId", "workerId", "stack_trace")).toArray(String[]::new))
				.containsEntry("level", "ERROR").containsEntry("requestId", "request-1").containsEntry("workerId", "7");
		assertThat((String) line.get("stack_trace")).startsWith("java.lang.IllegalStateException\n\tat ").contains(
				"\n\tSuppressed: java.lang.UnsupportedOperationException\n",
				"\nCaused by: java.lang.IllegalArgumentException\n",
				getClass().getName() + ".aFrameworkLineKeepsClassNamesAndFramesButNoMessage(");
		assertThat(output).doesNotContain("secret");
	}

	@Test
	void aFrameworkLineForADatabaseFailureShowsItsSqlState(CapturedOutput output) {
		SQLException cause = new SQLException("secret-message", "28P01", new IllegalStateException("secret-reason"));
		try (ConfigurableApplicationContext application = start()) {
			LoggerFactory.getLogger("org.example.framework").error("secret-text",
					new IllegalStateException("secret-outer", cause));
		}

		assertThat(lineFrom(output, "org.example.framework"))
				.containsOnlyKeys(Stream.concat(BASE_FIELDS.stream().filter((name) -> !name.equals("message")),
						Stream.of("stack_trace", "sqlState")).toArray(String[]::new))
				.containsEntry("sqlState", "28P01");
		assertThat(output).doesNotContain("secret");
	}

	@Test
	void aSqlStateOfAnyOtherShapeIsNotWritten(CapturedOutput output) {
		try (ConfigurableApplicationContext application = start()) {
			for (String state : Arrays.asList(null, "", "28P0", "28P011", "28p01", "28P0 ", "28P0\u0661")) {
				LoggerFactory.getLogger("org.example.framework").error("A failure", new SQLException("reason", state));
			}
		}

		assertThat(output.getOut().lines().filter((line) -> line.contains("org.example.framework"))).hasSize(7)
				.noneMatch((line) -> line.contains("sqlState"));
	}

	@Test
	void sensitiveValuesDoNotReachTheOutputThroughFrameworkOrPlatformLogging(CapturedOutput output) {
		List<String> values = List.of("eyJhbGciOiJIUzI1NiJ9.synthetic.token", "SESSION=synthetic-cookie",
				"pilot@example.com", "+1-555-0100", "synthetic-sql-value");
		String text = String.join(" ", values);
		Exception failure = new IllegalStateException(text, new SQLException("WHERE name = '" + text + "'"));
		try (ConfigurableApplicationContext application = start()) {
			for (Logger logger : List.of(LOG, LoggerFactory.getLogger("org.hibernate.SQL"))) {
				MDC.put("authorization", text);
				logger.warn("Rejected {} {} {} {} {}", values.toArray());
				logger.atError().addMarker(MarkerFactory.getMarker(text)).addKeyValue("cookie", text).setCause(failure)
						.log("The command failed");
			}
			// Spring Boot concatenates values into what it logs for the application class.
			LoggerFactory.getLogger("com.ecillie.fbomanager.FboManagerApplication").info(text);
			java.util.logging.Logger.getLogger("org.apache.catalina.Synthetic").severe(text);
			LogFactory.getLog("org.springframework.Synthetic").error(text, failure);
		} finally {
			MDC.clear();
		}

		assertThat(output.getAll().lines().filter((line) -> line.contains("\"logger_name\""))
				.filter((line) -> line.contains("org.") || line.contains(getClass().getName())))
				.hasSizeGreaterThanOrEqualTo(6);
		assertThat(output).doesNotContain(values.toArray(String[]::new));
	}

	@Test
	void everyFieldThatTheApplicationLogsIsAllowlisted() throws IOException {
		Pattern keyValue = Pattern.compile("addKeyValue\\(\\s*\"([^\"]+)\"");
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			List<String> names = files.filter((file) -> file.toString().endsWith(".java"))
					.flatMap((file) -> keyValue.matcher(read(file)).results()).map((match) -> match.group(1)).toList();

			assertThat(names).isNotEmpty();
			assertThat(AllowlistingLogFormatter.ALLOWED_FIELDS).containsAll(names);
		}
	}

	private static ConfigurableApplicationContext start() {
		// An earlier test class may have left logging set up, which a new application
		// would keep instead of reading its own configuration.
		LoggingSystem.get(AllowlistingLogFormatterTests.class.getClassLoader()).cleanUp();
		return new SpringApplicationBuilder(EmptyApplication.class).web(WebApplicationType.NONE).run(
				"--FBO_ENVIRONMENT=ci", "--FBO_BUILD_VERSION=1.2.3", "--FBO_INSTANCE_ID=instance-7",
				"--FBO_LOG_LEVEL=INFO");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> line(CapturedOutput output, String message) {
		List<Map<String, Object>> lines = output.getOut().lines().filter((text) -> text.startsWith("{"))
				.map((text) -> (Map<String, Object>) JSON.readValue(text, Map.class))
				.filter((fields) -> message.equals(fields.get("message"))).toList();
		assertThat(lines).hasSize(1);
		return lines.getFirst();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> lineFrom(CapturedOutput output, String logger) {
		List<Map<String, Object>> lines = output.getOut().lines().filter((text) -> text.startsWith("{"))
				.map((text) -> (Map<String, Object>) JSON.readValue(text, Map.class))
				.filter((fields) -> logger.equals(fields.get("logger_name"))).toList();
		assertThat(lines).hasSize(1);
		return lines.getFirst();
	}

	private static String read(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException failure) {
			throw new UncheckedIOException(failure);
		}
	}

	static class EmptyApplication {
	}
}
