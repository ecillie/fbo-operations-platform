package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.NaturalKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcParkingAreaRepository implements ParkingAreaRepository {

	private static final String AREA_COLUMNS = "area_code, parent_area_code, name, notes, is_active, created_at, updated_at";
	private static final String AREA_TREE = """
			WITH RECURSIVE tree AS (
			  SELECT area.*, area.is_active AS is_open, ARRAY[area.area_code::text] AS path
			  FROM parking_areas area WHERE parent_area_code IS NULL
			  UNION ALL
			  SELECT child.*, tree.is_open AND child.is_active, tree.path || child.area_code::text
			  FROM parking_areas child JOIN tree ON child.parent_area_code = tree.area_code
			)
			""";
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcParkingAreaRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public ParkingArea insertArea(ParkingArea area) {
		return writeArea("""
				INSERT INTO parking_areas (area_code, parent_area_code, name, notes, is_active)
				VALUES (:code, :parent, :name, :notes, :active)
				RETURNING %s
				""", area);
	}

	@Override
	public ParkingArea updateArea(ParkingArea area) {
		return writeArea("""
				UPDATE parking_areas SET parent_area_code = :parent, name = :name, notes = :notes, is_active = :active
				WHERE area_code = :code
				RETURNING %s
				""", area);
	}

	private ParkingArea writeArea(String sql, ParkingArea area) {
		return this.failures.translate(() -> this.jdbc.sql(sql.formatted(AREA_COLUMNS)).param("code", area.areaCode())
				.param("parent", area.parentAreaCode()).param("name", area.name()).param("notes", area.notes())
				.param("active", area.active()).query(JdbcParkingAreaRepository::area).single());
	}

	@Override
	public List<AreaState> findAreas() {
		return this.failures.translate(
				() -> this.jdbc.sql(AREA_TREE + "SELECT " + AREA_COLUMNS + ", is_open FROM tree ORDER BY path")
						.query(JdbcParkingAreaRepository::state).list());
	}

	@Override
	public List<AreaState> findAreaWithDescendants(String areaCode) {
		// The tree starts at the roots so that openness includes the areas above.
		return this.failures.translate(() -> this.jdbc
				.sql(AREA_TREE + "SELECT " + AREA_COLUMNS + ", is_open FROM tree WHERE :code = ANY(path) ORDER BY path")
				.param("code", NaturalKey.code(areaCode)).query(JdbcParkingAreaRepository::state).list());
	}

	@Override
	public boolean isOpen(String areaCode) {
		return this.failures.translate(() -> this.jdbc.sql("""
				WITH RECURSIVE upward AS (
				  SELECT parent_area_code, is_active FROM parking_areas WHERE area_code = :code
				  UNION ALL
				  SELECT parent.parent_area_code, parent.is_active FROM parking_areas parent
				  JOIN upward ON parent.area_code = upward.parent_area_code
				)
				SELECT COALESCE(bool_and(is_active), FALSE) FROM upward
				""").param("code", NaturalKey.code(areaCode)).query(Boolean.class).single());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<ParkingArea> lockAreas() {
		return this.failures.translate(
				() -> this.jdbc.sql("SELECT " + AREA_COLUMNS + " FROM parking_areas ORDER BY area_code FOR UPDATE")
						.query(JdbcParkingAreaRepository::area).list());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<String> lockSpotsBeneath(String areaCode) {
		return this.failures.translate(() -> this.jdbc.sql("""
				WITH RECURSIVE beneath AS (
				  SELECT area_code FROM parking_areas WHERE area_code = :code
				  UNION ALL
				  SELECT child.area_code FROM parking_areas child
				  JOIN beneath ON child.parent_area_code = beneath.area_code
				)
				SELECT spot_code FROM parking_spots
				WHERE parking_area_code IN (SELECT area_code FROM beneath)
				ORDER BY spot_code FOR UPDATE
				""").param("code", NaturalKey.code(areaCode)).query(String.class).list());
	}

	private static ParkingArea area(ResultSet row, int ignored) throws SQLException {
		return new ParkingArea(row.getString("area_code"), row.getString("parent_area_code"), row.getString("name"),
				row.getString("notes"), row.getBoolean("is_active"), JdbcRows.audit(row));
	}

	private static AreaState state(ResultSet row, int rowNumber) throws SQLException {
		return new AreaState(area(row, rowNumber), row.getBoolean("is_open"));
	}

}
