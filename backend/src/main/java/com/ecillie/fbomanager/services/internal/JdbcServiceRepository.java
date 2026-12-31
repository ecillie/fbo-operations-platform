package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcServiceRepository implements ServiceRepository {

	private static final String REQUEST_COLUMNS = "service_request_id, aircraft_visit_id, service_type_code, fuel_type_code, status, requested_quantity, quantity_unit, notes, completed_at, created_at, updated_at";
	private static final Map<String, String> SORTS = Map.of("serviceRequestId", "sr.service_request_id",
			"aircraftVisitId", "sr.aircraft_visit_id", "status", "sr.status", "serviceTypeCode", "sr.service_type_code",
			"createdAt", "sr.created_at", "completedAt", "sr.completed_at");
	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcServiceRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	public Optional<ServiceType> findType(String code) {
		return this.jdbc.sql("""
				SELECT code, name, is_fuel_service, default_unit, is_active, created_at, updated_at
				FROM service_types WHERE code = :code
				""").param("code", NaturalKey.code(code))
				.query((row, ignored) -> new ServiceType(row.getString("code"), row.getString("name"),
						row.getBoolean("is_fuel_service"), row.getString("default_unit"), row.getBoolean("is_active"),
						JdbcRows.audit(row)))
				.optional();
	}

	@Override
	public Optional<Boolean> findFuelTypeActive(String code) {
		return this.jdbc.sql("SELECT is_active FROM fuel_types WHERE code = :code").param("code", NaturalKey.code(code))
				.query(Boolean.class).optional();
	}

	@Override
	public Optional<String> findAircraftFuelType(long visitId) {
		return this.jdbc.sql("""
				SELECT a.fuel_type_code
				FROM aircraft_visits v JOIN aircraft a ON a.tail_number = v.tail_number
				WHERE v.visit_id = :visit
				""").param("visit", visitId).query(String.class).optional();
	}

	@Override
	public boolean visitExists(long visitId) {
		return this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM aircraft_visits WHERE visit_id = :visit)")
				.param("visit", visitId).query(Boolean.class).single();
	}

	@Override
	public ServiceRequest saveRequest(ServiceRequest request) {
		return this.failures.translate(() -> {
			JdbcClient.StatementSpec statement;
			if (request.serviceRequestId() == null) {
				statement = this.jdbc.sql("""
						INSERT INTO service_requests (aircraft_visit_id, service_type_code, fuel_type_code, status,
						    requested_quantity, quantity_unit, notes, completed_at)
						VALUES (:visit, :type, :fuel, CAST(:status AS service_request_status), :quantity, :unit, :notes,
						    :completed) RETURNING %s
						""".formatted(REQUEST_COLUMNS));
			} else {
				statement = this.jdbc.sql("""
						UPDATE service_requests SET aircraft_visit_id = :visit, service_type_code = :type,
						    fuel_type_code = :fuel, status = CAST(:status AS service_request_status),
						    requested_quantity = :quantity, quantity_unit = :unit, notes = :notes,
						    completed_at = :completed WHERE service_request_id = :id RETURNING %s
						""".formatted(REQUEST_COLUMNS)).param("id", request.serviceRequestId());
			}
			return statement.param("visit", request.aircraftVisitId()).param("type", request.serviceTypeCode())
					.param("fuel", request.fuelTypeCode()).param("status", request.status().name())
					.param("quantity", decimal(request.requestedQuantity())).param("unit", request.quantityUnit())
					.param("notes", request.notes()).param("completed", timestamp(request.completedAt()))
					.query(JdbcServiceRepository::request).optional()
					.orElseThrow(() -> new IllegalArgumentException("service request does not exist"));
		});
	}

	@Override
	public Optional<ServiceRequest> findRequest(long serviceRequestId) {
		return requestQuery(serviceRequestId, false);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ServiceRequest> lockRequest(long serviceRequestId) {
		return this.failures.translate(() -> requestQuery(serviceRequestId, true));
	}

	@Override
	public boolean hasRecordedFuel(long serviceRequestId) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM fuel_inventory_transactions WHERE service_request_id = :id)
				""").param("id", serviceRequestId).query(Boolean.class).single();
	}

	private Optional<ServiceRequest> requestQuery(long id, boolean lock) {
		return this.jdbc.sql("SELECT " + REQUEST_COLUMNS + " FROM service_requests WHERE service_request_id = :id"
				+ (lock ? " FOR UPDATE" : "")).param("id", id).query(JdbcServiceRepository::request).optional();
	}

	@Override
	public RepositoryPage<QueuedServiceRequest> findRequests(ServiceRequestFilter filter, RepositoryPageRequest page) {
		String order = SORTS.get(page.requireAllowedSort(SORTS.keySet()));
		Map<String, Object> params = new LinkedHashMap<>();
		List<String> predicates = new ArrayList<>();
		if (filter.aircraftVisitId() != null) {
			predicates.add("sr.aircraft_visit_id = :visit");
			params.put("visit", filter.aircraftVisitId());
		}
		if (!filter.statuses().isEmpty()) {
			predicates.add("sr.status::text IN (:statuses)");
			params.put("statuses", filter.statuses().stream().map(Enum::name).toList());
		}
		if (filter.serviceTypeCode() != null) {
			predicates.add("sr.service_type_code = :type");
			params.put("type", filter.serviceTypeCode());
		}
		String where = predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
		long total = this.jdbc.sql("SELECT count(*) FROM service_requests sr" + where).params(params).query(Long.class)
				.single();
		params.put("limit", page.limit());
		params.put("offset", page.offset());
		String sql = "SELECT sr." + REQUEST_COLUMNS.replace(", ", ", sr.")
				+ ", v.tail_number, v.status AS visit_status, v.parking_spot_code"
				+ " FROM service_requests sr JOIN aircraft_visits v ON v.visit_id = sr.aircraft_visit_id" + where
				+ " ORDER BY " + order + " " + page.direction()
				+ ", sr.service_request_id ASC LIMIT :limit OFFSET :offset";
		return new RepositoryPage<>(this.jdbc.sql(sql).params(params).query(JdbcServiceRepository::queued).list(),
				page.offset(), page.limit(), total);
	}

	private static QueuedServiceRequest queued(ResultSet row, int index) throws SQLException {
		return new QueuedServiceRequest(request(row, index), row.getString("tail_number"),
				VisitStatus.valueOf(row.getString("visit_status")), row.getString("parking_spot_code"));
	}

	private static ServiceRequest request(ResultSet row, int ignored) throws SQLException {
		return new ServiceRequest(row.getLong("service_request_id"), row.getLong("aircraft_visit_id"),
				row.getString("service_type_code"), row.getString("fuel_type_code"),
				ServiceRequestStatus.valueOf(row.getString("status")), JdbcRows.quantity(row, "requested_quantity"),
				row.getString("quantity_unit"), row.getString("notes"), JdbcRows.instant(row, "completed_at"),
				JdbcRows.audit(row));
	}

	private static java.math.BigDecimal decimal(FixedPrecisionQuantity quantity) {
		return quantity == null ? null : quantity.toBigDecimal();
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value == null ? null : value.atOffset(ZoneOffset.UTC);
	}

}
