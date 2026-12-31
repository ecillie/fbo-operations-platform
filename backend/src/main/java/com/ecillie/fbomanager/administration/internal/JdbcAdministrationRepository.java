package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAdministrationRepository implements AdministrationRepository {

	private static final Map<String, String> CUSTOMER_SORTS = Map.of("customerId", "customer_id", "name", "name",
			"createdAt", "created_at", "updatedAt", "updated_at");
	private static final String CUSTOMER_COLUMNS = "customer_id, name, phone, email, notes, is_active, created_at, updated_at";
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcAdministrationRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public Optional<AirportSettings> findAirportSettings() {
		return this.jdbc
				.sql("SELECT icao_code, name, iata_code, timezone, created_at, updated_at FROM airport_settings")
				.query(JdbcAdministrationRepository::airportSettings).optional();
	}

	// An advisory lock, because a row lock cannot cover the first save.
	@Override
	public void lockAirportSettings() {
		this.jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('airport_settings', 0))").query().listOfRows();
	}

	@Override
	public AirportSettings saveAirportSettings(AirportSettings settings) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO airport_settings (icao_code, name, iata_code, timezone)
				VALUES (:icao, :name, :iata, :timezone)
				ON CONFLICT (icao_code) DO UPDATE SET name = EXCLUDED.name, iata_code = EXCLUDED.iata_code,
				    timezone = EXCLUDED.timezone
				RETURNING icao_code, name, iata_code, timezone, created_at, updated_at
				""").param("icao", settings.icaoCode()).param("name", settings.name())
				.param("iata", settings.iataCode()).param("timezone", settings.timezone().getId())
				.query(JdbcAdministrationRepository::airportSettings).single());
	}

	@Override
	public Optional<Customer> findCustomer(long customerId) {
		return this.jdbc.sql("SELECT " + CUSTOMER_COLUMNS + " FROM customers WHERE customer_id = :id")
				.param("id", customerId).query(JdbcAdministrationRepository::customer).optional();
	}

	@Override
	public Optional<Customer> lockCustomer(long customerId) {
		return this.failures.translate(
				() -> this.jdbc.sql("SELECT " + CUSTOMER_COLUMNS + " FROM customers WHERE customer_id = :id FOR UPDATE")
						.param("id", customerId).query(JdbcAdministrationRepository::customer).optional());
	}

	@Override
	public RepositoryPage<Customer> findCustomers(CustomerFilter filter, RepositoryPageRequest page) {
		String order = CUSTOMER_SORTS.get(page.requireAllowedSort(CUSTOMER_SORTS.keySet()));
		Map<String, Object> params = new LinkedHashMap<>();
		ArrayList<String> predicates = new ArrayList<>();
		if (filter.active() != null) {
			predicates.add("is_active = :active");
			params.put("active", filter.active());
		}
		if (filter.nameContains() != null) {
			predicates.add("name ILIKE :name");
			params.put("name", "%" + filter.nameContains() + "%");
		}
		String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
		long total = this.jdbc.sql("SELECT count(*) FROM customers" + where).params(params).query(Long.class).single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT " + CUSTOMER_COLUMNS + " FROM customers" + where + " ORDER BY " + order + " "
				+ page.direction() + ", customer_id ASC LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(
				this.jdbc.sql(sql).params(params).query(JdbcAdministrationRepository::customer).list(), page.offset(),
				page.limit(), total);
	}

	@Override
	public List<CustomerSummary> findCustomerSummaries(Collection<Long> customerIds) {
		// An empty list would render as the invalid "IN ()".
		if (customerIds.isEmpty()) {
			return List.of();
		}
		return this.jdbc.sql("SELECT customer_id, name, is_active FROM customers WHERE customer_id IN (:ids)")
				.param("ids", customerIds).query((row, ignored) -> new CustomerSummary(row.getLong("customer_id"),
						row.getString("name"), row.getBoolean("is_active")))
				.list();
	}

	@Override
	public Customer saveCustomer(Customer customer) {
		return this.failures.translate(() -> {
			JdbcClient.StatementSpec statement;
			if (customer.customerId() == null) {
				statement = this.jdbc.sql("""
						INSERT INTO customers (name, phone, email, notes, is_active)
						VALUES (:name, :phone, :email, :notes, :active)
						RETURNING %s
						""".formatted(CUSTOMER_COLUMNS));
			} else {
				statement = this.jdbc.sql("""
						UPDATE customers SET name = :name, phone = :phone, email = :email, notes = :notes,
						    is_active = :active WHERE customer_id = :id RETURNING %s
						""".formatted(CUSTOMER_COLUMNS)).param("id", customer.customerId());
			}
			return statement.param("name", customer.name()).param("phone", customer.phone())
					.param("email", customer.email()).param("notes", customer.notes())
					.param("active", customer.active()).query(JdbcAdministrationRepository::customer).optional()
					.orElseThrow(() -> new IllegalArgumentException("customer does not exist"));
		});
	}

	private static AirportSettings airportSettings(ResultSet row, int ignored) throws SQLException {
		return new AirportSettings(row.getString("icao_code"), row.getString("name"), row.getString("iata_code"),
				ZoneId.of(row.getString("timezone")), JdbcRows.audit(row));
	}

	private static Customer customer(ResultSet row, int ignored) throws SQLException {
		return new Customer(row.getLong("customer_id"), row.getString("name"), row.getString("phone"),
				row.getString("email"), row.getString("notes"), row.getBoolean("is_active"), JdbcRows.audit(row));
	}

}
