package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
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
class ServiceTypeServiceIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_services_test")
			.withPassword("services-test-password");

	@Autowired
	private ServiceTypeService types;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.SERVICES_READ, Capability.SERVICES_WRITE));

	private final ActorContext reader = new ActorContext(this.subject, Set.of(Capability.SERVICES_READ));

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
	void removeTypes() {
		this.jdbc.sql("TRUNCATE service_types, aircraft_manufacturers CASCADE").update();
	}

	@Test
	void aReaderListsAndReadsTypes() {
		ServiceType tow = create("TOW", "Tow");
		create("GPU", "Ground power");
		ServiceType inactive = this.types.deactivateType("GPU", null, this.writer);
		RepositoryPageRequest page = new RepositoryPageRequest(0, 10, "code", Direction.ASC);

		assertThat(this.types.types(null, page, this.reader).items()).containsExactly(inactive, tow);
		assertThat(this.types.types(true, page, this.reader).items()).containsExactly(tow);
		assertThat(this.types.type("tow", this.reader)).isEqualTo(tow);
	}

	@Test
	void aNewTypeIsActiveAndATakenCodeConflicts() {
		ServiceType created = this.types.createType(new ServiceType("tow", "Tow", false, null, false, null),
				this.writer);

		assertThat(created.active()).isTrue();
		assertFailure(() -> create("TOW", "Other"), DomainConflictException.class, "SERVICE_TYPE_CONFLICT");
		assertThat(events()).hasSize(1);
	}

	@Test
	void anUpdateKeepsTheCodeAndTheActiveState() {
		create("TOW", "Tow");
		this.types.deactivateType("TOW", null, this.writer);

		ServiceType updated = this.types.updateType(new ServiceType("tow", "Fuel tow", true, "US_GALLON", true, null),
				this.writer);

		assertThat(updated).extracting(ServiceType::code, ServiceType::name, ServiceType::fuelService,
				ServiceType::defaultUnit, ServiceType::active)
				.containsExactly("TOW", "Fuel tow", true, "US_GALLON", false);
		assertThat(this.types.type("TOW", this.reader)).isEqualTo(updated);
	}

	@Test
	void theFuelFlagOfATypeWithRequestsCannotChange() {
		create("TOW", "Tow");
		insertRequest("TOW");

		assertFailure(() -> this.types.updateType(new ServiceType("TOW", "Tow", true, null, true, null), this.writer),
				DomainConflictException.class, "SERVICE_TYPE_IN_USE");
		assertThat(this.types.type("TOW", this.reader).fuelService()).isFalse();
		assertThat(events()).hasSize(1);
		assertThat(
				this.types.updateType(new ServiceType("TOW", "Renamed", false, null, true, null), this.writer).name())
				.isEqualTo("Renamed");
	}

	@Test
	void anUnknownCodeIsNotFound() {
		List<ThrowingCallable> calls = List.of(() -> this.types.type("NONE", this.reader),
				() -> this.types.updateType(new ServiceType("NONE", "None", false, null, true, null), this.writer),
				() -> this.types.deactivateType("NONE", null, this.writer),
				() -> this.types.activateType("NONE", this.writer));

		calls.forEach(call -> assertFailure(call, DomainNotFoundException.class, "SERVICE_TYPE_NOT_FOUND"));
		assertThat(events()).isEmpty();
	}

	@Test
	void everyAcceptedWriteIsAuditedOnceWithItsOldAndNewValues() {
		create("TOW", "Tow");
		this.types.updateType(new ServiceType("TOW", "Pushback", false, "HOUR", true, null), this.writer);
		this.types.deactivateType("TOW", " No tug ", this.writer);
		this.types.activateType("TOW", this.writer);
		this.types.deactivateType("TOW", "  ", this.writer);

		assertThat(events()).extracting("action", "outcome", "target_id", "changed", "reason").containsExactly(
				tuple("SERVICE_TYPE_CREATE", "success", "TOW", "code,name,fuelService,active", null),
				tuple("SERVICE_TYPE_UPDATE", "success", "TOW", "name,defaultUnit", null),
				tuple("SERVICE_TYPE_DEACTIVATE", "success", "TOW", "active", "No tug"),
				tuple("SERVICE_TYPE_ACTIVATE", "success", "TOW", "active", null),
				tuple("SERVICE_TYPE_DEACTIVATE", "success", "TOW", "active", null));
		Map<String, Object> update = events().get(1);
		assertThat((String) update.get("before_text")).contains("\"Tow\"");
		assertThat((String) update.get("after_text")).contains("\"Pushback\"", "\"HOUR\"");
	}

	// An equal type has the same time of its last update, so nothing was saved.
	@Test
	void aWriteThatChangesNothingAnswersWithTheTypeAndIsNotAudited() {
		ServiceType active = create("TOW", "Tow");

		assertThat(this.types.activateType("tow", this.writer)).isEqualTo(active);
		assertThat(this.types.updateType(new ServiceType("tow", " Tow ", false, null, false, null), this.writer))
				.isEqualTo(active);
		assertThat(this.types.type("TOW", this.reader)).isEqualTo(active);
		assertThat(events()).extracting("action").containsExactly("SERVICE_TYPE_CREATE");

		ServiceType inactive = this.types.deactivateType("TOW", "No tug", this.writer);

		assertThat(inactive.active()).isFalse();
		assertThat(this.types.deactivateType("TOW", "Still no tug", this.writer)).isEqualTo(inactive);
		assertThat(this.types.type("TOW", this.reader)).isEqualTo(inactive);
		assertThat(events()).extracting("action", "reason").containsExactly(tuple("SERVICE_TYPE_CREATE", null),
				tuple("SERVICE_TYPE_DEACTIVATE", "No tug"));
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<ServiceTypeService, ActorContext> write,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.SERVICES_WRITE)));

		assertThatThrownBy(() -> write.accept(this.types, outsider)).isInstanceOf(DomainAuthorizationException.class);

		assertThat(events()).singleElement().satisfies(event -> assertThat(event).containsEntry("action", action)
				.containsEntry("outcome", "denied").containsEntry("target_type", "SERVICE_TYPE"));
	}

	@Test
	void aReadWithoutTheReadCapabilityIsRefused() {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.SERVICES_READ)));
		RepositoryPageRequest page = new RepositoryPageRequest(0, 10, "code", Direction.ASC);

		assertThatThrownBy(() -> this.types.types(null, page, outsider))
				.isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> this.types.type("TOW", outsider)).isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		ServiceType type = new ServiceType("TOW", "Tow", false, null, true, null);
		return Stream.of(write("SERVICE_TYPE_CREATE", (service, actor) -> service.createType(type, actor)),
				write("SERVICE_TYPE_UPDATE", (service, actor) -> service.updateType(type, actor)),
				write("SERVICE_TYPE_DEACTIVATE", (service, actor) -> service.deactivateType("TOW", null, actor)),
				write("SERVICE_TYPE_ACTIVATE", (service, actor) -> service.activateType("TOW", actor)));
	}

	private static Arguments write(String action, BiConsumer<ServiceTypeService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private static <T extends DomainException> void assertFailure(ThrowingCallable operation, Class<T> type,
			String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(type,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private ServiceType create(String code, String name) {
		return this.types.createType(new ServiceType(code, name, false, null, true, null), this.writer);
	}

	private void insertRequest(String typeCode) {
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Type Manufacturer')").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Type Manufacturer', 'Type Model', 'JET')
				""").update();
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES ('N900TX', 'Type Manufacturer', 'Type Model', 'GENERAL_AVIATION', 'JET_A')
				""").update();
		long visit = this.jdbc.sql("INSERT INTO aircraft_visits (tail_number) VALUES ('N900TX') RETURNING visit_id")
				.query(Long.class).single();
		this.jdbc.sql("INSERT INTO service_requests (aircraft_visit_id, service_type_code) VALUES (:visit, :type)")
				.param("visit", visit).param("type", typeCode).update();
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed, reason,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}

}
