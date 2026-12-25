package com.ecillie.fbomanager.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.FboManagerApplication;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Runs the application itself with the admin-bootstrap profile, under a runtime
// database account.
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AdministratorBootstrapIntegrationTests {

	private static final String ISSUER = "https://issuer.example.test/realms/fbo";
	private static final String SUBJECT = "synthetic-subject-7f3a";
	private static final String EMAIL = "first.admin@example.test";
	private static final String PHONE = "+1-555-0100";
	private static final String RUNTIME_PASSWORD = "bootstrap-runtime-password";

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");
	private static final AtomicInteger DATABASE_SEQUENCE = new AtomicInteger();

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_bootstrap_owner")
			.withPassword("bootstrap-owner-password");

	@TempDir
	private Path directory;

	private String url;
	private String runtimeRole;

	@BeforeEach
	void createMigratedDatabase() throws SQLException {
		int sequence = DATABASE_SEQUENCE.incrementAndGet();
		String name = "fbo_bootstrap_" + sequence;
		this.runtimeRole = "fbo_bootstrap_runtime_" + sequence;
		try (Connection admin = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()); Statement statement = admin.createStatement()) {
			statement.execute("CREATE ROLE " + this.runtimeRole + " LOGIN PASSWORD '" + RUNTIME_PASSWORD + "'");
			statement.execute("CREATE DATABASE " + name);
		}
		this.url = "jdbc:postgresql://" + POSTGRES.getHost() + ":"
				+ POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + name;
		String owner = POSTGRES.getUsername();
		String password = POSTGRES.getPassword();
		FboManagerApplication.main(new String[]{"--spring.profiles.active=migrate", "--fbo.database.url=" + this.url,
				"--fbo.database.username=" + owner, "--fbo.database.password=" + password,
				"--spring.datasource.url=" + this.url, "--spring.datasource.username=" + owner,
				"--spring.datasource.password=" + password, "--spring.flyway.url=" + this.url,
				"--spring.flyway.user=" + owner, "--spring.flyway.password=" + password,
				"--spring.flyway.placeholders.applicationRole=" + this.runtimeRole});
	}

	@Test
	void oneRunCreatesTheAdministratorAndItsLinkThenStops(CapturedOutput output) throws IOException {
		try (ConfigurableApplicationContext context = run(input(valid()))) {
			assertThat(context.isActive()).isFalse();
		}

		assertThat(jdbc().sql("SELECT role_name, first_name, last_name, email, phone, is_active FROM workers").query()
				.singleRow()).containsEntry("role_name", "ADMINISTRATOR").containsEntry("first_name", "Synthetic")
				.containsEntry("last_name", "Administrator").containsEntry("email", EMAIL).containsEntry("phone", PHONE)
				.containsEntry("is_active", true);
		assertThat(jdbc().sql("SELECT issuer, subject, disabled_at FROM worker_identities").query().singleRow())
				.containsEntry("issuer", ISSUER).containsEntry("subject", SUBJECT).containsEntry("disabled_at", null);
		assertThat(securityEvents())
				.extracting(row -> row.get("action"), row -> row.get("outcome"), row -> row.get("actor_subject"))
				.containsExactly(tuple("WORKER_CREATE", "success", "system:admin-bootstrap"),
						tuple("IDENTITY_LINK", "success", "system:admin-bootstrap"),
						tuple("ADMINISTRATOR_BOOTSTRAP", "success", "system:admin-bootstrap"));
		assertThat(output).contains("Administrator bootstrap created the first administrator").doesNotContain(SUBJECT,
				EMAIL, PHONE);
	}

	@Test
	void withoutBeingEnabledItRefusesAndChangesNothing(CapturedOutput output) throws IOException {
		Path file = input(valid());

		assertRefused(() -> run(file, "--fbo.admin-bootstrap.enabled=false"), output, "BOOTSTRAP_DISABLED");
		assertRefused(() -> start(file), output, "BOOTSTRAP_DISABLED");
		assertNothingCreated();
	}

	@Test
	void anExistingAdministratorEvenAnInactiveOneRefuses(CapturedOutput output) throws IOException {
		jdbc().sql("""
				INSERT INTO workers (role_name, first_name, last_name, is_active)
				VALUES ('ADMINISTRATOR', 'Synthetic', 'Former', FALSE)
				""").update();
		Path file = input(valid());

		assertRefused(() -> run(file), output, "BOOTSTRAP_ADMINISTRATOR_EXISTS");
		assertThat(count("workers")).isOne();
		assertThat(count("worker_identities")).isZero();
		assertThat(securityEvents()).isEmpty();
	}

	@Test
	void anEnabledIdentityLinkRefuses(CapturedOutput output) throws IOException {
		jdbc().sql("""
				WITH worker AS (INSERT INTO workers (role_name, first_name, last_name)
				    VALUES ('VIEWER', 'Synthetic', 'Viewer') RETURNING worker_id)
				INSERT INTO worker_identities (worker_id, issuer, subject)
				SELECT worker_id, 'https://issuer.example.test/realms/fbo', 'synthetic-viewer' FROM worker
				""").update();
		Path file = input(valid());

		assertRefused(() -> run(file), output, "BOOTSTRAP_IDENTITY_LINK_EXISTS");
		assertThat(count("workers")).isOne();
		assertThat(count("worker_identities")).isOne();
		assertThat(securityEvents()).isEmpty();
	}

	@Test
	void aFailureAfterTheWorkerAndLinkLeavesNeither(CapturedOutput output) throws IOException {
		owner().sql("ALTER TABLE audit_events ADD CONSTRAINT synthetic_ck CHECK (action <> 'ADMINISTRATOR_BOOTSTRAP')")
				.update();
		Path file = input(valid());

		assertRefused(() -> run(file), output, "BOOTSTRAP_FAILED");
		assertNothingCreated();
	}

	@Test
	void twoRunsAtOnceCreateOneAdministrator() throws Exception {
		Path file = input(valid());
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try (Connection gate = DriverManager.getConnection(this.url, POSTGRES.getUsername(), POSTGRES.getPassword());
				Statement statement = gate.createStatement()) {
			gate.setAutoCommit(false);
			statement.execute("SELECT pg_advisory_xact_lock(hashtextextended('administrator_bootstrap', 0))");
			// Started one after the other, so that only their transactions overlap.
			Future<?> first = executor.submit(() -> run(file));
			awaitLockWaiters(1, first);
			Future<?> second = executor.submit(() -> run(file));
			awaitLockWaiters(2, second);
			gate.commit();

			assertThat(Stream.of(first, second).filter(AdministratorBootstrapIntegrationTests::succeeded)).hasSize(1);
		} finally {
			executor.shutdownNow();
		}

		assertThat(count("workers")).isOne();
		assertThat(count("worker_identities")).isOne();
		assertThat(securityEvents()).hasSize(3);
	}

	@ParameterizedTest
	@ValueSource(strings = {"rw-r-----", "rw----r--"})
	void aFileReadableByGroupOrOthersRefuses(String permissions, CapturedOutput output) throws IOException {
		Path file = input(valid());
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions));

		assertRefused(() -> run(file), output, "BOOTSTRAP_FILE_EXPOSED");
		assertNothingCreated();
	}

	static Stream<Arguments> unusableInput() {
		String valid = valid();
		return Stream.of(Arguments.of(valid.replace(",\"phone\":\"" + PHONE + "\"", ""), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace("}", ",\"role\":\"VIEWER\"}"), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace("}", ",\"subject\":\"other\"}"), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace("\"" + PHONE + "\"", "5550100"), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace(PHONE, "  "), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid + "{}", "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace("\"" + EMAIL + "\"", EMAIL), "BOOTSTRAP_FILE_INVALID"),
				Arguments.of(valid.replace(ISSUER, ISSUER + "/"), "BOOTSTRAP_ISSUER_MISMATCH"),
				Arguments.of(valid.replace(SUBJECT, SUBJECT + " "), "IDENTITY_INVALID"));
	}

	@ParameterizedTest
	@MethodSource("unusableInput")
	void unusableInputRefuses(String content, String code, CapturedOutput output) throws IOException {
		Path file = input(content);

		assertRefused(() -> run(file), output, code);
		assertNothingCreated();
	}

	@Test
	void aMissingFileRefuses(CapturedOutput output) {
		assertRefused(() -> run(this.directory.resolve("absent.json")), output, "BOOTSTRAP_FILE_UNREADABLE");
		assertNothingCreated();
	}

	private static String valid() {
		return """
				{"issuer":"%s","subject":"%s","firstName":"Synthetic","lastName":"Administrator",\
				"email":"%s","phone":"%s"}""".formatted(ISSUER, SUBJECT, EMAIL, PHONE);
	}

	private Path input(String content) throws IOException {
		Path file = Files.writeString(this.directory.resolve(UUID.randomUUID() + ".json"), content);
		return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
	}

	private ConfigurableApplicationContext run(Path file, String... overrides) {
		String[] enabled = {"--fbo.admin-bootstrap.enabled=true"};
		return start(file, overrides.length == 0 ? enabled : overrides);
	}

	// With no extra argument, the command keeps its default of not being enabled.
	private ConfigurableApplicationContext start(Path file, String... extra) {
		Stream<String> arguments = Stream.of("--spring.profiles.active=admin-bootstrap",
				"--fbo.database.url=" + this.url, "--fbo.database.username=" + this.runtimeRole,
				"--fbo.database.password=" + RUNTIME_PASSWORD, "--spring.datasource.url=" + this.url,
				"--spring.datasource.username=" + this.runtimeRole, "--spring.datasource.password=" + RUNTIME_PASSWORD,
				"--fbo.auth.oidc.issuer=" + ISSUER, "--fbo.admin-bootstrap.file=" + file);
		return new SpringApplication(FboManagerApplication.class)
				.run(Stream.concat(arguments, Stream.of(extra)).toArray(String[]::new));
	}

	private static void assertRefused(Runnable run, CapturedOutput output, String code) {
		int before = output.getAll().length();
		assertThatThrownBy(run::run).hasStackTraceContaining("BootstrapRefusedException");
		String written = output.getAll().substring(before);
		assertThat(written).contains("\"code\":\"" + code + "\"").doesNotContain(SUBJECT, EMAIL, PHONE);
	}

	private static boolean succeeded(Future<?> run) {
		try {
			run.get(30, TimeUnit.SECONDS);
			return true;
		} catch (java.util.concurrent.ExecutionException refused) {
			assertThat(refused).hasStackTraceContaining("An enabled identity link already exists");
			return false;
		} catch (InterruptedException | java.util.concurrent.TimeoutException failure) {
			throw new IllegalStateException(failure);
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports them.
	private void awaitLockWaiters(long expected, Future<?> run) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
		while (owner().sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")
				.query(Long.class).single() < expected) {
			assertThat(run.isDone()).as("the run finished without waiting").isFalse();
			assertThat(Instant.now()).as("the run never waited on the lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private void assertNothingCreated() {
		assertThat(count("workers")).isZero();
		assertThat(count("worker_identities")).isZero();
		assertThat(securityEvents()).isEmpty();
	}

	private long count(String table) {
		return jdbc().sql("SELECT count(*) FROM " + table).query(Long.class).single();
	}

	private List<Map<String, Object>> securityEvents() {
		return jdbc().sql("SELECT * FROM audit_events WHERE category = 'SECURITY' ORDER BY audit_event_id").query()
				.listOfRows();
	}

	private JdbcClient jdbc() {
		return JdbcClient.create(new DriverManagerDataSource(this.url, this.runtimeRole, RUNTIME_PASSWORD));
	}

	private JdbcClient owner() {
		return JdbcClient.create(new DriverManagerDataSource(this.url, POSTGRES.getUsername(), POSTGRES.getPassword()));
	}
}
