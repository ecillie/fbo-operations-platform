package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.NaturalKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcParkingPreferenceRepository implements ParkingPreferenceRepository {

	private static final String AREA_COLUMNS = "parking_area_code, aircraft_category_code, preference_rank, created_at, updated_at";
	private static final String SPOT_COLUMNS = "parking_spot_code, aircraft_category_code, preference_rank, created_at, updated_at";
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcParkingPreferenceRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public List<ParkingAreaPreference> findAreaPreferences(String areaCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("SELECT " + AREA_COLUMNS + " FROM parking_area_preferences WHERE parking_area_code = :area"
						+ " ORDER BY preference_rank, aircraft_category_code")
				.param("area", NaturalKey.code(areaCode)).query(JdbcParkingPreferenceRepository::areaPreference)
				.list());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ParkingAreaPreference> lockAreaPreference(String areaCode, String categoryCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("SELECT " + AREA_COLUMNS + " FROM parking_area_preferences WHERE parking_area_code = :area"
						+ " AND aircraft_category_code = :category FOR UPDATE")
				.param("area", NaturalKey.code(areaCode)).param("category", NaturalKey.code(categoryCode))
				.query(JdbcParkingPreferenceRepository::areaPreference).optional());
	}

	@Override
	public ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_area_preferences (parking_area_code, aircraft_category_code, preference_rank)
				VALUES (:area, :category, :rank)
				ON CONFLICT (parking_area_code, aircraft_category_code) DO UPDATE
				SET preference_rank = EXCLUDED.preference_rank
				RETURNING %s
				""".formatted(AREA_COLUMNS)).param("area", preference.parkingAreaCode())
				.param("category", preference.aircraftCategoryCode()).param("rank", preference.preferenceRank())
				.query(JdbcParkingPreferenceRepository::areaPreference).single());
	}

	@Override
	public boolean removeAreaPreference(String areaCode, String categoryCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("DELETE FROM parking_area_preferences WHERE parking_area_code = :area"
						+ " AND aircraft_category_code = :category")
				.param("area", NaturalKey.code(areaCode)).param("category", NaturalKey.code(categoryCode))
				.update() > 0);
	}

	@Override
	public List<ParkingSpotPreference> findSpotPreferences(String spotCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("SELECT " + SPOT_COLUMNS + " FROM parking_spot_preferences WHERE parking_spot_code = :spot"
						+ " ORDER BY preference_rank, aircraft_category_code")
				.param("spot", NaturalKey.code(spotCode)).query(JdbcParkingPreferenceRepository::spotPreference)
				.list());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ParkingSpotPreference> lockSpotPreference(String spotCode, String categoryCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("SELECT " + SPOT_COLUMNS + " FROM parking_spot_preferences WHERE parking_spot_code = :spot"
						+ " AND aircraft_category_code = :category FOR UPDATE")
				.param("spot", NaturalKey.code(spotCode)).param("category", NaturalKey.code(categoryCode))
				.query(JdbcParkingPreferenceRepository::spotPreference).optional());
	}

	@Override
	public ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_spot_preferences (parking_spot_code, aircraft_category_code, preference_rank)
				VALUES (:spot, :category, :rank)
				ON CONFLICT (parking_spot_code, aircraft_category_code) DO UPDATE
				SET preference_rank = EXCLUDED.preference_rank
				RETURNING %s
				""".formatted(SPOT_COLUMNS)).param("spot", preference.parkingSpotCode())
				.param("category", preference.aircraftCategoryCode()).param("rank", preference.preferenceRank())
				.query(JdbcParkingPreferenceRepository::spotPreference).single());
	}

	@Override
	public boolean removeSpotPreference(String spotCode, String categoryCode) {
		return this.failures.translate(() -> this.jdbc
				.sql("DELETE FROM parking_spot_preferences WHERE parking_spot_code = :spot"
						+ " AND aircraft_category_code = :category")
				.param("spot", NaturalKey.code(spotCode)).param("category", NaturalKey.code(categoryCode))
				.update() > 0);
	}

	private static ParkingAreaPreference areaPreference(ResultSet row, int ignored) throws SQLException {
		return new ParkingAreaPreference(row.getString("parking_area_code"), row.getString("aircraft_category_code"),
				row.getShort("preference_rank"), JdbcRows.audit(row));
	}

	private static ParkingSpotPreference spotPreference(ResultSet row, int ignored) throws SQLException {
		return new ParkingSpotPreference(row.getString("parking_spot_code"), row.getString("aircraft_category_code"),
				row.getShort("preference_rank"), JdbcRows.audit(row));
	}

}
