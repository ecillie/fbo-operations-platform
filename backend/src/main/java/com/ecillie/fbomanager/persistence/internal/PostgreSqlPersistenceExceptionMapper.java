package com.ecillie.fbomanager.persistence.internal;

import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.persistence.PersistenceFailure.Kind;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import org.postgresql.util.PSQLException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.stereotype.Component;

@Component
public class PostgreSqlPersistenceExceptionMapper implements PersistenceExceptionMapper {

	@Override
	public PersistenceFailure map(RuntimeException failure) {
		SQLException sqlFailure = findSqlFailure(failure);
		if (sqlFailure == null) {
			return new PersistenceFailure(
					failure instanceof CannotGetJdbcConnectionException ? Kind.DEPENDENCY_UNAVAILABLE : Kind.UNEXPECTED,
					null, failure);
		}
		if (sqlFailure instanceof SQLTransientConnectionException) {
			return new PersistenceFailure(Kind.DEPENDENCY_UNAVAILABLE, null, failure);
		}
		String sqlState = sqlFailure.getSQLState();
		String constraint = sqlFailure instanceof PSQLException postgres && postgres.getServerErrorMessage() != null
				? postgres.getServerErrorMessage().getConstraint()
				: null;
		return new PersistenceFailure(kind(sqlState), constraint, failure);
	}

	private static Kind kind(String sqlState) {
		if (sqlState == null) {
			return Kind.UNEXPECTED;
		}
		return switch (sqlState) {
			case "23505" -> Kind.UNIQUE_CONFLICT;
			case "23503" -> Kind.FOREIGN_KEY_CONFLICT;
			// P0001 is RAISE EXCEPTION without an ERRCODE: every such trigger in the
			// schema enforces an operational rule.
			case "23514", "23P01", "P0001" -> Kind.CHECK_VIOLATION;
			case "40001", "40P01", "55P03" -> Kind.CONCURRENCY_CONFLICT;
			case "57014" -> Kind.TIMEOUT;
			case "57P01", "57P02", "57P03" -> Kind.DEPENDENCY_UNAVAILABLE;
			default -> sqlState.startsWith("08") ? Kind.DEPENDENCY_UNAVAILABLE : Kind.UNEXPECTED;
		};
	}

	private static SQLException findSqlFailure(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof SQLException sqlException) {
				return sqlException;
			}
			current = current.getCause();
		}
		return null;
	}
}
