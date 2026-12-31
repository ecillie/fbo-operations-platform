package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Adjustment;
import com.ecillie.fbomanager.fuel.FuelInventoryService.Dispense;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.services.ServiceRequestService.UpdateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.CancelVisit;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import com.ecillie.fbomanager.visits.VisitService.VisitTransition;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
class ServiceRequestEditIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_request_edit_test")
			.withPassword("request-edit-test-password");

	@Autowired
	private ServiceRequestService requests;

	@Autowired
	private FuelInventoryService fuel;

	@Autowired
	private VisitService visits;

	@Autowired
	private JdbcClient jdbc;

	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.SERVICES_READ, Capability.SERVICES_WRITE, Capability.VISITS_WRITE));

	private long visit;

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
		this.jdbc.sql("UPDATE fuel_types SET is_active = TRUE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N1', 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").update();
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES ('RAMP', 'Ramp')").update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES ('A1', 'RAMP', 'A1')")
				.update();
		this.jdbc.sql("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit)
				VALUES ('TEST_FUELING', 'Test fueling', TRUE, 'US_GALLON'), ('WATER', 'Water service', FALSE, 'GALLON')
				ON CONFLICT (code) DO UPDATE SET is_active = TRUE
				""").update();
		Instant arrival = Instant.now().minus(Duration.ofHours(1));
		this.visit = this.visits
				.create(new CreateVisit("N1", arrival, arrival.plus(Duration.ofHours(2)), null), this.writer, key())
				.value().visitId();
	}

	@Test
	void anEditReplacesTheFourFieldsAndLeavesOneEvent() {
		long request = fuelRequest();
		aircraftTakes("JET_A");

		ServiceRequest edited = edit(request, "jet_a", "7.500", "liter", "Behind the hangar");

		assertThat(edited).isEqualTo(this.requests.request(request, this.writer));
		assertThat(edited.fuelTypeCode()).isEqualTo("JET_A");
		assertThat(edited.requestedQuantity()).isEqualTo(quantity("7.500"));
		assertThat(edited.quantityUnit()).isEqualTo("LITER");
		assertThat(edited.notes()).isEqualTo("Behind the hangar");
		assertThat(edited.status()).isEqualTo(ServiceRequestStatus.REQUESTED);
		assertThat(updateEvents()).singleElement().satisfies(event -> {
			assertThat(event).containsEntry("outcome", "success").containsEntry("target_id", Long.toString(request))
					.containsEntry("changed", "fuelTypeCode,requestedQuantity,quantityUnit,notes");
			assertThat((String) event.get("after_text")).contains("JET_A").doesNotContain("notes", "hangar");
		});
	}

	@Test
	void anEditKeepsAServiceTypeThatIsNowInactive() {
		long request = waterRequest();
		this.jdbc.sql("UPDATE service_types SET is_active = FALSE WHERE code = 'WATER'").update();

		ServiceRequest edited = edit(request, null, "3.000", null, null);

		assertThat(edited.serviceTypeCode()).isEqualTo("WATER");
		assertThat(edited.requestedQuantity()).isEqualTo(quantity("3.000"));
		assertThat(edited.quantityUnit()).isEqualTo("GALLON");
		assertThat(edited.notes()).isNull();
	}

	@Test
	void anEditRunsTheChecksOfANewRequest() {
		long water = waterRequest();
		long fueling = fuelRequest();

		assertRefused("FUEL_REQUEST_INVALID", () -> edit(water, "AVGAS_100LL", "3.000", null, null));
		assertRefused("SERVICE_QUANTITY_INVALID", () -> edit(water, null, null, "GALLON", null));
		assertRefused("SERVICE_QUANTITY_INVALID", () -> edit(water, null, "0.000", null, null));
		assertRefused("FUEL_REQUEST_INVALID", () -> edit(fueling, "AVGAS_100LL", "5.000", null, null));
		assertRefused("FUEL_TYPE_NOT_FOUND", () -> edit(fueling, "DIESEL", "5.000", "US_GALLON", null));
		assertRefused("FUEL_TYPE_MISMATCH", () -> edit(fueling, "JET_A", "5.000", "US_GALLON", null));
		this.jdbc.sql("UPDATE fuel_types SET is_active = FALSE WHERE code = 'JET_A'").update();
		assertRefused("FUEL_TYPE_INACTIVE", () -> edit(fueling, "JET_A", "5.000", "US_GALLON", null));
		assertThat(updateEvents()).isEmpty();
	}

	@Test
	void anUnchangedFuelTypeIsAcceptedWhenItIsNoLongerUsable() {
		long request = fuelRequest();
		aircraftTakes("JET_A");
		this.jdbc.sql("UPDATE fuel_types SET is_active = FALSE WHERE code = 'AVGAS_100LL'").update();

		assertThat(edit(request, "avgas_100ll", "6.000", "US_GALLON", null).fuelTypeCode()).isEqualTo("AVGAS_100LL");
	}

	@Test
	void aFinishedRequestCannotBeEdited() {
		long completed = waterRequest();
		long cancelled = waterRequest();
		this.requests.start(completed, this.writer, key());
		this.requests.complete(completed, null, this.writer, key());
		this.requests.cancel(cancelled, null, this.writer, key());

		String message = "A completed or cancelled service request cannot be edited.";
		assertStateRefused(message, "COMPLETED", () -> edit(completed, null, "3.000", null, null));
		assertStateRefused(message, "CANCELLED", () -> edit(cancelled, null, "3.000", null, null));
		assertStateRefused(message, "CANCELLED", () -> edit(cancelled, null, "5.000", null, null));
		assertThat(updateEvents()).isEmpty();
	}

	@Test
	void anUnchangedEditAnswersTheRequestAsItIsWithoutAnEvent() {
		long fueling = fuelRequest();
		long water = waterRequest();
		long bare = create("WATER", null, null, null);
		ServiceRequest fuelingBefore = this.requests.request(fueling, this.writer);
		ServiceRequest waterBefore = this.requests.request(water, this.writer);
		ServiceRequest bareBefore = this.requests.request(bare, this.writer);

		assertThat(edit(fueling, "avgas_100ll", "005.000", "us_gallon", null)).isEqualTo(fuelingBefore);
		assertThat(edit(water, null, "5.000", null, null)).isEqualTo(waterBefore);
		assertThat(edit(bare, null, null, null, null)).isEqualTo(bareBefore);

		// The stored update time shows that no row was written.
		assertThat(this.requests.request(fueling, this.writer)).isEqualTo(fuelingBefore);
		assertThat(this.requests.request(water, this.writer)).isEqualTo(waterBefore);
		assertThat(this.requests.request(bare, this.writer)).isEqualTo(bareBefore);
		assertThat(updateEvents()).isEmpty();
	}

	@Test
	void anEditOfOneFieldIsSaved() {
		long request = waterRequest();

		assertThat(edit(request, null, "5.000", null, "Aft tank").notes()).isEqualTo("Aft tank");
		assertThat(edit(request, null, "5.000", "LITER", "Aft tank").quantityUnit()).isEqualTo("LITER");
		assertThat(edit(request, null, "5.001", "LITER", "Aft tank").requestedQuantity()).isEqualTo(quantity("5.001"));
		assertThat(edit(request, null, null, null, "Aft tank").requestedQuantity()).isNull();
		assertThat(updateEvents()).extracting(event -> event.get("changed")).containsExactlyInAnyOrder("notes",
				"quantityUnit", "requestedQuantity", "requestedQuantity,quantityUnit");
	}

	@Test
	void anUnchangedEditStillRunsTheChecks() {
		long request = waterRequest();
		ActorContext reader = new ActorContext(this.subject, Set.of(Capability.SERVICES_READ));
		UpdateServiceRequest unchanged = new UpdateServiceRequest(request, null, quantity("5.000"), "GALLON", null);

		assertRefused("CAPABILITY_REQUIRED", () -> this.requests.update(unchanged, reader));
		this.jdbc.sql("UPDATE service_requests SET requested_quantity = NULL WHERE service_request_id = :id")
				.param("id", request).update();
		assertRefused("SERVICE_QUANTITY_INVALID", () -> edit(request, null, null, "GALLON", null));
	}

	@Test
	void theRequestsOfAVisitNeedAVisit() {
		RepositoryPageRequest page = new RepositoryPageRequest(0, 10, "createdAt", Direction.ASC);

		assertThatThrownBy(
				() -> this.requests.visitRequests(new ServiceRequestFilter(null, List.of(), null), page, this.writer))
				.isInstanceOf(IllegalArgumentException.class).hasMessage("aircraftVisitId must not be null");
		assertRefused("VISIT_NOT_FOUND", () -> this.requests
				.visitRequests(new ServiceRequestFilter(Long.MAX_VALUE, List.of(), null), page, this.writer));
	}

	@Test
	void aStartedRequestKeepsItsFuelType() {
		long request = fuelRequest();
		this.requests.start(request, this.writer, key());
		aircraftTakes("JET_A");

		assertStateRefused("The fuel type cannot change once the service is in progress.", "IN_PROGRESS",
				() -> edit(request, "JET_A", "5.000", "US_GALLON", null));
		assertThat(edit(request, "AVGAS_100LL", "8.000", "LITER", null).status())
				.isEqualTo(ServiceRequestStatus.IN_PROGRESS);
	}

	@Test
	void recordedFuelFixesTheFuelTypeAndUnit() {
		long request = fuelRequest();
		dispense(request);
		aircraftTakes("JET_A");

		assertRefused("SERVICE_REQUEST_FUEL_RECORDED", () -> edit(request, "JET_A", "5.000", "US_GALLON", null));
		assertRefused("SERVICE_REQUEST_FUEL_RECORDED", () -> edit(request, "AVGAS_100LL", "5.000", "LITER", null));

		ServiceRequest edited = edit(request, "AVGAS_100LL", "9.000", "us_gallon", "Top off");
		assertThat(edited.requestedQuantity()).isEqualTo(quantity("9.000"));
		assertThat(edited.notes()).isEqualTo("Top off");
		assertThat(updateEvents()).hasSize(1);
	}

	@Test
	void anEditOnACancelledVisitIsRefused() {
		long request = waterRequest();
		this.requests.cancel(request, null, this.writer, key());
		this.visits.cancel(new CancelVisit(this.visit, null), this.writer, key());

		assertRefused("VISIT_CANCELLED", () -> edit(request, null, "3.000", null, null));
		assertRefused("VISIT_CANCELLED", () -> edit(request, null, "5.000", null, null));
		assertThat(updateEvents()).isEmpty();
	}

	@Test
	void anEditOnADepartedVisitIsAccepted() {
		long request = waterRequest();
		this.visits.markInbound(this.visit, this.writer, key());
		this.visits.arrive(new ArriveVisit(this.visit, "A1", Instant.now().minus(Duration.ofMinutes(30)), null),
				this.writer, key());
		this.visits.depart(new VisitTransition(this.visit, Instant.now()), this.writer, key());

		assertThat(edit(request, null, "3.000", null, null).requestedQuantity()).isEqualTo(quantity("3.000"));
	}

	@Test
	void anUnknownRequestIsNotFound() {
		assertRefused("SERVICE_REQUEST_NOT_FOUND", () -> edit(Long.MAX_VALUE, null, null, null, null));
	}

	private ServiceRequest edit(long request, String fuelType, String quantity, String unit, String notes) {
		UpdateServiceRequest command = new UpdateServiceRequest(request, fuelType,
				quantity == null ? null : quantity(quantity), unit, notes);
		return this.requests.update(command, this.writer);
	}

	private long fuelRequest() {
		return create("TEST_FUELING", "AVGAS_100LL", quantity("5.000"), "US_GALLON");
	}

	private long waterRequest() {
		return create("WATER", null, quantity("5.000"), null);
	}

	private long create(String type, String fuelType, FixedPrecisionQuantity quantity, String unit) {
		CreateServiceRequest command = new CreateServiceRequest(this.visit, type, fuelType, quantity, unit, null, null);
		return this.requests.create(command, this.writer, key()).value().serviceRequestId();
	}

	private void aircraftTakes(String fuelType) {
		this.jdbc.sql("UPDATE aircraft SET fuel_type_code = :fuel WHERE tail_number = 'N1'").param("fuel", fuelType)
				.update();
	}

	private void dispense(long request) {
		this.jdbc.sql("""
				INSERT INTO service_vehicle_types (code, name, is_fuel_truck)
				VALUES ('TEST_FUEL_TRUCK', 'Test fuel truck', TRUE) ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO service_vehicles (identifier, service_vehicle_type_code)
				VALUES ('TRUCK_1', 'TEST_FUEL_TRUCK') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("""
				INSERT INTO fuel_trucks (service_vehicle_identifier, fuel_type_code, capacity, quantity_unit)
				VALUES ('TRUCK_1', 'AVGAS_100LL', 1000, 'US_GALLON') ON CONFLICT DO NOTHING
				""").update();
		this.jdbc.sql("INSERT INTO roles (name) VALUES ('Fueller') ON CONFLICT DO NOTHING").update();
		long worker = this.jdbc.sql("""
				INSERT INTO workers (role_name, first_name, last_name) VALUES ('Fueller', 'Ada', 'Fueller')
				RETURNING worker_id
				""").query(Long.class).single();
		ActorContext fueller = new ActorContext(this.subject, Set.of(Capability.FUEL_WRITE, Capability.FUEL_ADJUST),
				worker);
		this.fuel.adjust(new Adjustment(null, "TRUCK_1", quantity("100.000"), "US_GALLON", Instant.now(), "Test load"),
				fueller, key());
		this.fuel.dispense(new Dispense("TRUCK_1", request, quantity("5.000"), "US_GALLON", Instant.now(), null),
				fueller, key());
	}

	private List<Map<String, Object>> updateEvents() {
		return this.jdbc.sql("""
				SELECT outcome, target_id, array_to_string(changed_fields, ',') AS changed,
				    after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject AND action = 'SERVICE_REQUEST_UPDATE'
				""").param("subject", this.subject).query().listOfRows();
	}

	private static void assertRefused(String code, ThrowingCallable command) {
		assertThatThrownBy(command).isInstanceOfSatisfying(DomainException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private static void assertStateRefused(String message, String status, ThrowingCallable command) {
		assertThatThrownBy(command).hasMessage(message).isInstanceOfSatisfying(DomainException.class, failure -> {
			assertThat(failure.code()).isEqualTo("SERVICE_REQUEST_STATE_CONFLICT");
			assertThat(failure.details()).isEqualTo(Map.of("currentStatus", status));
		});
	}

	private static FixedPrecisionQuantity quantity(String value) {
		return new FixedPrecisionQuantity(value);
	}

	private static IdempotencyKey key() {
		return new IdempotencyKey(UUID.randomUUID().toString());
	}
}
