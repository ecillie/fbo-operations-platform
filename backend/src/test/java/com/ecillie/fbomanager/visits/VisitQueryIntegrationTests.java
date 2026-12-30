package com.ecillie.fbomanager.visits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.ServiceSummary;
import com.ecillie.fbomanager.visits.VisitModels.TaskSummary;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;
import com.ecillie.fbomanager.visits.internal.JdbcVisitRepository;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class VisitQueryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_visit_query_test")
			.withPassword("visit-query-test-password");

	private static final Instant FROM = Instant.parse("2026-03-10T00:00:00Z");
	private static final Instant BEFORE = Instant.parse("2026-03-11T00:00:00Z");

	@Autowired
	private VisitQueries visits;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private PersistenceExceptionMapper failures;

	@DynamicPropertySource
	static void databaseProperties(DynamicPropertyRegistry registry) {
		registry.add("fbo.database.url", POSTGRES::getJdbcUrl);
		registry.add("fbo.database.username", POSTGRES::getUsername);
		registry.add("fbo.database.password", POSTGRES::getPassword);
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
		registry.add("spring.flyway.user", POSTGRES::getUsername);
		registry.add("spring.flyway.password", POSTGRES::getPassword);
		registry.add("spring.flyway.placeholders.applicationRole", POSTGRES::getUsername);
	}

	@BeforeEach
	void reset() {
		for (String table : List.of("tasks", "service_requests", "aircraft_visits", "aircraft", "aircraft_models",
				"aircraft_manufacturers", "parking_spots")) {
			this.jdbc.sql("DELETE FROM " + table).update();
		}
		this.jdbc.sql("UPDATE parking_areas SET parent_area_code = NULL").update();
		this.jdbc.sql("DELETE FROM parking_areas").update();
		this.jdbc.sql("DELETE FROM service_types WHERE code = 'TEST_WASH'").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna')").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON')
				""").update();
	}

	@Test
	void departureWindowUsesTheActualDepartureAndFallsBackToTheEstimate() {
		long atStart = visit("N1", null, "DEPARTED", null, FROM);
		long estimatedOnly = visit("N2", null, "EXPECTED", FROM.plusSeconds(60), null);
		long actualInside = visit("N3", null, "DEPARTED", BEFORE.plusSeconds(60), FROM.plusSeconds(120));
		long atEnd = visit("N4", null, "DEPARTED", null, BEFORE);
		long actualOutside = visit("N5", null, "DEPARTED", FROM.plusSeconds(60), FROM.minusSeconds(1));
		visit("N6", null, "EXPECTED", null, null);

		assertThat(ids(departures(FROM, BEFORE))).containsExactly(atStart, estimatedOnly, actualInside);
		assertThat(ids(departures(FROM, null))).containsExactly(atStart, estimatedOnly, actualInside, atEnd);
		assertThat(ids(departures(null, FROM))).containsExactly(actualOutside);
		assertThat(departures(FROM, BEFORE).total()).isEqualTo(3);
	}

	@Test
	void reversedOrEmptyDepartureWindowIsRefused() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new VisitFilter(null, null, null, null, null, null, BEFORE, FROM))
				.withMessage("departureFrom must be before departureBefore");
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new VisitFilter(null, null, null, null, null, null, FROM, FROM));
	}

	@Test
	void areaFilterIncludesSpotsInEveryAreaBeneathIt() {
		area("RAMP", null);
		area("EAST", "RAMP");
		area("EAST-A", "EAST");
		area("HANGAR", null);
		spot("ROOT-1", "RAMP");
		spot("DEEP-1", "EAST-A");
		spot("HANGAR-1", "HANGAR");
		long inRoot = visit("N1", "ROOT-1", "ON_RAMP", null, null);
		long twoLevelsBelow = visit("N2", "DEEP-1", "ON_RAMP", null, null);
		visit("N3", "HANGAR-1", "ON_RAMP", null, null);
		visit("N4", null, "EXPECTED", null, null);

		assertThat(ids(inArea("ramp"))).containsExactly(inRoot, twoLevelsBelow);
		assertThat(inArea("ramp").total()).isEqualTo(2);
		assertThat(ids(inArea("EAST"))).containsExactly(twoLevelsBelow);
		assertThat(inArea("NOWHERE").items()).isEmpty();
		assertThat(inArea("NOWHERE").total()).isZero();
	}

	@Test
	void detailListsEachServiceAndTaskOnceWithoutAdditionalStatements() {
		long bare = visit("N1", null, "EXPECTED", null, null);
		long busy = visit("N2", null, "EXPECTED", null, null);
		this.jdbc.sql("INSERT INTO service_types (code, name) VALUES ('TEST_WASH', 'Test wash')").update();
		for (int index = 1; index <= 3; index++) {
			this.jdbc.sql("""
					INSERT INTO service_requests (aircraft_visit_id, service_type_code) VALUES (:visit, 'TEST_WASH')
					""").param("visit", busy).update();
			this.jdbc.sql("INSERT INTO tasks (aircraft_visit_id, title) VALUES (:visit, :title)").param("visit", busy)
					.param("title", "Task " + index).update();
		}
		AtomicInteger statements = new AtomicInteger();
		JdbcVisitRepository repository = new JdbcVisitRepository(JdbcClient.create(counting(statements)),
				this.failures);

		OperationalVisitDetail empty = repository.findOperationalDetail(bare).orElseThrow();
		int statementsForNone = statements.getAndSet(0);
		OperationalVisitDetail full = repository.findOperationalDetail(busy).orElseThrow();

		assertThat(empty.services()).isEmpty();
		assertThat(empty.tasks()).isEmpty();
		assertThat(full.services()).extracting(ServiceSummary::serviceRequestId).hasSize(3).doesNotHaveDuplicates();
		assertThat(full.tasks()).extracting(TaskSummary::title).containsExactlyInAnyOrder("Task 1", "Task 2", "Task 3");
		assertThat(statementsForNone).isPositive();
		assertThat(statements).hasValue(statementsForNone);
	}

	/** Counts every statement executed on a connection of the returned source. */
	private DataSource counting(AtomicInteger statements) {
		return new DelegatingDataSource(this.dataSource) {
			@Override
			public Connection getConnection() throws SQLException {
				return counted(Connection.class, super.getConnection(), statements);
			}
		};
	}

	private static <T> T counted(Class<T> type, T target, AtomicInteger statements) {
		InvocationHandler handler = (proxy, method, arguments) -> {
			if (target instanceof Statement && method.getName().startsWith("execute")) {
				statements.incrementAndGet();
			}
			Object result;
			try {
				result = method.invoke(target, arguments);
			} catch (InvocationTargetException failure) {
				throw failure.getCause();
			}
			return switch (result) {
				case CallableStatement call -> counted(CallableStatement.class, call, statements);
				case PreparedStatement prepared -> counted(PreparedStatement.class, prepared, statements);
				case Statement statement -> counted(Statement.class, statement, statements);
				case null, default -> result;
			};
		};
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
	}

	private RepositoryPage<VisitDetail> departures(Instant from, Instant before) {
		return list(new VisitFilter(null, null, null, null, null, null, from, before));
	}

	private RepositoryPage<VisitDetail> inArea(String areaCode) {
		return list(new VisitFilter(null, null, null, null, null, areaCode, null, null));
	}

	private RepositoryPage<VisitDetail> list(VisitFilter filter) {
		return this.visits.findOperationalDetails(filter, new RepositoryPageRequest(0, 25, "visitId", Direction.ASC));
	}

	private static List<Long> ids(RepositoryPage<VisitDetail> page) {
		return page.items().stream().map(detail -> detail.visit().visitId()).toList();
	}

	private void area(String code, String parent) {
		this.jdbc.sql("INSERT INTO parking_areas (area_code, parent_area_code, name) VALUES (:code, :parent, :code)")
				.param("code", code).param("parent", parent).update();
	}

	private void spot(String code, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", code).param("area", areaCode).update();
	}

	private long visit(String tail, String spotCode, String status, Instant estimatedDeparture,
			Instant actualDeparture) {
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		boolean arrived = "ON_RAMP".equals(status) || "DEPARTED".equals(status);
		return this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at,
				    estimated_departure_at, actual_departure_at)
				VALUES (:tail, :spot, CAST(:status AS visit_status), :arrival, :estimated, :actual)
				RETURNING visit_id
				""").param("tail", tail).param("spot", spotCode).param("status", status)
				.param("arrival", arrived ? FROM.minusSeconds(86_400).atOffset(ZoneOffset.UTC) : null)
				.param("estimated", estimatedDeparture == null ? null : estimatedDeparture.atOffset(ZoneOffset.UTC))
				.param("actual", actualDeparture == null ? null : actualDeparture.atOffset(ZoneOffset.UTC))
				.query(Long.class).single();
	}
}
