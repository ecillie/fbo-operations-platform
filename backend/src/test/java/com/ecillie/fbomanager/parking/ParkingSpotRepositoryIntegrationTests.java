package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingSpotModels.PreferenceSource;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotPreference;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository;
import com.ecillie.fbomanager.parking.internal.ParkingPreferenceRepository;
import com.ecillie.fbomanager.parking.internal.ParkingRepository;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import java.util.Set;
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

/** Each test keeps to its own area tree, because the database is shared. */
@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ParkingSpotRepositoryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_migration_test")
			.withPassword("migration-test-password");

	@Autowired
	private ParkingRepository parkingRepository;

	@Autowired
	private ParkingAreaRepository parkingAreaRepository;

	@Autowired
	private ParkingPreferenceRepository parkingPreferenceRepository;

	@Autowired
	private JdbcClient jdbc;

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

	@Test
	void spotsAreAvailableOnlyWhenInServiceEmptyAndUnderActiveAreas() {
		area("AV_ROOT", null, true);
		area("AV_OPEN", "AV_ROOT", true);
		area("AV_CLOSED", "AV_ROOT", false);
		area("AV_UNDER_CLOSED", "AV_CLOSED", true);
		var free = spot("AV_1", "AV_OPEN", OperationalStatus.AVAILABLE);
		spot("AV_2", "AV_OPEN", OperationalStatus.AVAILABLE);
		spot("AV_3", "AV_OPEN", OperationalStatus.OUT_OF_SERVICE);
		spot("AV_4", "AV_UNDER_CLOSED", OperationalStatus.AVAILABLE);
		Set<String> occupied = Set.of("AV_2");

		assertThat(views(new SpotViewFilter("av_root", null, null, null, null), occupied).items()).extracting(
				view -> view.spot().spotCode(), SpotView::occupied, SpotView::available, SpotView::preference)
				.containsExactly(tuple("AV_1", false, true, null), tuple("AV_2", true, false, null),
						tuple("AV_3", false, false, null), tuple("AV_4", false, false, null));
		assertThat(this.parkingRepository.findSpotView("av_1", occupied))
				.contains(new SpotView(free, false, true, null));
		assertThat(this.parkingRepository.findSpotView("AV_2", occupied)).get()
				.extracting(SpotView::occupied, SpotView::available).containsExactly(true, false);
		assertThat(this.parkingRepository.findSpotView("AV_4", Set.of())).get()
				.extracting(SpotView::occupied, SpotView::available).containsExactly(false, false);
		assertThat(this.parkingRepository.findSpotView("AV_MISSING", Set.of())).isEmpty();
	}

	@Test
	void pagesFilterByStatusOccupancyAvailabilityAndAreaWithItsSubAreas() {
		area("FI_ROOT", null, true);
		area("FI_CHILD", "FI_ROOT", true);
		area("FI_GRANDCHILD", "FI_CHILD", true);
		area("FI_OTHER", null, true);
		spot("FI_1", "FI_ROOT", OperationalStatus.AVAILABLE);
		spot("FI_2", "FI_CHILD", OperationalStatus.OUT_OF_SERVICE);
		spot("FI_3", "FI_GRANDCHILD", OperationalStatus.AVAILABLE);
		spot("FI_4", "FI_OTHER", OperationalStatus.AVAILABLE);
		Set<String> occupied = Set.of("FI_3");

		assertCodes(new SpotViewFilter("FI_ROOT", null, null, null, null), occupied, "FI_1", "FI_2", "FI_3");
		assertCodes(new SpotViewFilter("FI_CHILD", null, null, null, null), occupied, "FI_2", "FI_3");
		assertCodes(new SpotViewFilter("FI_ROOT", OperationalStatus.OUT_OF_SERVICE, null, null, null), occupied,
				"FI_2");
		assertCodes(new SpotViewFilter("FI_ROOT", null, true, null, null), occupied, "FI_3");
		assertCodes(new SpotViewFilter("FI_ROOT", null, false, null, null), occupied, "FI_1", "FI_2");
		assertCodes(new SpotViewFilter("FI_ROOT", null, null, true, null), occupied, "FI_1");
		assertCodes(new SpotViewFilter("FI_ROOT", null, null, false, null), occupied, "FI_2", "FI_3");
		assertCodes(new SpotViewFilter("FI_ROOT", null, true, null, null), Set.of());
		assertCodes(new SpotViewFilter("FI_UNKNOWN", null, null, null, null), occupied);

		var second = this.parkingRepository.findSpotViews(new SpotViewFilter("FI_ROOT", null, null, null, null),
				occupied, new RepositoryPageRequest(1, 1, "spotCode", Direction.DESC));
		assertThat(second.total()).isEqualTo(3);
		assertThat(second.items()).extracting(view -> view.spot().spotCode()).containsExactly("FI_2");
	}

	@Test
	void preferredSpotsAreOrderedByTheNearestRank() {
		this.jdbc.sql("INSERT INTO aircraft_categories (code, name) VALUES ('PREF_JET', 'Preference Jet')").update();
		area("PR_ROOT", null, true);
		area("PR_MIDDLE", "PR_ROOT", true);
		area("PR_LEAF", "PR_MIDDLE", true);
		area("PR_PLAIN", null, true);
		spot("PR_A", "PR_ROOT", OperationalStatus.AVAILABLE);
		spot("PR_B", "PR_LEAF", OperationalStatus.AVAILABLE);
		spot("PR_C", "PR_LEAF", OperationalStatus.AVAILABLE);
		spot("PR_D", "PR_PLAIN", OperationalStatus.AVAILABLE);
		spot("PR_E", "PR_PLAIN", OperationalStatus.AVAILABLE);
		areaPreference("PR_ROOT", 1);
		areaPreference("PR_MIDDLE", 3);
		spotPreference("PR_C", 2);
		spotPreference("PR_E", 3);

		var page = this.parkingRepository.findSpotViews(new SpotViewFilter(null, null, null, null, "pref_jet"),
				Set.of(), new RepositoryPageRequest(0, 10, "name", Direction.DESC));

		assertThat(page.total()).isEqualTo(4);
		assertThat(page.items()).extracting(view -> view.spot().spotCode(), SpotView::preference).containsExactly(
				tuple("PR_A", new SpotPreference((short) 1, PreferenceSource.AREA, "PR_ROOT")),
				tuple("PR_C", new SpotPreference((short) 2, PreferenceSource.SPOT, "PR_C")),
				tuple("PR_B", new SpotPreference((short) 3, PreferenceSource.AREA, "PR_MIDDLE")),
				tuple("PR_E", new SpotPreference((short) 3, PreferenceSource.SPOT, "PR_E")));
	}

	@Test
	void insertingAnExistingCodeConflictsAndLeavesTheStoredSpot() {
		area("IN_AREA", null, true);
		area("IN_NEXT", null, true);
		var stored = this.parkingRepository.insertSpot(
				new ParkingModels.ParkingSpot("in_1", "IN_AREA", "First", OperationalStatus.AVAILABLE, "kept", null));

		assertThatThrownBy(() -> this.parkingRepository.insertSpot(new ParkingModels.ParkingSpot("IN_1", "IN_NEXT",
				"Second", OperationalStatus.OUT_OF_SERVICE, null, null)))
				.isInstanceOfSatisfying(PersistenceFailure.class,
						failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.UNIQUE_CONFLICT));
		assertThat(this.parkingRepository.findSpot("IN_1")).contains(stored);

		var updated = this.parkingRepository.updateSpot(new ParkingModels.ParkingSpot("IN_1", "IN_NEXT", "Second",
				OperationalStatus.OUT_OF_SERVICE, null, null));
		assertThat(updated)
				.extracting(ParkingModels.ParkingSpot::parkingAreaCode, ParkingModels.ParkingSpot::name,
						ParkingModels.ParkingSpot::status, ParkingModels.ParkingSpot::notes)
				.containsExactly("IN_NEXT", "Second", OperationalStatus.OUT_OF_SERVICE, null);
		assertThat(this.parkingRepository.findSpot("IN_1")).contains(updated);
	}

	@Test
	void updatingAnUnknownSpotFailsAndStoresNothing() {
		area("UP_AREA", null, true);

		assertThatThrownBy(() -> this.parkingRepository.updateSpot(new ParkingModels.ParkingSpot("UP_MISSING",
				"UP_AREA", "Missing", OperationalStatus.AVAILABLE, null, null)))
				.isInstanceOfSatisfying(PersistenceFailure.class,
						failure -> assertThat(failure.kind()).isEqualTo(PersistenceFailure.Kind.UNEXPECTED));

		assertThat(this.parkingRepository.findSpot("UP_MISSING")).isEmpty();
	}

	private void area(String code, String parent, boolean active) {
		this.parkingAreaRepository.insertArea(new ParkingModels.ParkingArea(code, parent, code, null, active, null));
	}

	private ParkingModels.ParkingSpot spot(String code, String area, OperationalStatus status) {
		return this.parkingRepository.insertSpot(new ParkingModels.ParkingSpot(code, area, code, status, null, null));
	}

	private void areaPreference(String area, int rank) {
		this.parkingPreferenceRepository
				.saveAreaPreference(new ParkingModels.ParkingAreaPreference(area, "pref_jet", (short) rank, null));
	}

	private void spotPreference(String spot, int rank) {
		this.parkingPreferenceRepository
				.saveSpotPreference(new ParkingModels.ParkingSpotPreference(spot, "pref_jet", (short) rank, null));
	}

	private RepositoryPage<SpotView> views(SpotViewFilter filter, Set<String> occupied) {
		return this.parkingRepository.findSpotViews(filter, occupied,
				new RepositoryPageRequest(0, 25, "spotCode", Direction.ASC));
	}

	private void assertCodes(SpotViewFilter filter, Set<String> occupied, String... codes) {
		var page = views(filter, occupied);
		assertThat(page.items()).extracting(view -> view.spot().spotCode()).containsExactly(codes);
		assertThat(page.total()).isEqualTo(codes.length);
	}
}
