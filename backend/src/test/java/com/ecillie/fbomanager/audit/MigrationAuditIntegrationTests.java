package com.ecillie.fbomanager.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ecillie.fbomanager.FboManagerApplication;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Runs the application itself with the migrate profile, so that the callback is
// the one the packaged migration run registers.
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class MigrationAuditIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");
	private static final AtomicInteger DATABASE_SEQUENCE = new AtomicInteger();

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_migration_audit_test")
			.withPassword("migration-audit-test-password");

	@Test
	void eachMigrationFromTheAuditMigrationOnwardLeavesOneSuccessEvent() throws SQLException {
		String url = createDatabase();

		migrate(url);
		migrate(url);

		assertThat(events(url)).extracting(row -> row.get("target_id")).containsExactly("5", "6", "7", "8",
				"reference data");
		assertThat(events(url)).allSatisfy(row -> assertThat(row).containsEntry("category", "MIGRATION")
				.containsEntry("action", "MIGRATION_APPLY").containsEntry("outcome", "success")
				.containsEntry("actor_subject", "migration:" + POSTGRES.getUsername())
				.containsEntry("target_type", "SCHEMA_MIGRATION").containsEntry("error_code", null));
	}

	@Test
	void aFailedMigrationLeavesAFailureEventWithoutSqlText() throws SQLException {
		String url = createDatabase();

		assertThatThrownBy(() -> migrate(url, "failing")).hasStackTraceContaining("division by zero");

		assertThat(events(url))
				.extracting(row -> row.get("target_id"), row -> row.get("outcome"), row -> row.get("error_code"))
				.containsExactly(tuple("5", "success", null), tuple("6", "success", null), tuple("7", "success", null),
						tuple("8", "success", null), tuple("900", "failure", "MIGRATION_FAILED"));
		assertThat(events(url).toString()).doesNotContain("synthetic-secret-value", "INSERT INTO", "division");
		assertThat(count(url, "SELECT count(*) FROM customers")).isZero();
	}

	@Test
	void aMigrationWhoseEventCannotBeStoredFailsTheRunAndIsNotApplied() throws SQLException {
		String url = createDatabase();

		assertThatThrownBy(() -> migrate(url, "unrecordable"))
				.hasStackTraceContaining("The audit event for migration 901 could not be stored (SQLSTATE 23514)");

		assertThat(events(url)).extracting(row -> row.get("target_id")).containsExactly("5", "6", "7", "8");
		assertThat(count(url, "SELECT count(*) FROM flyway_schema_history WHERE version = '901'")).isZero();
		assertThat(count(url, "SELECT count(*) FROM pg_tables WHERE tablename = 'synthetic_probe'")).isZero();
	}

	// A Java migration that throws leaves its transaction open, with its locks,
	// while the failure is recorded. After a PostgreSQL error they are released.
	@Test
	void aFailureEventBlockedByTheFailedMigrationIsGivenUpAndTheRunStillFails(CapturedOutput output)
			throws SQLException {
		String url = createDatabase();
		SpringApplication application = new SpringApplication(FboManagerApplication.class);
		application.addInitializers(context -> context.getBeanFactory().registerSingleton("lockingMigration",
				new V902__synthetic_locking_failure()));

		assertTimeoutPreemptively(Duration.ofSeconds(60),
				() -> assertThatThrownBy(() -> application.run(arguments(url)))
						.hasStackTraceContaining("synthetic failure"));

		assertThat(events(url)).extracting(row -> row.get("target_id")).containsExactly("5", "6", "7", "8");
		assertThat(output.getAll().lines()).anySatisfy(
				line -> assertThat(line).contains("The audit event for a failed migration could not be stored",
						"\"migration\":\"902\"", "\"sqlState\":\"55P03\""));
	}

	private static void migrate(String url, String... testLocations) {
		FboManagerApplication.main(arguments(url, testLocations));
	}

	private static String[] arguments(String url, String... testLocations) {
		StringBuilder locations = new StringBuilder("classpath:db/migration");
		for (String location : testLocations) {
			locations.append(",classpath:db/migration-audit/").append(location);
		}
		String user = POSTGRES.getUsername();
		String password = POSTGRES.getPassword();
		return new String[]{"--spring.profiles.active=migrate", "--fbo.database.url=" + url,
				"--fbo.database.username=" + user, "--fbo.database.password=" + password,
				"--spring.datasource.url=" + url, "--spring.datasource.username=" + user,
				"--spring.datasource.password=" + password, "--spring.flyway.url=" + url,
				"--spring.flyway.user=" + user, "--spring.flyway.password=" + password,
				"--spring.flyway.placeholders.applicationRole=" + user, "--spring.flyway.locations=" + locations};
	}

	private static String createDatabase() throws SQLException {
		String name = "fbo_migration_audit_" + DATABASE_SEQUENCE.incrementAndGet();
		try (Connection admin = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()); Statement statement = admin.createStatement()) {
			statement.execute("CREATE DATABASE " + name);
		}
		return "jdbc:postgresql://" + POSTGRES.getHost() + ":"
				+ POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + name;
	}

	private static List<Map<String, Object>> events(String url) {
		return jdbc(url).sql("SELECT * FROM audit_events ORDER BY audit_event_id").query().listOfRows();
	}

	private static long count(String url, String sql) {
		return jdbc(url).sql(sql).query(Long.class).single();
	}

	private static JdbcClient jdbc(String url) {
		return JdbcClient.create(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
	}

	// Flyway takes the version and description from the class name.
	static class V902__synthetic_locking_failure extends BaseJavaMigration {

		@Override
		public void migrate(Context context) throws SQLException {
			try (Statement statement = context.getConnection().createStatement()) {
				statement.execute("ALTER TABLE audit_events ADD COLUMN synthetic_column INTEGER");
			}
			throw new IllegalStateException("synthetic failure");
		}
	}
}
