package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcAircraftRepository implements AircraftRepository {

	private static final String AIRCRAFT_COLUMNS = "tail_number, manufacturer_name, model_name, aircraft_operation_type_code, fuel_type_code, owner_customer_id, operator_customer_id, notes, is_active, created_at, updated_at";
	private static final String MODEL_COLUMNS = "manufacturer_name, model_name, aircraft_category_code, icao_type_code, is_active, created_at, updated_at";
	private static final String CATEGORY_COLUMNS = "code, name, description, created_at, updated_at";
	private static final String OPERATION_TYPE_COLUMNS = "code, name, description, is_active, created_at, updated_at";
	private static final String MANUFACTURER_COLUMNS = "name, created_at, updated_at";
	private static final Map<String, String> CATALOG_SORTS = Map.of("code", "code", "name", "name", "updatedAt",
			"updated_at");
	private static final Map<String, String> MANUFACTURER_SORTS = Map.of("name", "name", "updatedAt", "updated_at");
	private static final Map<String, String> MODEL_SORTS = Map.of("manufacturerName", "manufacturer_name", "modelName",
			"model_name", "updatedAt", "updated_at");
	private static final Map<String, String> SORTS = Map.of("tailNumber", "a.tail_number", "manufacturerName",
			"a.manufacturer_name", "modelName", "a.model_name", "updatedAt", "a.updated_at");
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcAircraftRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public AircraftCategory saveCategory(AircraftCategory category) {
		return this.failures
				.translate(
						() -> this.jdbc
								.sql("""
										INSERT INTO aircraft_categories (code, name, description) VALUES (:code, :name, :description)
										ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description
										RETURNING code, name, description, created_at, updated_at
										""")
								.param("code", category.code()).param("name", category.name())
								.param("description", category.description())
								.query((row, ignored) -> new AircraftCategory(row.getString("code"),
										row.getString("name"), row.getString("description"), JdbcRows.audit(row)))
								.single());
	}

	@Override
	public AircraftOperationType saveOperationType(AircraftOperationType type) {
		return this.failures
				.translate(() -> this.jdbc.sql("""
						INSERT INTO aircraft_operation_types (code, name, description, is_active)
						VALUES (:code, :name, :description, :active)
						ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description,
						    is_active = EXCLUDED.is_active
						RETURNING code, name, description, is_active, created_at, updated_at
						""").param("code", type.code()).param("name", type.name())
						.param("description", type.description()).param("active", type.active())
						.query((row, ignored) -> new AircraftOperationType(row.getString("code"), row.getString("name"),
								row.getString("description"), row.getBoolean("is_active"), JdbcRows.audit(row)))
						.single());
	}

	@Override
	public AircraftCategory insertCategory(AircraftCategory category) {
		return writeCategory(
				"INSERT INTO aircraft_categories (code, name, description) VALUES (:code, :name, :description)",
				category);
	}

	@Override
	public AircraftCategory updateCategory(AircraftCategory category) {
		return writeCategory(
				"UPDATE aircraft_categories SET name = :name, description = :description WHERE code = :code", category);
	}

	private AircraftCategory writeCategory(String statement, AircraftCategory category) {
		return this.failures.translate(() -> this.jdbc.sql(statement + " RETURNING " + CATEGORY_COLUMNS)
				.param("code", category.code()).param("name", category.name())
				.param("description", category.description()).query(JdbcAircraftRepository::category).single());
	}

	@Override
	public Optional<AircraftCategory> findCategory(String code) {
		return categoryQuery(code, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<AircraftCategory> lockCategory(String code) {
		return this.failures.translate(() -> categoryQuery(code, true));
	}

	private Optional<AircraftCategory> categoryQuery(String code, boolean lock) {
		return this.jdbc
				.sql("SELECT " + CATEGORY_COLUMNS + " FROM aircraft_categories WHERE code = :code"
						+ (lock ? " FOR UPDATE" : ""))
				.param("code", NaturalKey.code(code)).query(JdbcAircraftRepository::category).optional();
	}

	@Override
	public RepositoryPage<AircraftCategory> findCategories(RepositoryPageRequest page) {
		return catalogPage("aircraft_categories", CATEGORY_COLUMNS, CATALOG_SORTS, "code", Map.of(), page,
				JdbcAircraftRepository::category);
	}

	@Override
	public AircraftOperationType insertOperationType(AircraftOperationType type) {
		return writeOperationType("""
				INSERT INTO aircraft_operation_types (code, name, description, is_active)
				VALUES (:code, :name, :description, :active)
				""", type);
	}

	@Override
	public AircraftOperationType updateOperationType(AircraftOperationType type) {
		return writeOperationType("""
				UPDATE aircraft_operation_types SET name = :name, description = :description, is_active = :active
				WHERE code = :code
				""", type);
	}

	private AircraftOperationType writeOperationType(String statement, AircraftOperationType type) {
		return this.failures.translate(() -> this.jdbc.sql(statement + " RETURNING " + OPERATION_TYPE_COLUMNS)
				.param("code", type.code()).param("name", type.name()).param("description", type.description())
				.param("active", type.active()).query(JdbcAircraftRepository::operationType).single());
	}

	@Override
	public Optional<AircraftOperationType> findOperationType(String code) {
		return operationTypeQuery(code, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<AircraftOperationType> lockOperationType(String code) {
		return this.failures.translate(() -> operationTypeQuery(code, true));
	}

	private Optional<AircraftOperationType> operationTypeQuery(String code, boolean lock) {
		return this.jdbc
				.sql("SELECT " + OPERATION_TYPE_COLUMNS + " FROM aircraft_operation_types WHERE code = :code"
						+ (lock ? " FOR UPDATE" : ""))
				.param("code", NaturalKey.code(code)).query(JdbcAircraftRepository::operationType).optional();
	}

	@Override
	public RepositoryPage<AircraftOperationType> findOperationTypes(AircraftOperationTypeFilter filter,
			RepositoryPageRequest page) {
		return catalogPage("aircraft_operation_types", OPERATION_TYPE_COLUMNS, CATALOG_SORTS, "code",
				activeFilter(filter.active()), page, JdbcAircraftRepository::operationType);
	}

	private <T> RepositoryPage<T> catalogPage(String table, String columns, Map<String, String> sorts, String key,
			Map<String, Object> filters, RepositoryPageRequest page, RowMapper<T> mapper) {
		String order = sorts.get(page.requireAllowedSort(sorts.keySet()));
		Map<String, Object> params = new LinkedHashMap<>(filters);
		// Each filter is named after the column it matches.
		String where = filters.isEmpty()
				? ""
				: " WHERE " + String.join(" AND ",
						filters.keySet().stream().map(column -> column + " = :" + column).toList());
		long total = this.jdbc.sql("SELECT count(*) FROM " + table + where).params(params).query(Long.class).single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT " + columns + " FROM " + table + where + " ORDER BY " + order + " " + page.direction()
				+ ", " + key + " LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(mapper).list(), page.offset(), page.limit(),
				total);
	}

	@Override
	public AircraftManufacturer saveManufacturer(AircraftManufacturer manufacturer) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO aircraft_manufacturers (name) VALUES (:name)
				ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name
				RETURNING name, created_at, updated_at
				""").param("name", manufacturer.name())
				.query((row, ignored) -> new AircraftManufacturer(row.getString("name"), JdbcRows.audit(row)))
				.single());
	}

	@Override
	public AircraftModel saveModel(AircraftModel model) {
		return this.failures.translate(() -> this.jdbc
				.sql("""
						INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code, icao_type_code, is_active)
						VALUES (:manufacturer, :model, :category, :icao, :active)
						ON CONFLICT (manufacturer_name, model_name) DO UPDATE
						SET aircraft_category_code = EXCLUDED.aircraft_category_code, icao_type_code = EXCLUDED.icao_type_code,
						    is_active = EXCLUDED.is_active RETURNING %s
						"""
						.formatted(MODEL_COLUMNS))
				.param("manufacturer", model.key().manufacturerName()).param("model", model.key().modelName())
				.param("category", model.aircraftCategoryCode()).param("icao", model.icaoTypeCode())
				.param("active", model.active()).query(JdbcAircraftRepository::aircraftModel).single());
	}

	@Override
	public AircraftManufacturer insertManufacturer(AircraftManufacturer manufacturer) {
		return this.failures.translate(() -> this.jdbc
				.sql("INSERT INTO aircraft_manufacturers (name) VALUES (:name) RETURNING " + MANUFACTURER_COLUMNS)
				.param("name", manufacturer.name()).query(JdbcAircraftRepository::manufacturer).single());
	}

	@Override
	public Optional<AircraftManufacturer> findManufacturer(String name) {
		return this.jdbc.sql("SELECT " + MANUFACTURER_COLUMNS + " FROM aircraft_manufacturers WHERE name = :name")
				.param("name", NaturalKey.name(name)).query(JdbcAircraftRepository::manufacturer).optional();
	}

	@Override
	public RepositoryPage<AircraftManufacturer> findManufacturers(RepositoryPageRequest page) {
		return catalogPage("aircraft_manufacturers", MANUFACTURER_COLUMNS, MANUFACTURER_SORTS, "name", Map.of(), page,
				JdbcAircraftRepository::manufacturer);
	}

	@Override
	public AircraftModel insertModel(AircraftModel model) {
		return writeModel(
				"""
						INSERT INTO aircraft_models (manufacturer_name, model_name, aircraft_category_code, icao_type_code, is_active)
						VALUES (:manufacturer, :model, :category, :icao, :active)
						""",
				model);
	}

	@Override
	public AircraftModel updateModel(AircraftModel model) {
		return writeModel(
				"""
						UPDATE aircraft_models SET aircraft_category_code = :category, icao_type_code = :icao, is_active = :active
						WHERE manufacturer_name = :manufacturer AND model_name = :model
						""",
				model);
	}

	private AircraftModel writeModel(String statement, AircraftModel model) {
		return this.failures.translate(() -> this.jdbc.sql(statement + " RETURNING " + MODEL_COLUMNS)
				.param("manufacturer", model.key().manufacturerName()).param("model", model.key().modelName())
				.param("category", model.aircraftCategoryCode()).param("icao", model.icaoTypeCode())
				.param("active", model.active()).query(JdbcAircraftRepository::aircraftModel).single());
	}

	@Override
	public Optional<AircraftModel> findModel(AircraftModelKey key) {
		return modelQuery(key, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<AircraftModel> lockModel(AircraftModelKey key) {
		return this.failures.translate(() -> modelQuery(key, true));
	}

	private Optional<AircraftModel> modelQuery(AircraftModelKey key, boolean lock) {
		return this.jdbc
				.sql("SELECT " + MODEL_COLUMNS
						+ " FROM aircraft_models WHERE manufacturer_name = :manufacturer AND model_name = :model"
						+ (lock ? " FOR UPDATE" : ""))
				.param("manufacturer", key.manufacturerName()).param("model", key.modelName())
				.query(JdbcAircraftRepository::aircraftModel).optional();
	}

	@Override
	public RepositoryPage<AircraftModel> findModels(AircraftModelFilter filter, RepositoryPageRequest page) {
		Map<String, Object> filters = activeFilter(filter.active());
		if (filter.manufacturerName() != null) {
			filters.put("manufacturer_name", filter.manufacturerName());
		}
		return catalogPage("aircraft_models", MODEL_COLUMNS, MODEL_SORTS, "manufacturer_name, model_name", filters,
				page, JdbcAircraftRepository::aircraftModel);
	}

	private static Map<String, Object> activeFilter(Boolean active) {
		Map<String, Object> filters = new LinkedHashMap<>();
		if (active != null) {
			filters.put("is_active", active);
		}
		return filters;
	}

	@Override
	public List<AircraftModel> findModelsByCategory(String categoryCode) {
		return this.jdbc.sql("SELECT " + MODEL_COLUMNS
				+ " FROM aircraft_models WHERE aircraft_category_code = :category ORDER BY manufacturer_name, model_name")
				.param("category", NaturalKey.code(categoryCode)).query(JdbcAircraftRepository::aircraftModel).list();
	}

	@Override
	public Aircraft saveAircraft(Aircraft aircraft) {
		return this.failures.translate(() -> this.jdbc
				.sql("""
						INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
						    fuel_type_code, owner_customer_id, operator_customer_id, notes, is_active)
						VALUES (:tail, :manufacturer, :model, :operation, :fuel, :owner, :operator, :notes, :active)
						ON CONFLICT (tail_number) DO UPDATE SET manufacturer_name = EXCLUDED.manufacturer_name,
						    model_name = EXCLUDED.model_name, aircraft_operation_type_code = EXCLUDED.aircraft_operation_type_code,
						    fuel_type_code = EXCLUDED.fuel_type_code, owner_customer_id = EXCLUDED.owner_customer_id,
						    operator_customer_id = EXCLUDED.operator_customer_id, notes = EXCLUDED.notes,
						    is_active = EXCLUDED.is_active RETURNING %s
						"""
						.formatted(AIRCRAFT_COLUMNS))
				.param("tail", aircraft.tailNumber()).param("manufacturer", aircraft.modelKey().manufacturerName())
				.param("model", aircraft.modelKey().modelName()).param("operation", aircraft.operationTypeCode())
				.param("fuel", aircraft.fuelTypeCode()).param("owner", aircraft.ownerCustomerId())
				.param("operator", aircraft.operatorCustomerId()).param("notes", aircraft.notes())
				.param("active", aircraft.active()).query(JdbcAircraftRepository::aircraft).single());
	}

	@Override
	public Aircraft insertAircraft(Aircraft aircraft) {
		return writeAircraft("""
				INSERT INTO aircraft (tail_number, manufacturer_name, model_name, aircraft_operation_type_code,
				    fuel_type_code, owner_customer_id, operator_customer_id, notes, is_active)
				VALUES (:tail, :manufacturer, :model, :operation, :fuel, :owner, :operator, :notes, :active)
				""", aircraft);
	}

	@Override
	public Aircraft updateAircraft(Aircraft aircraft) {
		return writeAircraft("""
				UPDATE aircraft SET manufacturer_name = :manufacturer, model_name = :model,
				    aircraft_operation_type_code = :operation, fuel_type_code = :fuel, owner_customer_id = :owner,
				    operator_customer_id = :operator, notes = :notes, is_active = :active
				WHERE tail_number = :tail
				""", aircraft);
	}

	private Aircraft writeAircraft(String statement, Aircraft aircraft) {
		return this.failures.translate(() -> this.jdbc.sql(statement + " RETURNING " + AIRCRAFT_COLUMNS)
				.param("tail", aircraft.tailNumber()).param("manufacturer", aircraft.modelKey().manufacturerName())
				.param("model", aircraft.modelKey().modelName()).param("operation", aircraft.operationTypeCode())
				.param("fuel", aircraft.fuelTypeCode()).param("owner", aircraft.ownerCustomerId())
				.param("operator", aircraft.operatorCustomerId()).param("notes", aircraft.notes())
				.param("active", aircraft.active()).query(JdbcAircraftRepository::aircraft).single());
	}

	@Override
	public Optional<Aircraft> findAircraft(String tailNumber) {
		return aircraftQuery(tailNumber, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Aircraft> lockAircraft(String tailNumber) {
		return this.failures.translate(() -> aircraftQuery(tailNumber, true));
	}

	private Optional<Aircraft> aircraftQuery(String tailNumber, boolean lock) {
		return this.jdbc
				.sql("SELECT " + AIRCRAFT_COLUMNS + " FROM aircraft WHERE tail_number = :tail"
						+ (lock ? " FOR UPDATE" : ""))
				.param("tail", NaturalKey.identifier(tailNumber)).query(JdbcAircraftRepository::aircraft).optional();
	}

	@Override
	public RepositoryPage<Aircraft> findAircraft(AircraftFilter filter, RepositoryPageRequest page) {
		String order = SORTS.get(page.requireAllowedSort(SORTS.keySet()));
		Map<String, Object> params = new LinkedHashMap<>();
		List<String> predicates = new ArrayList<>();
		if (filter.active() != null) {
			predicates.add("a.is_active = :active");
			params.put("active", filter.active());
		}
		if (filter.operationTypeCode() != null) {
			predicates.add("a.aircraft_operation_type_code = :operation");
			params.put("operation", filter.operationTypeCode());
		}
		if (filter.categoryCode() != null) {
			predicates.add("m.aircraft_category_code = :category");
			params.put("category", filter.categoryCode());
		}
		if (filter.query() != null) {
			predicates.add(
					"(a.tail_number ILIKE :query OR a.manufacturer_name ILIKE :query OR a.model_name ILIKE :query)");
			params.put("query", "%" + filter.query() + "%");
		}
		String from = " FROM aircraft a JOIN aircraft_models m ON m.manufacturer_name = a.manufacturer_name AND m.model_name = a.model_name";
		String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
		long total = this.jdbc.sql("SELECT count(*)" + from + where).params(params).query(Long.class).single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT " + prefixedAircraftColumns() + from + where + " ORDER BY " + order + " "
				+ page.direction() + ", a.tail_number ASC LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(JdbcAircraftRepository::aircraft).list(),
				page.offset(), page.limit(), total);
	}

	private static String prefixedAircraftColumns() {
		return AIRCRAFT_COLUMNS.replaceAll("(^|, )([a-z_]+)", "$1a.$2");
	}

	private static AircraftCategory category(ResultSet row, int ignored) throws SQLException {
		return new AircraftCategory(row.getString("code"), row.getString("name"), row.getString("description"),
				JdbcRows.audit(row));
	}

	private static AircraftOperationType operationType(ResultSet row, int ignored) throws SQLException {
		return new AircraftOperationType(row.getString("code"), row.getString("name"), row.getString("description"),
				row.getBoolean("is_active"), JdbcRows.audit(row));
	}

	private static AircraftManufacturer manufacturer(ResultSet row, int ignored) throws SQLException {
		return new AircraftManufacturer(row.getString("name"), JdbcRows.audit(row));
	}

	private static AircraftModel aircraftModel(ResultSet row, int ignored) throws SQLException {
		return new AircraftModel(new AircraftModelKey(row.getString("manufacturer_name"), row.getString("model_name")),
				row.getString("aircraft_category_code"), row.getString("icao_type_code"), row.getBoolean("is_active"),
				JdbcRows.audit(row));
	}

	private static Aircraft aircraft(ResultSet row, int ignored) throws SQLException {
		return new Aircraft(row.getString("tail_number"),
				new AircraftModelKey(row.getString("manufacturer_name"), row.getString("model_name")),
				row.getString("aircraft_operation_type_code"), row.getString("fuel_type_code"),
				JdbcRows.nullableLong(row, "owner_customer_id"), JdbcRows.nullableLong(row, "operator_customer_id"),
				row.getString("notes"), row.getBoolean("is_active"), JdbcRows.audit(row));
	}

}
