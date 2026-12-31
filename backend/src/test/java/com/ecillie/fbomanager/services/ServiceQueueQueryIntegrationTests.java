package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ServiceQueueQueryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_service_queue_test")
			.withPassword("service-queue-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private JdbcClient jdbc;

	private final ActorContext reader = new ActorContext("queue-reader", Set.of(Capability.SERVICES_READ));

	private long parked;

	private long expected;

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
	void seed() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL'),
				    ('N2', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'RAMP', 'A1')")
				.update();
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, default_unit)
				VALUES ('WATER', 'Water service', 'GALLON'), ('LAVATORY', 'Lavatory service', NULL)
				ON CONFLICT (code) DO NOTHING
				""").update();
		this.parked = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES ('N1', 'A1', 'ON_RAMP', CURRENT_TIMESTAMP) RETURNING visit_id
				""").query(Long.class).single();
		this.expected = this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, status) VALUES ('N2', 'EXPECTED') RETURNING visit_id
				""").query(Long.class).single();
	}

	@Test
	void eachRequestCarriesItsAircraftVisitStatusAndSpot() {
		long onRamp = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);
		long inbound = request(this.expected, "WATER", ServiceRequestStatus.IN_PROGRESS);

		List<QueuedServiceRequest> items = list(null, List.of(), null).items();

		assertThat(items)
				.extracting(item -> item.request().serviceRequestId(), QueuedServiceRequest::tailNumber,
						QueuedServiceRequest::visitStatus, QueuedServiceRequest::parkingSpotCode)
				.containsExactly(tuple(onRamp, "N1", VisitStatus.ON_RAMP, "A1"),
						tuple(inbound, "N2", VisitStatus.EXPECTED, null));
		assertThat(items).extracting(QueuedServiceRequest::request).containsExactly(
				this.requests.request(onRamp, this.reader), this.requests.request(inbound, this.reader));
	}

	@Test
	void theFiltersCombineAndTheTotalCountsOnlyTheirMatches() {
		long requested = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);
		long started = request(this.parked, "WATER", ServiceRequestStatus.IN_PROGRESS);
		request(this.parked, "WATER", ServiceRequestStatus.CANCELLED);
		request(this.parked, "LAVATORY", ServiceRequestStatus.REQUESTED);
		request(this.expected, "WATER", ServiceRequestStatus.REQUESTED);

		RepositoryPage<QueuedServiceRequest> page = this.requests.requests(
				new ServiceRequestFilter(this.parked,
						List.of(ServiceRequestStatus.REQUESTED, ServiceRequestStatus.IN_PROGRESS), "water"),
				new RepositoryPageRequest(0, 1, "status", Direction.ASC), this.reader);

		assertThat(page.total()).isEqualTo(2);
		assertThat(ids(page)).containsExactly(requested);
		assertThat(ids(
				list(this.parked, List.of(ServiceRequestStatus.REQUESTED, ServiceRequestStatus.IN_PROGRESS), "WATER")))
				.containsExactly(requested, started);
	}

	@Test
	void twoRequestsOfOneTypeOnOneVisitAreTwoRows() {
		long first = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);
		long second = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);

		RepositoryPage<QueuedServiceRequest> page = list(this.parked, List.of(), "WATER");

		assertThat(ids(page)).containsExactly(first, second);
		assertThat(page.total()).isEqualTo(2);
	}

	@Test
	void everySortFieldOrdersTheJoinedRowsAndBreaksTiesByRequest() {
		long first = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);
		long second = request(this.parked, "WATER", ServiceRequestStatus.REQUESTED);

		for (String sort : List.of("serviceRequestId", "aircraftVisitId", "status", "serviceTypeCode", "createdAt",
				"completedAt")) {
			RepositoryPage<QueuedServiceRequest> page = this.requests.requests(
					new ServiceRequestFilter(null, List.of(), null),
					new RepositoryPageRequest(0, 10, sort, Direction.ASC), this.reader);

			assertThat(ids(page)).as(sort).containsExactly(first, second);
		}
	}

	private long request(long visit, String type, ServiceRequestStatus status) {
		return this.jdbc.sql("""
				INSERT INTO service_requests (aircraft_visit_id, service_type_code, status)
				VALUES (:visit, :type, CAST(:status AS service_request_status)) RETURNING service_request_id
				""").param("visit", visit).param("type", type).param("status", status.name()).query(Long.class)
				.single();
	}

	private RepositoryPage<QueuedServiceRequest> list(Long visit, List<ServiceRequestStatus> statuses, String type) {
		return this.requests.requests(new ServiceRequestFilter(visit, statuses, type),
				new RepositoryPageRequest(0, 10, "serviceRequestId", Direction.ASC), this.reader);
	}

	private static List<Long> ids(RepositoryPage<QueuedServiceRequest> page) {
		return page.items().stream().map(item -> item.request().serviceRequestId()).toList();
	}
}
