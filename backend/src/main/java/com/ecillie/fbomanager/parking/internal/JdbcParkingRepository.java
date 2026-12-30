package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotFilter;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.ParkingSpotModels.PreferenceSource;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotPreference;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcParkingRepository implements ParkingRepository {

	private static final String AREA_COLUMNS = "area_code, parent_area_code, name, notes, is_active, created_at, updated_at";
	private static final String SPOT_COLUMNS = "spot_code, parking_area_code, name, operational_status, notes, created_at, updated_at";
	private static final Map<String, String> SPOT_SORTS = Map.of("spotCode", "spot_code", "name", "name",
			"parkingAreaCode", "parking_area_code", "operationalStatus", "operational_status");
	/*
	 * Walks the area tree from its roots, so each area knows whether it and all
	 * above it are active, and the nearest area rank for the category.
	 */
	private static final String SPOT_VIEWS = """
			WITH RECURSIVE area_walk AS (
			  SELECT area.area_code, area.is_active AS open, ARRAY[area.area_code::text] AS path,
			         preference.preference_rank AS area_rank, preference.parking_area_code::text AS rank_area_code
			  FROM parking_areas area
			  LEFT JOIN parking_area_preferences preference ON preference.parking_area_code = area.area_code
			       AND preference.aircraft_category_code = CAST(:category AS text)
			  WHERE area.parent_area_code IS NULL
			  UNION ALL
			  SELECT child.area_code, walk.open AND child.is_active, walk.path || child.area_code::text,
			         COALESCE(preference.preference_rank, walk.area_rank),
			         COALESCE(preference.parking_area_code::text, walk.rank_area_code)
			  FROM parking_areas child
			  JOIN area_walk walk ON child.parent_area_code = walk.area_code
			  LEFT JOIN parking_area_preferences preference ON preference.parking_area_code = child.area_code
			       AND preference.aircraft_category_code = CAST(:category AS text)
			), occupancy AS (
			  SELECT spot.*, spot.spot_code = ANY(CAST(:occupiedCodes AS text[])) AS occupied, walk.open, walk.path,
			         COALESCE(preference.preference_rank, walk.area_rank) AS preference_rank,
			         CASE WHEN preference.preference_rank IS NOT NULL THEN 'SPOT'
			              WHEN walk.area_rank IS NOT NULL THEN 'AREA' END AS preference_source,
			         COALESCE(preference.parking_spot_code::text, walk.rank_area_code) AS preference_source_code
			  FROM parking_spots spot
			  JOIN area_walk walk ON walk.area_code = spot.parking_area_code
			  LEFT JOIN parking_spot_preferences preference ON preference.parking_spot_code = spot.spot_code
			       AND preference.aircraft_category_code = CAST(:category AS text)
			), spot_views AS (
			  SELECT occupancy.*, operational_status = 'AVAILABLE' AND NOT occupied AND open AS available
			  FROM occupancy
			)
			""";
	private static final String SPOT_VIEW_SELECT = "SELECT " + SPOT_COLUMNS
			+ ", occupied, available, preference_rank, preference_source, preference_source_code FROM spot_views";
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcParkingRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public ParkingArea saveArea(ParkingArea area) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_areas (area_code, parent_area_code, name, notes, is_active)
				VALUES (:code, :parent, :name, :notes, :active)
				ON CONFLICT (area_code) DO UPDATE SET parent_area_code = EXCLUDED.parent_area_code,
				    name = EXCLUDED.name, notes = EXCLUDED.notes, is_active = EXCLUDED.is_active
				RETURNING %s
				""".formatted(AREA_COLUMNS)).param("code", area.areaCode()).param("parent", area.parentAreaCode())
				.param("name", area.name()).param("notes", area.notes()).param("active", area.active())
				.query(JdbcParkingRepository::area).single());
	}

	@Override
	public ParkingSpot saveSpot(ParkingSpot spot) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name, operational_status, notes)
				VALUES (:code, :area, :name, CAST(:status AS operational_status), :notes)
				ON CONFLICT (spot_code) DO UPDATE SET parking_area_code = EXCLUDED.parking_area_code,
				    name = EXCLUDED.name, operational_status = EXCLUDED.operational_status, notes = EXCLUDED.notes
				RETURNING %s
				""".formatted(SPOT_COLUMNS)).param("code", spot.spotCode()).param("area", spot.parkingAreaCode())
				.param("name", spot.name()).param("status", spot.status().name()).param("notes", spot.notes())
				.query(JdbcParkingRepository::spot).single());
	}

	@Override
	public ParkingSpot insertSpot(ParkingSpot spot) {
		return writeSpot("""
				INSERT INTO parking_spots (spot_code, parking_area_code, name, operational_status, notes)
				VALUES (:code, :area, :name, CAST(:status AS operational_status), :notes)
				RETURNING %s
				""", spot);
	}

	@Override
	public ParkingSpot updateSpot(ParkingSpot spot) {
		return writeSpot("""
				UPDATE parking_spots SET parking_area_code = :area, name = :name,
				    operational_status = CAST(:status AS operational_status), notes = :notes
				WHERE spot_code = :code
				RETURNING %s
				""", spot);
	}

	private ParkingSpot writeSpot(String sql, ParkingSpot spot) {
		return this.failures.translate(() -> this.jdbc.sql(sql.formatted(SPOT_COLUMNS)).param("code", spot.spotCode())
				.param("area", spot.parkingAreaCode()).param("name", spot.name()).param("status", spot.status().name())
				.param("notes", spot.notes()).query(JdbcParkingRepository::spot).single());
	}

	@Override
	public ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_area_preferences (parking_area_code, aircraft_category_code, preference_rank)
				VALUES (:area, :category, :rank)
				ON CONFLICT (parking_area_code, aircraft_category_code) DO UPDATE
				SET preference_rank = EXCLUDED.preference_rank
				RETURNING parking_area_code, aircraft_category_code, preference_rank, created_at, updated_at
				""").param("area", preference.parkingAreaCode()).param("category", preference.aircraftCategoryCode())
				.param("rank", preference.preferenceRank())
				.query((row, ignored) -> new ParkingAreaPreference(row.getString("parking_area_code"),
						row.getString("aircraft_category_code"), row.getShort("preference_rank"), JdbcRows.audit(row)))
				.single());
	}

	@Override
	public ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO parking_spot_preferences (parking_spot_code, aircraft_category_code, preference_rank)
				VALUES (:spot, :category, :rank)
				ON CONFLICT (parking_spot_code, aircraft_category_code) DO UPDATE
				SET preference_rank = EXCLUDED.preference_rank
				RETURNING parking_spot_code, aircraft_category_code, preference_rank, created_at, updated_at
				""").param("spot", preference.parkingSpotCode()).param("category", preference.aircraftCategoryCode())
				.param("rank", preference.preferenceRank())
				.query((row, ignored) -> new ParkingSpotPreference(row.getString("parking_spot_code"),
						row.getString("aircraft_category_code"), row.getShort("preference_rank"), JdbcRows.audit(row)))
				.single());
	}

	@Override
	public Optional<ParkingSpot> findSpot(String spotCode) {
		return spotQuery(spotCode, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ParkingSpot> lockSpot(String spotCode) {
		return this.failures.translate(() -> spotQuery(spotCode, true));
	}

	private Optional<ParkingSpot> spotQuery(String spotCode, boolean lock) {
		return this.jdbc
				.sql("SELECT " + SPOT_COLUMNS + " FROM parking_spots WHERE spot_code = :code"
						+ (lock ? " FOR UPDATE" : ""))
				.param("code", NaturalKey.code(spotCode)).query(JdbcParkingRepository::spot).optional();
	}

	@Override
	public List<ParkingArea> findAreaTree() {
		return this.jdbc
				.sql("""
						WITH RECURSIVE tree AS (
						  SELECT area.*, ARRAY[area.area_code::text] AS path FROM parking_areas area WHERE parent_area_code IS NULL
						  UNION ALL
						  SELECT child.*, tree.path || child.area_code::text FROM parking_areas child
						  JOIN tree ON child.parent_area_code = tree.area_code
						)
						SELECT area_code, parent_area_code, name, notes, is_active, created_at, updated_at
						FROM tree ORDER BY path
						""")
				.query(JdbcParkingRepository::area).list();
	}

	@Override
	public RepositoryPage<ParkingSpot> findSpots(ParkingSpotFilter filter, RepositoryPageRequest page) {
		String order = SPOT_SORTS.get(page.requireAllowedSort(SPOT_SORTS.keySet()));
		Map<String, Object> params = new LinkedHashMap<>();
		List<String> predicates = new ArrayList<>();
		if (filter.areaCode() != null) {
			predicates.add("parking_area_code = :area");
			params.put("area", filter.areaCode());
		}
		if (filter.status() != null) {
			predicates.add("operational_status = CAST(:status AS operational_status)");
			params.put("status", filter.status().name());
		}
		if (filter.categoryCode() != null) {
			predicates.add(
					"(EXISTS (SELECT 1 FROM parking_spot_preferences p WHERE p.parking_spot_code = parking_spots.spot_code AND p.aircraft_category_code = :category) OR EXISTS (SELECT 1 FROM parking_area_preferences p WHERE p.parking_area_code = parking_spots.parking_area_code AND p.aircraft_category_code = :category))");
			params.put("category", filter.categoryCode());
		}
		String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
		long total = this.jdbc.sql("SELECT count(*) FROM parking_spots" + where).params(params).query(Long.class)
				.single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT " + SPOT_COLUMNS + " FROM parking_spots" + where + " ORDER BY " + order + " "
				+ page.direction() + ", spot_code ASC LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(JdbcParkingRepository::spot).list(),
				page.offset(), page.limit(), total);
	}

	@Override
	public Optional<SpotView> findSpotView(String spotCode, Set<String> occupiedSpotCodes) {
		Map<String, Object> params = spotViewParams(null, occupiedSpotCodes);
		params.put("code", NaturalKey.code(spotCode));
		return this.jdbc.sql(SPOT_VIEWS + SPOT_VIEW_SELECT + " WHERE spot_code = :code").params(params)
				.query(JdbcParkingRepository::spotView).optional();
	}

	@Override
	public RepositoryPage<SpotView> findSpotViews(SpotViewFilter filter, Set<String> occupiedSpotCodes,
			RepositoryPageRequest page) {
		String sort = SPOT_SORTS.get(page.requireAllowedSort(SPOT_SORTS.keySet()));
		String order = filter.preferredForCategory() == null ? sort + " " + page.direction() : "preference_rank ASC";
		Map<String, Object> params = spotViewParams(filter.preferredForCategory(), occupiedSpotCodes);
		List<String> predicates = new ArrayList<>();
		if (filter.areaCode() != null) {
			predicates.add(":area = ANY(path)");
			params.put("area", filter.areaCode());
		}
		if (filter.status() != null) {
			predicates.add("operational_status = CAST(:status AS operational_status)");
			params.put("status", filter.status().name());
		}
		if (filter.occupied() != null) {
			predicates.add("occupied = :occupied");
			params.put("occupied", filter.occupied());
		}
		if (filter.available() != null) {
			predicates.add("available = :available");
			params.put("available", filter.available());
		}
		if (filter.preferredForCategory() != null) {
			predicates.add("preference_rank IS NOT NULL");
		}
		String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
		long total = this.jdbc.sql(SPOT_VIEWS + "SELECT count(*) FROM spot_views" + where).params(params)
				.query(Long.class).single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = SPOT_VIEWS + SPOT_VIEW_SELECT + where + " ORDER BY " + order
				+ ", spot_code ASC LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(JdbcParkingRepository::spotView).list(),
				page.offset(), page.limit(), total);
	}

	private static Map<String, Object> spotViewParams(String categoryCode, Set<String> occupiedSpotCodes) {
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("category", categoryCode);
		// An array, because a collection would expand to an invalid list when empty.
		params.put("occupiedCodes", occupiedSpotCodes.toArray(String[]::new));
		return params;
	}

	private static SpotView spotView(ResultSet row, int index) throws SQLException {
		String source = row.getString("preference_source");
		SpotPreference preference = source == null
				? null
				: new SpotPreference(row.getShort("preference_rank"), PreferenceSource.valueOf(source),
						row.getString("preference_source_code"));
		return new SpotView(spot(row, index), row.getBoolean("occupied"), row.getBoolean("available"), preference);
	}

	private static ParkingArea area(ResultSet row, int ignored) throws SQLException {
		return new ParkingArea(row.getString("area_code"), row.getString("parent_area_code"), row.getString("name"),
				row.getString("notes"), row.getBoolean("is_active"), JdbcRows.audit(row));
	}

	private static ParkingSpot spot(ResultSet row, int ignored) throws SQLException {
		return new ParkingSpot(row.getString("spot_code"), row.getString("parking_area_code"), row.getString("name"),
				OperationalStatus.valueOf(row.getString("operational_status")), row.getString("notes"),
				JdbcRows.audit(row));
	}

}
