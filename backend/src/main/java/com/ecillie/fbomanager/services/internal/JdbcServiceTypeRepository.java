package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcServiceTypeRepository implements ServiceTypeRepository {

	private static final String TYPE_COLUMNS = "code, name, is_fuel_service, default_unit, is_active, created_at, updated_at";
	private static final Map<String, String> SORTS = Map.of("code", "code", "name", "name");
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcServiceTypeRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public RepositoryPage<ServiceType> findTypes(Boolean active, RepositoryPageRequest page) {
		String order = SORTS.get(page.requireAllowedSort(SORTS.keySet()));
		Map<String, Object> params = new LinkedHashMap<>();
		String where = "";
		if (active != null) {
			where = " WHERE is_active = :active";
			params.put("active", active);
		}
		long total = this.jdbc.sql("SELECT count(*) FROM service_types" + where).params(params).query(Long.class)
				.single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT " + TYPE_COLUMNS + " FROM service_types" + where + " ORDER BY " + order + " "
				+ page.direction() + ", code LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(JdbcServiceTypeRepository::type).list(),
				page.offset(), page.limit(), total);
	}

	@Override
	public Optional<ServiceType> findType(String code) {
		return typeQuery(code, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ServiceType> lockType(String code) {
		return this.failures.translate(() -> typeQuery(code, true));
	}

	private Optional<ServiceType> typeQuery(String code, boolean lock) {
		return this.jdbc
				.sql("SELECT " + TYPE_COLUMNS + " FROM service_types WHERE code = :code" + (lock ? " FOR UPDATE" : ""))
				.param("code", NaturalKey.code(code)).query(JdbcServiceTypeRepository::type).optional();
	}

	@Override
	public ServiceType insertType(ServiceType type) {
		return writeType("""
				INSERT INTO service_types (code, name, is_fuel_service, default_unit, is_active)
				VALUES (:code, :name, :fuel, :unit, :active)
				""", type);
	}

	@Override
	public ServiceType updateType(ServiceType type) {
		return writeType(
				"""
						UPDATE service_types SET name = :name, is_fuel_service = :fuel, default_unit = :unit, is_active = :active
						WHERE code = :code
						""",
				type);
	}

	private ServiceType writeType(String statement, ServiceType type) {
		return this.failures
				.translate(() -> this.jdbc.sql(statement + " RETURNING " + TYPE_COLUMNS).param("code", type.code())
						.param("name", type.name()).param("fuel", type.fuelService()).param("unit", type.defaultUnit())
						.param("active", type.active()).query(JdbcServiceTypeRepository::type).single());
	}

	@Override
	public boolean isTypeUsed(String code) {
		return this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM service_requests WHERE service_type_code = :code)")
				.param("code", NaturalKey.code(code)).query(Boolean.class).single();
	}

	private static ServiceType type(ResultSet row, int ignored) throws SQLException {
		return new ServiceType(row.getString("code"), row.getString("name"), row.getBoolean("is_fuel_service"),
				row.getString("default_unit"), row.getBoolean("is_active"), JdbcRows.audit(row));
	}

}
