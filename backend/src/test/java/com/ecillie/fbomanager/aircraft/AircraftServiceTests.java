package com.ecillie.fbomanager.aircraft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftDetail;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFuelType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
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
class AircraftServiceTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_aircraft_test")
			.withPassword("aircraft-test-password");

	private static final AircraftModelKey PISTON_MODEL = new AircraftModelKey("Cessna", "172");

	private static final AircraftModelKey JET_MODEL = new AircraftModelKey("Cessna", "Citation");

	@Autowired
	private AircraftService aircraft;

	@Autowired
	private AdministrationService administration;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.AIRCRAFT_READ, Capability.AIRCRAFT_WRITE));

	private final ActorContext administrator = new ActorContext("admin-" + UUID.randomUUID(),
			Set.of(Capability.ADMINISTRATION_WRITE));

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
	void seedReferences() {
		this.jdbc.sql("DELETE FROM aircraft").update();
		this.jdbc.sql("DELETE FROM aircraft_models").update();
		this.jdbc.sql("DELETE FROM aircraft_manufacturers").update();
		this.jdbc.sql("DELETE FROM aircraft_categories").update();
		this.jdbc.sql("DELETE FROM aircraft_operation_types").update();
		this.jdbc.sql("""
				INSERT INTO fuel_types (code, name, default_unit, is_active)
				VALUES ('TEST_FUEL', 'Test fuel', 'US_GALLON', TRUE), ('OLD_FUEL', 'Old fuel', 'US_GALLON', FALSE)
				ON CONFLICT (code) DO UPDATE SET is_active = EXCLUDED.is_active
				""").update();
		this.aircraft.createManufacturer(new AircraftManufacturer("Cessna", null), this.writer);
		this.aircraft.createCategory(new AircraftCategory("PISTON", "Piston", null, null), this.writer);
		this.aircraft.createCategory(new AircraftCategory("JET", "Jet", null, null), this.writer);
		this.aircraft.createModel(new AircraftModel(PISTON_MODEL, "PISTON", "C172", true, null), this.writer);
		this.aircraft.createModel(new AircraftModel(JET_MODEL, "JET", null, true, null), this.writer);
		this.aircraft.createOperationType(new AircraftOperationType("PRIVATE", "Private", null, true, null),
				this.writer);
		this.aircraft.createOperationType(new AircraftOperationType("CHARTER", "Charter", null, true, null),
				this.writer);
	}

	@Test
	void aTailNumberIsNormalizedAndTheSameOneInAnyCaseIsAConflictThatChangesNothing() {
		Aircraft created = this.aircraft.createAircraft(details(" n123ab ").notes("Original").build(), this.writer);
		assertThat(created.tailNumber()).isEqualTo("N123AB");

		assertThatThrownBy(() -> this.aircraft.createAircraft(details("N123Ab").model(JET_MODEL).notes("Other").build(),
				this.writer)).isInstanceOfSatisfying(DomainConflictException.class,
						failure -> assertThat(failure.code()).isEqualTo("AIRCRAFT_CONFLICT"));

		assertThat(stored("n123ab")).extracting(Aircraft::modelKey, Aircraft::notes).containsExactly(PISTON_MODEL,
				"Original");
		assertThat(events()).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(strings = {"N1/2", "N1;2", "N1%2", "N1\\2", "..", "N 12", "-N12", "N", "N123456789012"})
	void aTailNumberThatAPathCannotCarryOrIsMalformedIsRefused(String tailNumber) {
		assertFailure(() -> this.aircraft.createAircraft(details(tailNumber).build(), this.writer),
				DomainValidationException.class, "AIRCRAFT_TAIL_NUMBER_INVALID");
		assertThat(events()).isEmpty();
	}

	@Test
	void anUpdateReplacesTheDetailsAndKeepsTheTailNumberAndActiveState() {
		long owner = customer("Owner");
		this.aircraft.createAircraft(details("N1").owner(owner).notes("Old").build(), this.writer);
		this.aircraft.deactivateAircraft("n1", this.writer);

		Aircraft updated = this.aircraft.updateAircraft(
				details("n1").model(JET_MODEL).operationType("charter").fuelType("jet_a").build(), this.writer);

		assertThat(updated).extracting("tailNumber", "modelKey", "operationTypeCode", "fuelTypeCode", "ownerCustomerId",
				"notes", "active").containsExactly("N1", JET_MODEL, "CHARTER", "JET_A", null, null, false);
		assertThat(stored("N1")).isEqualTo(updated);
	}

	@Test
	void everyWriteIsAuditedWithoutStoringNotes() {
		this.aircraft.createAircraft(details("N1").notes("Private remark").build(), this.writer);
		this.aircraft.updateAircraft(details("N1").notes("Other remark").build(), this.writer);
		assertThat(this.aircraft.deactivateAircraft("N1", this.writer).active()).isFalse();
		assertThat(this.aircraft.activateAircraft("N1", this.writer).active()).isTrue();

		assertThat(events()).extracting("action", "outcome", "target_type", "target_id", "changed").containsExactly(
				tuple("AIRCRAFT_CREATE", "success", "AIRCRAFT", "N1",
						"tailNumber,manufacturerName,modelName,operationTypeCode,fuelTypeCode,notes,active"),
				tuple("AIRCRAFT_UPDATE", "success", "AIRCRAFT", "N1", "notes"),
				tuple("AIRCRAFT_DEACTIVATE", "success", "AIRCRAFT", "N1", "active"),
				tuple("AIRCRAFT_ACTIVATE", "success", "AIRCRAFT", "N1", "active"));
		assertThat(events()).allSatisfy(event -> assertThat(event.get("before_text") + " " + event.get("after_text"))
				.doesNotContain("remark", "notes"));
	}

	@ParameterizedTest
	@MethodSource("missingReferences")
	void aMissingReferenceIsNotFoundAndNothingChanges(BiConsumer<Details, AircraftServiceTests> change, String code) {
		Details invalid = details("N2");
		change.accept(invalid, this);
		assertFailure(() -> this.aircraft.createAircraft(invalid.build(), this.writer), DomainNotFoundException.class,
				code);

		Aircraft existing = this.aircraft.createAircraft(details("N1").build(), this.writer);
		assertFailure(() -> this.aircraft.updateAircraft(invalid.tailNumber("N1").build(), this.writer),
				DomainNotFoundException.class, code);

		assertThat(stored("N1")).isEqualTo(existing);
		assertThat(events()).hasSize(1);
	}

	@ParameterizedTest
	@MethodSource("inactiveReferences")
	void aNewReferenceToAnInactiveRecordIsRefused(BiConsumer<Details, AircraftServiceTests> change, String code) {
		Details invalid = details("N2");
		change.accept(invalid, this);
		assertFailure(() -> this.aircraft.createAircraft(invalid.build(), this.writer), DomainValidationException.class,
				code);

		Aircraft existing = this.aircraft.createAircraft(details("N1").build(), this.writer);
		assertFailure(() -> this.aircraft.updateAircraft(invalid.tailNumber("N1").build(), this.writer),
				DomainValidationException.class, code);

		assertThat(stored("N1")).isEqualTo(existing);
		assertThat(events()).hasSize(1);
	}

	@Test
	void anExistingReferenceThatBecameInactiveSurvivesAnEdit() {
		long owner = customer("Owner");
		long operator = customer("Operator");
		Details details = details("N1").owner(owner).operator(operator);
		this.aircraft.createAircraft(details.build(), this.writer);
		this.aircraft.deactivateModel(PISTON_MODEL, this.writer);
		this.aircraft.deactivateOperationType("PRIVATE", this.writer);
		this.jdbc.sql("UPDATE fuel_types SET is_active = FALSE WHERE code = 'TEST_FUEL'").update();
		this.administration.deactivateCustomer(owner, this.administrator);
		this.administration.deactivateCustomer(operator, this.administrator);

		assertThat(this.aircraft.updateAircraft(details.notes("Edited").build(), this.writer).notes())
				.isEqualTo("Edited");

		// The same inactive customer in another role is a new reference.
		assertFailure(() -> this.aircraft.updateAircraft(details.operator(owner).build(), this.writer),
				DomainValidationException.class, "CUSTOMER_INACTIVE");
	}

	@Test
	void readingOneAircraftReturnsItsModelCategoryFuelAndCustomerSummaries() {
		long owner = customer("Owner");
		long operator = customer("Operator");
		this.aircraft.createAircraft(details("N1").owner(owner).operator(operator).build(), this.writer);
		this.aircraft.createAircraft(details("N2").build(), this.writer);
		this.administration.deactivateCustomer(operator, this.administrator);

		AircraftDetail detail = this.aircraft.aircraft("n1", this.writer);

		assertThat(detail.aircraft().tailNumber()).isEqualTo("N1");
		assertThat(detail.model()).extracting("key", "icaoTypeCode").containsExactly(PISTON_MODEL, "C172");
		assertThat(detail.category()).extracting("code", "name").containsExactly("PISTON", "Piston");
		assertThat(detail.fuelType()).isEqualTo(new AircraftFuelType("TEST_FUEL", "Test fuel", "US_GALLON", true));
		assertThat(detail.owner()).extracting(CustomerSummary::customerId, CustomerSummary::active)
				.containsExactly(owner, true);
		assertThat(detail.operator()).extracting(CustomerSummary::customerId, CustomerSummary::active)
				.containsExactly(operator, false);
		AircraftDetail unowned = this.aircraft.aircraft("N2", this.writer);
		assertThat(unowned.owner()).isNull();
		assertThat(unowned.operator()).isNull();
	}

	@Test
	void anUnknownTailNumberIsNotFound() {
		assertFailure(() -> this.aircraft.aircraft("N404", this.writer), DomainNotFoundException.class,
				"AIRCRAFT_NOT_FOUND");
		assertFailure(() -> this.aircraft.updateAircraft(details("N404").build(), this.writer),
				DomainNotFoundException.class, "AIRCRAFT_NOT_FOUND");
		assertFailure(() -> this.aircraft.deactivateAircraft("N404", this.writer), DomainNotFoundException.class,
				"AIRCRAFT_NOT_FOUND");
		assertFailure(() -> this.aircraft.activateAircraft("N404", this.writer), DomainNotFoundException.class,
				"AIRCRAFT_NOT_FOUND");
		assertThat(events()).isEmpty();
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<AircraftService, ActorContext> write,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.AIRCRAFT_WRITE)));

		assertThatThrownBy(() -> write.accept(this.aircraft, outsider))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(this.jdbc.sql("SELECT count(*) FROM aircraft").query(Long.class).single()).isZero();
		assertThat(events()).singleElement().satisfies(
				event -> assertThat(event).containsEntry("action", action).containsEntry("outcome", "denied"));
	}

	@Test
	void aReadWithoutTheReadCapabilityIsRefused() {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.AIRCRAFT_READ)));

		assertThatThrownBy(() -> this.aircraft.aircraft("N1", outsider))
				.isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		return Stream.of(
				write("AIRCRAFT_CREATE", (service, actor) -> service.createAircraft(details("N1").build(), actor)),
				write("AIRCRAFT_UPDATE", (service, actor) -> service.updateAircraft(details("N1").build(), actor)),
				write("AIRCRAFT_DEACTIVATE", (service, actor) -> service.deactivateAircraft("N1", actor)),
				write("AIRCRAFT_ACTIVATE", (service, actor) -> service.activateAircraft("N1", actor)));
	}

	private static Arguments write(String action, BiConsumer<AircraftService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private static Stream<Arguments> missingReferences() {
		return Stream.of(
				reference((details, test) -> details.model(new AircraftModelKey("Cessna", "999")),
						"AIRCRAFT_MODEL_NOT_FOUND"),
				reference((details, test) -> details.operationType("NONE"), "OPERATION_TYPE_NOT_FOUND"),
				reference((details, test) -> details.fuelType("NONE"), "FUEL_TYPE_NOT_FOUND"),
				reference((details, test) -> details.owner(Long.MAX_VALUE), "CUSTOMER_NOT_FOUND"),
				reference((details, test) -> details.operator(Long.MAX_VALUE), "CUSTOMER_NOT_FOUND"));
	}

	private static Stream<Arguments> inactiveReferences() {
		return Stream.of(reference((details, test) -> {
			test.aircraft.deactivateModel(JET_MODEL, test.writer);
			details.model(JET_MODEL);
		}, "AIRCRAFT_MODEL_INACTIVE"), reference((details, test) -> {
			test.aircraft.deactivateOperationType("CHARTER", test.writer);
			details.operationType("CHARTER");
		}, "OPERATION_TYPE_INACTIVE"), reference((details, test) -> details.fuelType("OLD_FUEL"), "FUEL_TYPE_INACTIVE"),
				reference((details, test) -> details.owner(test.inactiveCustomer()), "CUSTOMER_INACTIVE"),
				reference((details, test) -> details.operator(test.inactiveCustomer()), "CUSTOMER_INACTIVE"));
	}

	private static Arguments reference(BiConsumer<Details, AircraftServiceTests> change, String code) {
		return Arguments.of(change, code);
	}

	private static <T extends DomainException> void assertFailure(ThrowingCallable operation, Class<T> type,
			String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(type,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private long customer(String name) {
		return this.administration
				.createCustomer(new Customer(null, name + " " + UUID.randomUUID(), null, null, null, true, null),
						this.administrator)
				.customerId();
	}

	private long inactiveCustomer() {
		long id = customer("Inactive");
		this.administration.deactivateCustomer(id, this.administrator);
		return id;
	}

	private Aircraft stored(String tailNumber) {
		return this.aircraft.aircraft(tailNumber, this.writer).aircraft();
	}

	// Only the events about aircraft, not those for the seeded catalog.
	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject AND target_type = 'AIRCRAFT' ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}

	private static Details details(String tailNumber) {
		return new Details(tailNumber);
	}

	/** The details of an aircraft, valid until a test changes one. */
	private static final class Details {

		private String tailNumber;
		private AircraftModelKey model = PISTON_MODEL;
		private String operationType = "PRIVATE";
		private String fuelType = "TEST_FUEL";
		private Long owner;
		private Long operator;
		private String notes;

		Details(String tailNumber) {
			this.tailNumber = tailNumber;
		}

		Details tailNumber(String value) {
			this.tailNumber = value;
			return this;
		}

		Details model(AircraftModelKey value) {
			this.model = value;
			return this;
		}

		Details operationType(String value) {
			this.operationType = value;
			return this;
		}

		Details fuelType(String value) {
			this.fuelType = value;
			return this;
		}

		Details owner(Long value) {
			this.owner = value;
			return this;
		}

		Details operator(Long value) {
			this.operator = value;
			return this;
		}

		Details notes(String value) {
			this.notes = value;
			return this;
		}

		Aircraft build() {
			return new Aircraft(this.tailNumber, this.model, this.operationType, this.fuelType, this.owner,
					this.operator, this.notes, true, null);
		}
	}
}
