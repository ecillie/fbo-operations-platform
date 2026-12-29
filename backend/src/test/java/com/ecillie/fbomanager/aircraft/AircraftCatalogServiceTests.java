package com.ecillie.fbomanager.aircraft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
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
class AircraftCatalogServiceTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_catalog_test")
			.withPassword("catalog-test-password");

	@Autowired
	private AircraftService aircraft;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.AIRCRAFT_READ, Capability.AIRCRAFT_WRITE));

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
	void emptyCatalogs() {
		this.jdbc.sql("DELETE FROM aircraft_models").update();
		this.jdbc.sql("DELETE FROM aircraft_manufacturers").update();
		this.jdbc.sql("DELETE FROM aircraft_categories").update();
		this.jdbc.sql("DELETE FROM aircraft_operation_types").update();
	}

	@Test
	void creatingAnExistingCategoryCodeIsAConflictAndKeepsTheStoredCategory() {
		this.aircraft.createCategory(category("JET", "Jet", "Original"), this.writer);

		assertConflict(() -> this.aircraft.createCategory(category("jet", "Other", null), this.writer));

		assertThat(this.aircraft.category("JET", this.writer)).extracting("name", "description").containsExactly("Jet",
				"Original");
		assertThat(events()).hasSize(1);
	}

	@Test
	void creatingAnExistingOperationTypeCodeIsAConflictAndKeepsTheStoredType() {
		this.aircraft.createOperationType(operationType("PART91", "Private", true), this.writer);

		assertConflict(() -> this.aircraft.createOperationType(operationType("part91", "Other", false), this.writer));

		assertThat(this.aircraft.operationType("PART91", this.writer)).extracting("name", "active")
				.containsExactly("Private", true);
		assertThat(events()).hasSize(1);
	}

	@Test
	void categoryCreateAndUpdateAreAudited() {
		this.aircraft.createCategory(category("JET", "Jet", null), this.writer);

		AircraftCategory updated = this.aircraft.updateCategory(category("jet", "Business Jet", "Fast"), this.writer);

		assertThat(updated).extracting("code", "name", "description").containsExactly("JET", "Business Jet", "Fast");
		assertThat(events()).extracting("action", "outcome", "target_type", "target_id", "changed").containsExactly(
				tuple("AIRCRAFT_CATEGORY_CREATE", "success", "AIRCRAFT_CATEGORY", "JET", "code,name"),
				tuple("AIRCRAFT_CATEGORY_UPDATE", "success", "AIRCRAFT_CATEGORY", "JET", "name,description"));
		assertThat(events().get(1)).containsEntry("before_text", "{\"name\": \"Jet\", \"description\": null}")
				.containsEntry("after_text", "{\"name\": \"Business Jet\", \"description\": \"Fast\"}");
	}

	@Test
	void operationTypesAreDeactivatedAndActivatedAndEveryWriteIsAudited() {
		this.aircraft.createOperationType(operationType("PART91", "Private", true), this.writer);

		assertThat(this.aircraft.deactivateOperationType("part91", this.writer).active()).isFalse();
		// An update replaces the details and leaves the active state alone.
		assertThat(this.aircraft.updateOperationType(operationType("PART91", "General", true), this.writer))
				.extracting("name", "active").containsExactly("General", false);
		assertThat(this.aircraft.activateOperationType("PART91", this.writer).active()).isTrue();

		assertThat(events()).extracting(event -> event.get("action"), event -> event.get("changed")).containsExactly(
				tuple("OPERATION_TYPE_CREATE", "code,name,active"), tuple("OPERATION_TYPE_DEACTIVATE", "active"),
				tuple("OPERATION_TYPE_UPDATE", "name"), tuple("OPERATION_TYPE_ACTIVATE", "active"));
		assertThat(events()).allSatisfy(event -> assertThat(event).containsEntry("outcome", "success")
				.containsEntry("target_type", "OPERATION_TYPE").containsEntry("target_id", "PART91"));
	}

	@Test
	void categoriesAreListedInSortedPages() {
		this.aircraft.createCategory(category("A", "Charlie", null), this.writer);
		this.aircraft.createCategory(category("B", "Alpha", null), this.writer);
		this.aircraft.createCategory(category("C", "Bravo", null), this.writer);

		RepositoryPage<AircraftCategory> page = this.aircraft.categories(page(1, 2, "name"), this.writer);

		assertThat(page.items()).extracting(AircraftCategory::code).containsExactly("C", "A");
		assertThat(page.total()).isEqualTo(3);
		assertThatThrownBy(() -> this.aircraft.categories(page(0, 10, "description"), this.writer))
				.hasMessageContaining("unsupported sort");
	}

	@Test
	void operationTypesAreFilteredByActiveAndUnfilteredReturnsAll() {
		this.aircraft.createOperationType(operationType("A", "Alpha", true), this.writer);
		this.aircraft.createOperationType(operationType("B", "Bravo", false), this.writer);

		assertThat(codes(true)).containsExactly("A");
		assertThat(codes(false)).containsExactly("B");
		assertThat(codes(null)).containsExactly("A", "B");
	}

	@Test
	void unknownCodesAreNotFoundAndNothingIsWritten() {
		assertNotFound(() -> this.aircraft.category("NONE", this.writer), "AIRCRAFT_CATEGORY_NOT_FOUND");
		assertNotFound(() -> this.aircraft.updateCategory(category("NONE", "None", null), this.writer),
				"AIRCRAFT_CATEGORY_NOT_FOUND");
		assertNotFound(() -> this.aircraft.operationType("NONE", this.writer), "OPERATION_TYPE_NOT_FOUND");
		assertNotFound(() -> this.aircraft.updateOperationType(operationType("NONE", "None", true), this.writer),
				"OPERATION_TYPE_NOT_FOUND");
		assertNotFound(() -> this.aircraft.deactivateOperationType("NONE", this.writer), "OPERATION_TYPE_NOT_FOUND");
		assertNotFound(() -> this.aircraft.activateOperationType("NONE", this.writer), "OPERATION_TYPE_NOT_FOUND");

		assertThat(this.aircraft.categories(page(0, 10, "code"), this.writer).total()).isZero();
		assertThat(codes(null)).isEmpty();
		assertThat(events()).isEmpty();
	}

	@Test
	void manufacturersAreCreatedReadListedAndAudited() {
		this.aircraft.createManufacturer(manufacturer("Cessna"), this.writer);
		this.aircraft.createManufacturer(manufacturer("Beechcraft"), this.writer);

		assertConflict(() -> this.aircraft.createManufacturer(manufacturer("CESSNA"), this.writer));

		assertThat(this.aircraft.manufacturer(" Cessna ", this.writer).name()).isEqualTo("Cessna");
		assertThat(this.aircraft.manufacturers(page(0, 10, "name"), this.writer).items())
				.extracting(AircraftManufacturer::name).containsExactly("Beechcraft", "Cessna");
		assertThat(events()).extracting("action", "target_type", "target_id", "changed").containsExactly(
				tuple("MANUFACTURER_CREATE", "AIRCRAFT_MANUFACTURER", "Cessna", "name"),
				tuple("MANUFACTURER_CREATE", "AIRCRAFT_MANUFACTURER", "Beechcraft", "name"));
	}

	@Test
	void modelsAreUpdatedDeactivatedAndActivatedAndEveryWriteIsAudited() {
		seedManufacturerAndCategories();
		AircraftModelKey key = new AircraftModelKey("Cessna", "172");

		assertThat(this.aircraft.createModel(model("172", "PISTON", " c172 ", true), this.writer).icaoTypeCode())
				.isEqualTo("C172");
		assertThat(this.aircraft.deactivateModel(key, this.writer).active()).isFalse();
		// An update replaces the details and leaves the active state and names alone.
		assertThat(this.aircraft.updateModel(model("172", "jet", null, true), this.writer))
				.extracting("key", "aircraftCategoryCode", "icaoTypeCode", "active")
				.containsExactly(key, "JET", null, false);
		assertThat(this.aircraft.activateModel(key, this.writer).active()).isTrue();

		assertThat(this.aircraft.model(key, this.writer)).extracting("aircraftCategoryCode", "active")
				.containsExactly("JET", true);
		assertThat(events()).filteredOn(event -> "AIRCRAFT_MODEL".equals(event.get("target_type")))
				.extracting("action", "outcome", "target_id", "changed").containsExactly(
						tuple("AIRCRAFT_MODEL_CREATE", "success", "Cessna/172",
								"manufacturerName,modelName,aircraftCategoryCode,icaoTypeCode,active"),
						tuple("AIRCRAFT_MODEL_DEACTIVATE", "success", "Cessna/172", "active"),
						tuple("AIRCRAFT_MODEL_UPDATE", "success", "Cessna/172", "aircraftCategoryCode,icaoTypeCode"),
						tuple("AIRCRAFT_MODEL_ACTIVATE", "success", "Cessna/172", "active"));
	}

	@Test
	void modelsAreListedInPagesFilteredByActive() {
		seedManufacturerAndCategories();
		this.aircraft.createModel(model("182", "PISTON", null, true), this.writer);
		this.aircraft.createModel(model("152", "PISTON", null, false), this.writer);

		assertThat(modelNames(null)).containsExactly("152", "182");
		assertThat(modelNames(true)).containsExactly("182");
		assertThat(modelNames(false)).containsExactly("152");
		RepositoryPage<AircraftModel> second = this.aircraft.models(new AircraftModelFilter(null),
				page(1, 1, "modelName"), this.writer);
		assertThat(second.items()).extracting(model -> model.key().modelName()).containsExactly("182");
		assertThat(second.total()).isEqualTo(2);
	}

	@Test
	void aDuplicateModelIsAConflictThatChangesNothing() {
		seedManufacturerAndCategories();
		this.aircraft.createModel(model("172", "PISTON", "C172", true), this.writer);
		int written = events().size();

		assertConflict(() -> this.aircraft.createModel(model("172", "JET", null, false), this.writer));

		assertThat(this.aircraft.model(new AircraftModelKey("Cessna", "172"), this.writer))
				.extracting("aircraftCategoryCode", "icaoTypeCode", "active").containsExactly("PISTON", "C172", true);
		assertThat(events()).hasSize(written);
	}

	@Test
	void aMissingManufacturerCategoryOrModelIsNotFoundAndNothingIsWritten() {
		seedManufacturerAndCategories();
		this.aircraft.createModel(model("172", "PISTON", null, true), this.writer);
		int written = events().size();
		AircraftModelKey unknown = new AircraftModelKey("Cessna", "999");

		assertNotFound(() -> this.aircraft.manufacturer("Nobody", this.writer), "AIRCRAFT_MANUFACTURER_NOT_FOUND");
		assertNotFound(() -> this.aircraft.createModel(
				new AircraftModel(new AircraftModelKey("Nobody", "1"), "PISTON", null, true, null), this.writer),
				"AIRCRAFT_MANUFACTURER_NOT_FOUND");
		assertNotFound(() -> this.aircraft.createModel(model("182", "NONE", null, true), this.writer),
				"AIRCRAFT_CATEGORY_NOT_FOUND");
		assertNotFound(() -> this.aircraft.updateModel(model("172", "NONE", null, true), this.writer),
				"AIRCRAFT_CATEGORY_NOT_FOUND");
		assertNotFound(() -> this.aircraft.updateModel(model("999", "PISTON", null, true), this.writer),
				"AIRCRAFT_MODEL_NOT_FOUND");
		assertNotFound(() -> this.aircraft.model(unknown, this.writer), "AIRCRAFT_MODEL_NOT_FOUND");
		assertNotFound(() -> this.aircraft.deactivateModel(unknown, this.writer), "AIRCRAFT_MODEL_NOT_FOUND");
		assertNotFound(() -> this.aircraft.activateModel(unknown, this.writer), "AIRCRAFT_MODEL_NOT_FOUND");

		assertThat(modelNames(null)).containsExactly("172");
		assertThat(events()).hasSize(written);
	}

	@ParameterizedTest
	@ValueSource(strings = {"A/B", "A;B", "50%", "A\\B"})
	void aNameThatAPathCannotCarryIsRefused(String name) {
		seedManufacturerAndCategories();

		assertInvalid(() -> this.aircraft.createManufacturer(manufacturer(name), this.writer), "AIRCRAFT_NAME_INVALID");
		assertInvalid(() -> this.aircraft.createModel(model(name, "PISTON", null, true), this.writer),
				"AIRCRAFT_NAME_INVALID");

		assertThat(this.aircraft.manufacturers(page(0, 10, "name"), this.writer).total()).isEqualTo(1);
		assertThat(modelNames(null)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {"C", "C1720", "C-72"})
	void aMalformedIcaoTypeCodeIsRefused(String code) {
		seedManufacturerAndCategories();

		assertInvalid(() -> this.aircraft.createModel(model("172", "PISTON", code, true), this.writer),
				"ICAO_TYPE_CODE_INVALID");
		assertThat(modelNames(null)).isEmpty();

		this.aircraft.createModel(model("172", "PISTON", "C172", true), this.writer);
		assertInvalid(() -> this.aircraft.updateModel(model("172", "PISTON", code, true), this.writer),
				"ICAO_TYPE_CODE_INVALID");
		assertThat(this.aircraft.model(new AircraftModelKey("Cessna", "172"), this.writer).icaoTypeCode())
				.isEqualTo("C172");
	}

	@Test
	void theLongestNamesStillRecordAnAuditEvent() {
		String maker = "M".repeat(120);
		seedManufacturerAndCategories();
		this.aircraft.createManufacturer(manufacturer(maker), this.writer);

		this.aircraft.createModel(
				new AircraftModel(new AircraftModelKey(maker, "N".repeat(120)), "PISTON", null, true, null),
				this.writer);

		assertThat(events()).last()
				.satisfies(event -> assertThat((String) event.get("target_id")).hasSize(200).startsWith(maker + "/N"));
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<AircraftService, ActorContext> write,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.AIRCRAFT_WRITE)));

		assertThatThrownBy(() -> write.accept(this.aircraft, outsider))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(codes(null)).isEmpty();
		assertThat(events()).singleElement().satisfies(
				event -> assertThat(event).containsEntry("action", action).containsEntry("outcome", "denied"));
	}

	@ParameterizedTest
	@MethodSource("reads")
	void aReadWithoutTheReadCapabilityIsRefused(BiConsumer<AircraftService, ActorContext> read) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.AIRCRAFT_READ)));

		assertThatThrownBy(() -> read.accept(this.aircraft, outsider)).isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		return Stream.of(
				write("AIRCRAFT_CATEGORY_CREATE",
						(service, actor) -> service.createCategory(category("JET", "Jet", null), actor)),
				write("AIRCRAFT_CATEGORY_UPDATE",
						(service, actor) -> service.updateCategory(category("JET", "Jet", null), actor)),
				write("OPERATION_TYPE_CREATE",
						(service, actor) -> service.createOperationType(operationType("A", "Alpha", true), actor)),
				write("OPERATION_TYPE_UPDATE",
						(service, actor) -> service.updateOperationType(operationType("A", "Alpha", true), actor)),
				write("OPERATION_TYPE_DEACTIVATE", (service, actor) -> service.deactivateOperationType("A", actor)),
				write("OPERATION_TYPE_ACTIVATE", (service, actor) -> service.activateOperationType("A", actor)),
				write("MANUFACTURER_CREATE",
						(service, actor) -> service.createManufacturer(manufacturer("Cessna"), actor)),
				write("AIRCRAFT_MODEL_CREATE",
						(service, actor) -> service.createModel(model("172", "PISTON", null, true), actor)),
				write("AIRCRAFT_MODEL_UPDATE",
						(service, actor) -> service.updateModel(model("172", "PISTON", null, true), actor)),
				write("AIRCRAFT_MODEL_DEACTIVATE",
						(service, actor) -> service.deactivateModel(new AircraftModelKey("Cessna", "172"), actor)),
				write("AIRCRAFT_MODEL_ACTIVATE",
						(service, actor) -> service.activateModel(new AircraftModelKey("Cessna", "172"), actor)));
	}

	private static Arguments write(String action, BiConsumer<AircraftService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private static Stream<BiConsumer<AircraftService, ActorContext>> reads() {
		return Stream.of((service, actor) -> service.category("JET", actor),
				(service, actor) -> service.categories(page(0, 10, "code"), actor),
				(service, actor) -> service.operationType("A", actor),
				(service, actor) -> service.operationTypes(new AircraftOperationTypeFilter(null), page(0, 10, "code"),
						actor),
				(service, actor) -> service.manufacturer("Cessna", actor),
				(service, actor) -> service.manufacturers(page(0, 10, "name"), actor),
				(service, actor) -> service.model(new AircraftModelKey("Cessna", "172"), actor),
				(service, actor) -> service.models(new AircraftModelFilter(null), page(0, 10, "modelName"), actor));
	}

	private void assertConflict(ThrowingCallable create) {
		assertThatThrownBy(create).isInstanceOfSatisfying(DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("AIRCRAFT_CONFLICT"));
	}

	private static void assertNotFound(ThrowingCallable operation, String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(DomainNotFoundException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private List<String> codes(Boolean active) {
		return this.aircraft.operationTypes(new AircraftOperationTypeFilter(active), page(0, 10, "code"), this.writer)
				.items().stream().map(AircraftOperationType::code).toList();
	}

	private static void assertInvalid(ThrowingCallable operation, String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(DomainValidationException.class,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private void seedManufacturerAndCategories() {
		this.aircraft.createManufacturer(manufacturer("Cessna"), this.writer);
		this.aircraft.createCategory(category("PISTON", "Piston", null), this.writer);
		this.aircraft.createCategory(category("JET", "Jet", null), this.writer);
	}

	private List<String> modelNames(Boolean active) {
		return this.aircraft.models(new AircraftModelFilter(active), page(0, 10, "modelName"), this.writer).items()
				.stream().map(model -> model.key().modelName()).toList();
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}

	private static RepositoryPageRequest page(int offset, int limit, String sort) {
		return new RepositoryPageRequest(offset, limit, sort, RepositoryPageRequest.Direction.ASC);
	}

	private static AircraftCategory category(String code, String name, String description) {
		return new AircraftCategory(code, name, description, null);
	}

	private static AircraftManufacturer manufacturer(String name) {
		return new AircraftManufacturer(name, null);
	}

	private static AircraftModel model(String name, String categoryCode, String icaoTypeCode, boolean active) {
		return new AircraftModel(new AircraftModelKey("Cessna", name), categoryCode, icaoTypeCode, active, null);
	}

	private static AircraftOperationType operationType(String code, String name, boolean active) {
		return new AircraftOperationType(code, name, null, active, null);
	}
}
