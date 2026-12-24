package com.ecillie.fbomanager.audit.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditOutcome;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Records each migration as an audit event, under the migration account.
 *
 * <p>
 * Flyway runs both per-migration callbacks inside the migration's transaction.
 * A success event is written there, so that it commits or rolls back with the
 * migration. A failure event needs its own connection, because that transaction
 * is about to roll back.
 */
@Component
class MigrationAuditCallback implements Callback {

	/** The migration that creates {@code audit_events}. */
	private static final MigrationVersion FIRST_AUDITED = MigrationVersion.fromVersion("5");

	private static final String TARGET_TYPE = "SCHEMA_MIGRATION";

	// The longest target ID that audit_events holds.
	private static final int TARGET_ID_LENGTH = 200;

	private static final String FAILED = "MIGRATION_FAILED";

	private static final Logger LOG = LoggerFactory.getLogger(MigrationAuditCallback.class);

	private final Clock clock;

	MigrationAuditCallback(Clock clock) {
		this.clock = clock;
	}

	@Override
	public boolean supports(Event event, Context context) {
		return event == Event.AFTER_EACH_MIGRATE || event == Event.AFTER_EACH_MIGRATE_ERROR;
	}

	@Override
	public boolean canHandleInTransaction(Event event, Context context) {
		return true;
	}

	@Override
	public String getCallbackName() {
		return "migrationAudit";
	}

	@Override
	public void handle(Event event, Context context) {
		MigrationInfo migration = context.getMigrationInfo();
		MigrationVersion version = migration.getVersion();
		if (version != null && version.compareTo(FIRST_AUDITED) < 0) {
			return;
		}
		String targetId = version != null ? version.getVersion() : abbreviate(migration.getDescription());
		if (event == Event.AFTER_EACH_MIGRATE) {
			recordSuccess(context.getConnection(), targetId);
		} else {
			recordFailure(context, targetId);
		}
	}

	// Throwing fails the run. The cause is left out: its message can carry SQL
	// values.
	private void recordSuccess(Connection migrationConnection, String targetId) {
		try {
			insert(migrationConnection, targetId, AuditOutcome.SUCCESS, null);
		} catch (SQLException failure) {
			throw new FlywayException("The audit event for migration " + targetId + " could not be stored (SQLSTATE "
					+ failure.getSQLState() + ")");
		}
	}

	// Never throws, so that the migration's own failure is what Flyway reports.
	private void recordFailure(Context context, String targetId) {
		try (Connection connection = context.getConfiguration().getDataSource().getConnection()) {
			connection.setAutoCommit(false);
			// An error that Flyway raises itself leaves the failed migration holding its
			// locks until this callback returns.
			try (Statement statement = connection.createStatement()) {
				statement.execute("SET LOCAL lock_timeout = '3s'");
			}
			insert(connection, targetId, AuditOutcome.FAILURE, FAILED);
			connection.commit();
		} catch (SQLException failure) {
			LOG.atError().addKeyValue("migration", targetId).addKeyValue("sqlState", failure.getSQLState())
					.log("The audit event for a failed migration could not be stored");
		}
	}

	private void insert(Connection connection, String targetId, AuditOutcome outcome, String errorCode)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				INSERT INTO public.audit_events (occurred_at, category, action, outcome, actor_subject,
				    target_type, target_id, error_code)
				VALUES (?, ?, ?, ?, 'migration:' || session_user, ?, ?, ?)
				""")) {
			statement.setObject(1, this.clock.instant().atOffset(ZoneOffset.UTC));
			statement.setString(2, AuditAction.MIGRATION_APPLY.category().name());
			statement.setString(3, AuditAction.MIGRATION_APPLY.name());
			statement.setString(4, outcome.code());
			statement.setString(5, TARGET_TYPE);
			statement.setString(6, targetId);
			statement.setString(7, errorCode);
			statement.executeUpdate();
		}
	}

	private static String abbreviate(String description) {
		return description.substring(0, Math.min(description.length(), TARGET_ID_LENGTH)).strip();
	}
}
