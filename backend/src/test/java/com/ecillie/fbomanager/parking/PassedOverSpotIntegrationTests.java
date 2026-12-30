package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository;
import com.ecillie.fbomanager.parking.internal.ParkingPreferenceRepository;
import com.ecillie.fbomanager.parking.internal.ParkingRepository;
import com.ecillie.fbomanager.shared.OperationalStatus;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class PassedOverSpotIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_passed_over_test")
			.withPassword("passed-over-test-password");

	private static final String CATEGORY = "PASS_JET";

	@Autowired
	private ParkingResourceAccess parking;

	@Autowired
	private ParkingRepository parkingRepository;

	@Autowired
	private ParkingAreaRepository areaRepository;

	@Autowired
	private ParkingPreferenceRepository preferenceRepository;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private JdbcClient jdbc;

	@MockitoBean
	private SpotOccupancyLookup occupancy;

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

	// The preferences of each test are for the category, on these spots or areas.
	@BeforeEach
	void createParking() {
		this.jdbc.sql("TRUNCATE parking_areas CASCADE").update();
		this.jdbc.sql(
				"INSERT INTO aircraft_categories (code, name) VALUES (:code, 'Passed Over Jet') ON CONFLICT DO NOTHING")
				.param("code", CATEGORY).update();
		area("PREFERRED", true);
		area("PLAIN", true);
		spot("STRONG", "PLAIN", OperationalStatus.AVAILABLE);
		spot("RANKED", "PLAIN", OperationalStatus.AVAILABLE);
		spot("BY_AREA", "PREFERRED", OperationalStatus.AVAILABLE);
		spot("OTHER", "PLAIN", OperationalStatus.AVAILABLE);
		occupied();
	}

	@Test
	void aSpotThatIsNotPreferredPassesOverAnAvailablePreferredSpot() {
		spotPreference("STRONG", 1);

		assertThat(passesOver("OTHER", null)).isTrue();
		assertThat(passesOver("other", null)).isTrue();
	}

	@Test
	void aPreferredSpotOfAnyRankPassesOverNothing() {
		spotPreference("STRONG", 1);
		spotPreference("RANKED", 5);
		areaPreference("PREFERRED", 9);

		assertThat(passesOver("RANKED", null)).isFalse();
		assertThat(passesOver("by_area", null)).isFalse();
		assertThat(passesOver("BY_AREA", "STRONG")).isFalse();
	}

	@Test
	void everyPageOfPreferredSpotsIsSearched() {
		areaPreference("PREFERRED", 1);
		for (int index = 100; index < 200; index++) {
			spot("FULL_" + index, "PREFERRED", OperationalStatus.OUT_OF_SERVICE);
		}
		spot("ZZ_LAST", "PREFERRED", OperationalStatus.AVAILABLE);
		occupied("BY_AREA");

		assertThat(passesOver("ZZ_LAST", null)).isFalse();
		assertThat(passesOver("OTHER", null)).isTrue();
	}

	@Test
	void withoutPreferencesNothingIsPassedOver() {
		assertThat(passesOver("OTHER", null)).isFalse();
		assertThat(passesOver("OTHER", "STRONG")).isFalse();
	}

	@Test
	void preferredSpotsThatAreHeldByOthersClosedOrOutOfServiceAreNotPassedOver() {
		area("CLOSED", false);
		spot("SHUT", "CLOSED", OperationalStatus.AVAILABLE);
		spot("BROKEN", "PLAIN", OperationalStatus.OUT_OF_SERVICE);
		spotPreference("STRONG", 1);
		spotPreference("SHUT", 1);
		spotPreference("BROKEN", 1);
		occupied("STRONG", "RANKED");

		assertThat(passesOver("OTHER", null)).isFalse();
		assertThat(passesOver("OTHER", "RANKED")).isFalse();
	}

	@Test
	void leavingAPreferredSpotPassesItOver() {
		spotPreference("STRONG", 1);
		occupied("STRONG");

		assertThat(passesOver("OTHER", "strong")).isTrue();

		this.jdbc.sql("UPDATE parking_spots SET operational_status = 'OUT_OF_SERVICE' WHERE spot_code = 'STRONG'")
				.update();
		assertThat(passesOver("OTHER", "STRONG")).isTrue();
	}

	@Test
	void stayingOnTheHeldSpotPassesOverNothing() {
		spotPreference("STRONG", 1);
		occupied("OTHER");

		assertThat(passesOver("OTHER", "other")).isFalse();
	}

	private boolean passesOver(String chosen, String held) {
		return new TransactionTemplate(this.transactions)
				.execute(status -> this.parking.passesOverPreferredSpot(chosen, CATEGORY.toLowerCase(), held));
	}

	private void occupied(String... spotCodes) {
		when(this.occupancy.occupiedSpotCodes()).thenReturn(Set.of(spotCodes));
	}

	private void area(String code, boolean active) {
		this.areaRepository.insertArea(new ParkingModels.ParkingArea(code, null, code, null, active, null));
	}

	private void spot(String code, String area, OperationalStatus status) {
		this.parkingRepository.insertSpot(new ParkingModels.ParkingSpot(code, area, code, status, null, null));
	}

	private void areaPreference(String area, int rank) {
		this.preferenceRepository
				.saveAreaPreference(new ParkingModels.ParkingAreaPreference(area, CATEGORY, (short) rank, null));
	}

	private void spotPreference(String spot, int rank) {
		this.preferenceRepository
				.saveSpotPreference(new ParkingModels.ParkingSpotPreference(spot, CATEGORY, (short) rank, null));
	}
}
