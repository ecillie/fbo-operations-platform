package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository.AreaState;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ParkingAreaRepositoryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_migration_test")
			.withPassword("migration-test-password");

	@Autowired
	private ParkingAreaRepository areas;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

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
	void removeAreas() {
		this.jdbc.sql("TRUNCATE parking_areas CASCADE").update();
	}

	@Test
	void insertingATakenCodeConflictsAndKeepsTheStoredArea() {
		ParkingArea stored = this.areas.insertArea(area("RAMP", null, "Main ramp", true));

		assertThatThrownBy(() -> this.areas.insertArea(area("RAMP", null, "Other ramp", false))).isInstanceOfSatisfying(
				PersistenceFailure.class,
				failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.UNIQUE_CONFLICT));

		assertThat(this.areas.findAreas()).containsExactly(new AreaState(stored, true));
	}

	@Test
	void updatingAnAreaReplacesItsParentNameNotesAndActiveFlag() {
		this.areas.insertArea(area("NORTH", null, "North", true));
		this.areas.insertArea(area("RAMP", null, "Ramp", true));

		ParkingArea updated = this.areas
				.updateArea(new ParkingArea("RAMP", "NORTH", "North ramp", "Repainted", false, null));

		assertThat(updated)
				.extracting(ParkingArea::parentAreaCode, ParkingArea::name, ParkingArea::notes, ParkingArea::active)
				.containsExactly("NORTH", "North ramp", "Repainted", false);
		assertThat(this.areas.findAreaWithDescendants("RAMP")).containsExactly(new AreaState(updated, false));
	}

	@Test
	void updatingAnUnknownAreaFailsAndStoresNothing() {
		assertThatThrownBy(() -> this.areas.updateArea(area("MISSING", null, "Missing", true))).isInstanceOfSatisfying(
				PersistenceFailure.class,
				failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.UNEXPECTED));

		assertThat(this.areas.findAreas()).isEmpty();
	}

	@Test
	void anAreaIsOpenOnlyWhenItAndEveryAreaAboveItAreActive() {
		insertTree();

		assertThat(this.areas.isOpen("A")).isTrue();
		assertThat(this.areas.isOpen("a-open")).isTrue();
		assertThat(this.areas.isOpen("A-CLOSED")).isFalse();
		assertThat(this.areas.isOpen("A-CHILD")).isFalse();
		assertThat(this.areas.isOpen("A-LEAF")).isFalse();
		assertThat(this.areas.isOpen("MISSING")).isFalse();
	}

	@Test
	void readsGiveParentsBeforeChildrenWithInheritedOpenness() {
		insertTree();

		assertThat(this.areas.findAreas())
				.extracting(state -> state.area().areaCode(), state -> state.area().active(), AreaState::open)
				.containsExactly(tuple("A", true, true), tuple("A-CLOSED", false, false), tuple("A-CHILD", true, false),
						tuple("A-LEAF", true, false), tuple("A-OPEN", true, true), tuple("B", true, true));
		assertThat(this.areas.findAreaWithDescendants("a-child"))
				.extracting(state -> state.area().areaCode(), AreaState::open)
				.containsExactly(tuple("A-CHILD", false), tuple("A-LEAF", false));
		assertThat(this.areas.findAreaWithDescendants("MISSING")).isEmpty();
	}

	@Test
	void locksNeedTheCallersTransaction() {
		assertThatThrownBy(() -> this.areas.lockAreas()).isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> this.areas.lockSpotsBeneath("A")).isInstanceOf(IllegalTransactionStateException.class);
	}

	@Test
	void locksAllAreasInCodeOrderUntilTheTransactionEnds() {
		insertTree();

		new TransactionTemplate(this.transactionManager).executeWithoutResult(status -> {
			assertThat(this.areas.lockAreas()).extracting(ParkingArea::areaCode).containsExactly("A", "A-CHILD",
					"A-CLOSED", "A-LEAF", "A-OPEN", "B");
			assertThat(unlocked("SELECT area_code FROM parking_areas")).isEmpty();
		});

		assertThat(unlocked("SELECT area_code FROM parking_areas")).hasSize(6);
	}

	@Test
	void locksTheSpotsAtEveryDepthBeneathAnAreaInCodeOrder() {
		insertTree();
		insertSpot("S4", "A-CLOSED");
		insertSpot("S2", "A-LEAF");
		insertSpot("S3", "A-CHILD");
		insertSpot("S1", "A");
		insertSpot("S5", "B");

		new TransactionTemplate(this.transactionManager).executeWithoutResult(status -> {
			assertThat(this.areas.lockSpotsBeneath("A-CLOSED")).containsExactly("S2", "S3", "S4");
			assertThat(unlocked("SELECT spot_code FROM parking_spots")).containsExactlyInAnyOrder("S1", "S5");
		});
	}

	private void insertTree() {
		this.areas.insertArea(area("B", null, "B", true));
		this.areas.insertArea(area("A", null, "A", true));
		this.areas.insertArea(area("A-OPEN", "A", "Open", true));
		this.areas.insertArea(area("A-CLOSED", "A", "Closed", false));
		this.areas.insertArea(area("A-CHILD", "A-CLOSED", "Child", true));
		this.areas.insertArea(area("A-LEAF", "A-CHILD", "Leaf", true));
	}

	private void insertSpot(String spotCode, String areaCode) {
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", spotCode).param("area", areaCode).update();
	}

	/** The rows another session can lock right now. */
	private static List<String> unlocked(String select) {
		try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword());
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery(select + " FOR UPDATE SKIP LOCKED")) {
			List<String> codes = new ArrayList<>();
			while (rows.next()) {
				codes.add(rows.getString(1));
			}
			return codes;
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}

	private static ParkingArea area(String code, String parent, String name, boolean active) {
		return new ParkingArea(code, parent, name, null, active, null);
	}

}
