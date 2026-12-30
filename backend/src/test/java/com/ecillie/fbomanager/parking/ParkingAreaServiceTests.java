package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingAreaService.AreaNode;
import com.ecillie.fbomanager.parking.ParkingAreaService.AreaUpdate;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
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
class ParkingAreaServiceTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_parking_test")
			.withPassword("parking-test-password");

	@Autowired
	private ParkingAreaService areas;

	@Autowired
	private JdbcClient jdbc;

	// Audit events cannot be deleted, so each test finds its own by subject.
	private final String subject = "subject-" + UUID.randomUUID();

	private final ActorContext writer = new ActorContext(this.subject,
			Set.of(Capability.PARKING_READ, Capability.PARKING_WRITE));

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
	void removeParking() {
		this.jdbc.sql("TRUNCATE parking_areas, aircraft CASCADE").update();
		this.jdbc.sql("INSERT INTO aircraft_manufacturers (name) VALUES ('Cessna') ON CONFLICT DO NOTHING").update();
		this.jdbc.sql("""
				INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code)
				VALUES ('Cessna', '172', 'PISTON') ON CONFLICT DO NOTHING
				""").update();
	}

	@Test
	void areasAreReadAsNestedRootsAndAsOneAreaWithItsDescendants() {
		create("B", null);
		create("A", null);
		create("A-CHILD", "a");
		create("A-LEAF", "A-CHILD");
		this.areas.deactivateArea("A-CHILD", null, this.writer);

		List<AreaNode> roots = this.areas.areas(this.writer);

		assertThat(roots).extracting(node -> node.area().areaCode()).containsExactly("A", "B");
		AreaNode child = this.areas.area("a-child", this.writer);
		assertThat(roots.getFirst().children()).containsExactly(child);
		assertThat(child.open()).isFalse();
		assertThat(child.children())
				.extracting(node -> node.area().areaCode(), node -> node.area().active(), AreaNode::open)
				.containsExactly(tuple("A-LEAF", true, false));
	}

	@Test
	void anUnknownAreaOrParentIsNotFound() {
		create("A", null);

		List<ThrowingCallable> calls = List.of(() -> this.areas.area("NONE", this.writer), () -> create("B", "NONE"),
				() -> this.areas.updateArea(update("NONE", null, "None"), this.writer),
				() -> this.areas.updateArea(update("A", "NONE", "A"), this.writer),
				() -> this.areas.deactivateArea("NONE", null, this.writer),
				() -> this.areas.activateArea("NONE", this.writer));

		calls.forEach(call -> assertFailure(call, DomainNotFoundException.class, "PARKING_AREA_NOT_FOUND"));
		assertThat(events()).hasSize(1);
	}

	@Test
	void aParentThatIsTheAreaOrLiesBeneathItIsRefused() {
		create("A", null);
		create("B", "A");
		create("C", "B");

		for (String parent : List.of("A", "B", "C")) {
			assertFailure(() -> this.areas.updateArea(update("A", parent, "A"), this.writer),
					DomainValidationException.class, "PARKING_AREA_CYCLE");
		}
		assertFailure(() -> create("D", "D"), DomainValidationException.class, "PARKING_AREA_CYCLE");
		assertThat(events()).hasSize(3);
	}

	@Test
	void aDuplicateCodeOrSiblingNameIsAConflict() {
		create("A", null);
		create("B", null);

		assertFailure(() -> this.areas.createArea(area("a", null, "Other"), this.writer), DomainConflictException.class,
				"PARKING_CONFLICT");
		assertFailure(() -> this.areas.createArea(area("C", null, "a"), this.writer), DomainConflictException.class,
				"PARKING_CONFLICT");
		assertFailure(() -> this.areas.updateArea(update("B", null, "A"), this.writer), DomainConflictException.class,
				"PARKING_CONFLICT");
		assertThat(events()).hasSize(2);
	}

	@Test
	void anAreaWithAnOccupiedSpotBeneathCannotBeClosed() {
		create("A", null);
		create("A-CHILD", "A");
		create("SHUT", null);
		this.areas.deactivateArea("SHUT", null, this.writer);
		parked("N2", "S2", "A-CHILD");
		parked("N1", "S1", "A");
		spot("S3", "A");

		List<ThrowingCallable> closing = List.of(() -> this.areas.deactivateArea("A", null, this.writer),
				() -> this.areas.updateArea(update("A", "SHUT", "A"), this.writer));

		closing.forEach(
				call -> assertThatThrownBy(call).isInstanceOfSatisfying(DomainConflictException.class, failure -> {
					assertThat(failure.code()).isEqualTo("PARKING_SPOT_OCCUPIED");
					assertThat(failure.details()).containsEntry("parkingSpotCodes", "S1,S2");
				}));
		assertThat(this.areas.area("A", this.writer)).extracting(AreaNode::open, node -> node.area().parentAreaCode())
				.containsExactly(true, null);
		assertThat(events()).hasSize(4);
	}

	@Test
	void anEmptyAreaIsClosedAlsoByMovingItUnderAClosedOne() {
		create("A", null);
		create("SHUT", null);
		this.areas.deactivateArea("SHUT", null, this.writer);
		spot("S1", "A");

		AreaNode moved = this.areas.updateArea(update("A", "SHUT", "A"), this.writer);

		assertThat(moved.open()).isFalse();
		assertThat(moved.area().active()).isTrue();
		assertThat(create("NEW", "SHUT").open()).isFalse();
		assertThat(this.areas.updateArea(update("A", null, "A"), this.writer).open()).isTrue();
		assertThat(this.areas.deactivateArea("A", null, this.writer).area().active()).isFalse();
		assertThat(this.areas.updateArea(update("A", null, "A"), this.writer).area().active()).isFalse();
		assertThat(this.areas.activateArea("A", this.writer).open()).isTrue();
	}

	@Test
	void anUpdateNormalizesItsCodesAndNameAndKeepsTheActiveState() {
		create("A", null);
		create("B", null);
		this.areas.deactivateArea("B", null, this.writer);

		AreaNode updated = this.areas.updateArea(new AreaUpdate(" b ", " a ", " Renamed ", "Remark"), this.writer);

		assertThat(updated.area()).extracting(ParkingArea::areaCode, ParkingArea::parentAreaCode, ParkingArea::name,
				ParkingArea::notes, ParkingArea::active).containsExactly("B", "A", "Renamed", "Remark", false);
	}

	@Test
	void everyAcceptedWriteIsAuditedOnceWithoutStoringNotes() {
		this.areas.createArea(new ParkingArea("A", null, "A", "Private remark", false, null), this.writer);
		this.areas.updateArea(new AreaUpdate("A", null, "Renamed", "Other remark"), this.writer);
		this.areas.deactivateArea("A", " Resurfacing ", this.writer);
		this.areas.activateArea("A", this.writer);
		this.areas.deactivateArea("A", null, this.writer);

		assertThat(events()).extracting("action", "outcome", "target_id", "changed", "reason").containsExactly(
				tuple("PARKING_AREA_CREATE", "success", "A", "areaCode,name,notes,active", null),
				tuple("PARKING_AREA_UPDATE", "success", "A", "name,notes", null),
				tuple("PARKING_AREA_DEACTIVATE", "success", "A", "active", "Resurfacing"),
				tuple("PARKING_AREA_ACTIVATE", "success", "A", "active", null),
				tuple("PARKING_AREA_DEACTIVATE", "success", "A", "active", null));
		assertThat(events()).allSatisfy(event -> assertThat(event.get("before_text") + " " + event.get("after_text"))
				.doesNotContain("remark", "notes"));
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefusedAndRecorded(BiConsumer<ParkingAreaService, ActorContext> write,
			String action) {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_WRITE)));

		assertThatThrownBy(() -> write.accept(this.areas, outsider)).isInstanceOf(DomainAuthorizationException.class);

		assertThat(this.areas.areas(this.writer)).isEmpty();
		assertThat(events()).singleElement().satisfies(event -> assertThat(event).containsEntry("action", action)
				.containsEntry("outcome", "denied").containsEntry("target_type", "PARKING_AREA"));
	}

	@Test
	void aReadWithoutTheReadCapabilityIsRefused() {
		ActorContext outsider = new ActorContext(this.subject,
				EnumSet.complementOf(EnumSet.of(Capability.PARKING_READ)));

		assertThatThrownBy(() -> this.areas.areas(outsider)).isInstanceOf(DomainAuthorizationException.class);
		assertThatThrownBy(() -> this.areas.area("A", outsider)).isInstanceOf(DomainAuthorizationException.class);
	}

	private static Stream<Arguments> writes() {
		return Stream.of(
				write("PARKING_AREA_CREATE", (service, actor) -> service.createArea(area("A", null, "A"), actor)),
				write("PARKING_AREA_UPDATE", (service, actor) -> service.updateArea(update("A", null, "A"), actor)),
				write("PARKING_AREA_DEACTIVATE", (service, actor) -> service.deactivateArea("A", null, actor)),
				write("PARKING_AREA_ACTIVATE", (service, actor) -> service.activateArea("A", actor)));
	}

	private static Arguments write(String action, BiConsumer<ParkingAreaService, ActorContext> call) {
		return Arguments.of(call, action);
	}

	private static <T extends DomainException> void assertFailure(ThrowingCallable operation, Class<T> type,
			String code) {
		assertThatThrownBy(operation).isInstanceOfSatisfying(type,
				failure -> assertThat(failure.code()).isEqualTo(code));
	}

	private AreaNode create(String code, String parent) {
		return this.areas.createArea(area(code, parent, code), this.writer);
	}

	private static ParkingArea area(String code, String parent, String name) {
		return new ParkingArea(code, parent, name, null, true, null);
	}

	private static AreaUpdate update(String code, String parent, String name) {
		return new AreaUpdate(code, parent, name, null);
	}

	private void spot(String spotCode, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", spotCode).param("area", areaCode).update();
	}

	private void parked(String tail, String spotCode, String areaCode) {
		spot(spotCode, areaCode);
		this.jdbc.sql("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code)
				VALUES (:tail, 'Cessna', '172', 'GENERAL_AVIATION', 'AVGAS_100LL')
				""").param("tail", tail).update();
		this.jdbc.sql("""
				INSERT INTO aircraft_visits (tail_number, parking_spot_code, status, actual_arrival_at)
				VALUES (:tail, :spot, 'ON_RAMP', CURRENT_TIMESTAMP)
				""").param("tail", tail).param("spot", spotCode).update();
	}

	private List<Map<String, Object>> events() {
		return this.jdbc.sql("""
				SELECT action, outcome, target_type, target_id, array_to_string(changed_fields, ',') AS changed, reason,
				    before_values::text AS before_text, after_values::text AS after_text
				FROM audit_events WHERE actor_subject = :subject ORDER BY occurred_at
				""").param("subject", this.subject).query().listOfRows();
	}

}
