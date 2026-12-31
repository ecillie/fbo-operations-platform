package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.internal.ParkingPreferenceRepository;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import java.util.Locale;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class ParkingPreferenceRepositoryIntegrationTests {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName
			.parse("postgres:18.3-alpine@sha256:54451ecb8ab38c24c3ec123f2fd501303a3a1856a5c66e98cecf2460d5e1e9d7")
			.asCompatibleSubstituteFor("postgres");

	@Container
	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
			.withDatabaseName("fbo_manager_test").withUsername("fbo_preference_test")
			.withPassword("preference-test-password");

	@Autowired
	private ParkingPreferenceRepository preferences;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private TransactionTemplate transactions;

	private final String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
	private final String area = "A-" + this.suffix;
	private final String spot = "S-" + this.suffix;
	private final String alpha = "ALPHA_" + this.suffix;
	private final String bravo = "BRAVO_" + this.suffix;
	private final String charlie = "CHARLIE_" + this.suffix;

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
	void createParents() {
		this.jdbc.sql("INSERT INTO parking_areas (area_code, name) VALUES (:code, :code)").param("code", this.area)
				.update();
		this.jdbc.sql("INSERT INTO parking_spots (spot_code, parking_area_code, name) VALUES (:code, :area, :code)")
				.param("code", this.spot).param("area", this.area).update();
		for (String category : new String[]{this.alpha, this.bravo, this.charlie}) {
			this.jdbc.sql("INSERT INTO aircraft_categories (code, name) VALUES (:code, :code)").param("code", category)
					.update();
		}
	}

	@Test
	void areaPreferencesAreListedByRankThenCategoryCode() {
		saveArea(this.alpha, 2);
		saveArea(this.charlie, 1);
		saveArea(this.bravo, 1);

		assertThat(this.preferences.findAreaPreferences(this.area))
				.extracting(ParkingAreaPreference::aircraftCategoryCode, ParkingAreaPreference::preferenceRank)
				.containsExactly(tuple(this.bravo, (short) 1), tuple(this.charlie, (short) 1),
						tuple(this.alpha, (short) 2));
	}

	@Test
	void spotPreferencesAreListedByRankThenCategoryCode() {
		saveSpot(this.alpha, 2);
		saveSpot(this.charlie, 1);
		saveSpot(this.bravo, 1);

		assertThat(this.preferences.findSpotPreferences(this.spot))
				.extracting(ParkingSpotPreference::aircraftCategoryCode, ParkingSpotPreference::preferenceRank)
				.containsExactly(tuple(this.bravo, (short) 1), tuple(this.charlie, (short) 1),
						tuple(this.alpha, (short) 2));
	}

	@Test
	void savingAnAreaPreferenceAgainKeepsOneRowAndTheOldOneCanBeLocked() {
		ParkingAreaPreference first = saveArea(this.alpha, 3);

		this.transactions.executeWithoutResult(status -> {
			assertThat(this.preferences.lockAreaPreference(this.area, this.alpha)).contains(first);
			assertLocked("parking_area_preferences");
			saveArea(this.alpha, 1);
		});

		assertThat(this.preferences.findAreaPreferences(this.area)).extracting(ParkingAreaPreference::preferenceRank)
				.containsExactly((short) 1);
	}

	@Test
	void savingASpotPreferenceAgainKeepsOneRowAndTheOldOneCanBeLocked() {
		ParkingSpotPreference first = saveSpot(this.alpha, 3);

		this.transactions.executeWithoutResult(status -> {
			assertThat(this.preferences.lockSpotPreference(this.spot, this.alpha)).contains(first);
			assertLocked("parking_spot_preferences");
			saveSpot(this.alpha, 1);
		});

		assertThat(this.preferences.findSpotPreferences(this.spot)).extracting(ParkingSpotPreference::preferenceRank)
				.containsExactly((short) 1);
	}

	@Test
	void lockingNeedsTheCallersTransaction() {
		assertThatThrownBy(() -> this.preferences.lockAreaPreference(this.area, this.alpha))
				.isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> this.preferences.lockSpotPreference(this.spot, this.alpha))
				.isInstanceOf(IllegalTransactionStateException.class);
	}

	@Test
	void removingReportsWhetherARowWasThere() {
		saveArea(this.alpha, 1);
		saveSpot(this.alpha, 1);

		assertThat(this.preferences.removeAreaPreference(this.area, this.alpha)).isTrue();
		assertThat(this.preferences.removeAreaPreference(this.area, this.alpha)).isFalse();
		assertThat(this.preferences.removeSpotPreference(this.spot, this.alpha)).isTrue();
		assertThat(this.preferences.removeSpotPreference(this.spot, this.alpha)).isFalse();
		assertThat(this.preferences.findAreaPreferences(this.area)).isEmpty();
		assertThat(this.preferences.findSpotPreferences(this.spot)).isEmpty();
	}

	@Test
	void savingAgainstAMissingParentNamesTheConstraint() {
		String missing = "MISSING_" + this.suffix;

		assertViolates("parking_area_preferences_area_fk", () -> this.preferences
				.saveAreaPreference(new ParkingAreaPreference(missing, this.alpha, (short) 1, null)));
		assertViolates("parking_area_preferences_category_fk", () -> saveArea(missing, 1));
		assertViolates("parking_spot_preferences_spot_fk", () -> this.preferences
				.saveSpotPreference(new ParkingSpotPreference(missing, this.alpha, (short) 1, null)));
		assertViolates("parking_spot_preferences_category_fk", () -> saveSpot(missing, 1));
	}

	private ParkingAreaPreference saveArea(String category, int rank) {
		return this.preferences.saveAreaPreference(new ParkingAreaPreference(this.area, category, (short) rank, null));
	}

	private ParkingSpotPreference saveSpot(String category, int rank) {
		return this.preferences.saveSpotPreference(new ParkingSpotPreference(this.spot, category, (short) rank, null));
	}

	/** A second connection must not be able to lock the same row. */
	private void assertLocked(String table) {
		TransactionTemplate other = new TransactionTemplate(this.transactions.getTransactionManager());
		other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		assertThatThrownBy(() -> other.execute(status -> this.jdbc
				.sql("SELECT preference_rank FROM " + table
						+ " WHERE aircraft_category_code = :category FOR UPDATE NOWAIT")
				.param("category", this.alpha).query(Short.class).single()))
				.hasStackTraceContaining("could not obtain lock");
	}

	private static void assertViolates(String constraint, ThrowingCallable save) {
		assertThatThrownBy(save).isInstanceOfSatisfying(PersistenceFailure.class,
				failure -> assertThat(failure.constraint()).isEqualTo(constraint));
	}
}
