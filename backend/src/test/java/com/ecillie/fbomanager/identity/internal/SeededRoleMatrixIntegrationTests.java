package com.ecillie.fbomanager.identity.internal;

import static com.ecillie.fbomanager.shared.Capability.ADMINISTRATION_READ;
import static com.ecillie.fbomanager.shared.Capability.ADMINISTRATION_WRITE;
import static com.ecillie.fbomanager.shared.Capability.AIRCRAFT_READ;
import static com.ecillie.fbomanager.shared.Capability.AIRCRAFT_WRITE;
import static com.ecillie.fbomanager.shared.Capability.DISPATCH_OVERRIDE;
import static com.ecillie.fbomanager.shared.Capability.FLEET_READ;
import static com.ecillie.fbomanager.shared.Capability.FLEET_WRITE;
import static com.ecillie.fbomanager.shared.Capability.FUEL_ADJUST;
import static com.ecillie.fbomanager.shared.Capability.FUEL_READ;
import static com.ecillie.fbomanager.shared.Capability.FUEL_WRITE;
import static com.ecillie.fbomanager.shared.Capability.OPERATIONS_READ;
import static com.ecillie.fbomanager.shared.Capability.PARKING_READ;
import static com.ecillie.fbomanager.shared.Capability.PARKING_WRITE;
import static com.ecillie.fbomanager.shared.Capability.SECURITY_WRITE;
import static com.ecillie.fbomanager.shared.Capability.SERVICES_READ;
import static com.ecillie.fbomanager.shared.Capability.SERVICES_WRITE;
import static com.ecillie.fbomanager.shared.Capability.TASKS_EXECUTE;
import static com.ecillie.fbomanager.shared.Capability.TASKS_READ;
import static com.ecillie.fbomanager.shared.Capability.TASKS_WRITE;
import static com.ecillie.fbomanager.shared.Capability.VISITS_READ;
import static com.ecillie.fbomanager.shared.Capability.VISITS_WRITE;
import static com.ecillie.fbomanager.shared.Capability.WORKFORCE_READ;
import static com.ecillie.fbomanager.shared.Capability.WORKFORCE_WRITE;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecillie.fbomanager.identity.internal.SignInFixture.Browser;
import com.ecillie.fbomanager.shared.Capability;
import java.net.http.HttpResponse;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The capabilities of every seeded role, written out here and never read from
 * the database, so that a changed grant fails the build.
 */
@Testcontainers
// Closed while its database still runs, not from the JVM shutdown hook.
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=true",
		"management.server.port=0"})
@Import(SessionAuthenticationIntegrationTests.ActorController.class)
class SeededRoleMatrixIntegrationTests {

	private static final Map<String, Set<Capability>> MATRIX = Map.of("ADMINISTRATOR",
			EnumSet.of(ADMINISTRATION_READ, ADMINISTRATION_WRITE, AIRCRAFT_READ, AIRCRAFT_WRITE, PARKING_READ,
					PARKING_WRITE, VISITS_READ, VISITS_WRITE, SERVICES_READ, SERVICES_WRITE, FLEET_READ, FLEET_WRITE,
					FUEL_READ, FUEL_WRITE, WORKFORCE_READ, WORKFORCE_WRITE, TASKS_READ, TASKS_WRITE, OPERATIONS_READ,
					SECURITY_WRITE, FUEL_ADJUST, TASKS_EXECUTE, DISPATCH_OVERRIDE),
			"DISPATCHER",
			EnumSet.of(AIRCRAFT_READ, AIRCRAFT_WRITE, PARKING_READ, PARKING_WRITE, VISITS_READ, VISITS_WRITE,
					SERVICES_READ, SERVICES_WRITE, FLEET_READ, FUEL_READ, TASKS_READ, TASKS_WRITE, OPERATIONS_READ,
					TASKS_EXECUTE, DISPATCH_OVERRIDE),
			"FUEL_MANAGER",
			EnumSet.of(AIRCRAFT_READ, PARKING_READ, VISITS_READ, SERVICES_READ, FLEET_READ, FUEL_READ, FUEL_WRITE,
					TASKS_READ, OPERATIONS_READ, FUEL_ADJUST, TASKS_EXECUTE),
			"WORKFORCE_MANAGER",
			EnumSet.of(AIRCRAFT_READ, PARKING_READ, VISITS_READ, SERVICES_READ, FLEET_READ, FUEL_READ, WORKFORCE_READ,
					WORKFORCE_WRITE, TASKS_READ, TASKS_WRITE, OPERATIONS_READ, TASKS_EXECUTE),
			"OPERATOR",
			EnumSet.of(AIRCRAFT_READ, PARKING_READ, VISITS_READ, SERVICES_READ, FLEET_READ, FUEL_READ, FUEL_WRITE,
					TASKS_READ, OPERATIONS_READ, TASKS_EXECUTE),
			"VIEWER", EnumSet.of(AIRCRAFT_READ, PARKING_READ, VISITS_READ, SERVICES_READ, FLEET_READ, FUEL_READ,
					TASKS_READ, OPERATIONS_READ));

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
	void theRequestActorOfEverySeededRoleHasExactlyTheCapabilitiesOfTheMatrix() throws Exception {
		// Read before any sign-in, so that a role seeded without a row here fails.
		assertThat(this.jdbc.sql("SELECT name FROM roles").query(String.class).list())
				.containsExactlyInAnyOrderElementsOf(MATRIX.keySet());

		for (var row : MATRIX.entrySet()) {
			long workerId = SignInFixture.worker(this.jdbc, row.getKey());
			Browser browser = new Browser(this.port);
			browser.cookies.put(BrowserCookies.SESSION, this.sessions.create(workerId, null).value());

			HttpResponse<String> response = browser.get("/api/v1/test-actor");

			assertThat(response.statusCode()).as(row.getKey()).isEqualTo(200);
			assertThat(response.body()).as(row.getKey())
					.isEqualTo("worker:" + workerId + " " + workerId + " " + new TreeSet<>(row.getValue()));
		}
	}
}
