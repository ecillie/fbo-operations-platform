package com.ecillie.fbomanager.persistence;

import com.ecillie.fbomanager.shared.AuditMetadata;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;

/** Column readers shared by the JDBC repositories. */
public final class JdbcRows {

	private JdbcRows() {
	}

	public static AuditMetadata audit(ResultSet row) throws SQLException {
		return new AuditMetadata(instant(row, "created_at"), instant(row, "updated_at"));
	}

	public static Instant instant(ResultSet row, String column) throws SQLException {
		OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	public static Long nullableLong(ResultSet row, String column) throws SQLException {
		long value = row.getLong(column);
		return row.wasNull() ? null : value;
	}

	public static FixedPrecisionQuantity quantity(ResultSet row, String column) throws SQLException {
		BigDecimal value = row.getBigDecimal(column);
		return value == null ? null : FixedPrecisionQuantity.from(value);
	}
}
