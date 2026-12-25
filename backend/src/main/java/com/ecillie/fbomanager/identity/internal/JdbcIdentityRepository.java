package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.persistence.JdbcRows;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcIdentityRepository implements IdentityRepository {

	private static final String COLUMNS = "worker_identity_id, worker_id, issuer, subject, disabled_at, last_authenticated_at, created_at, updated_at";

	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcIdentityRepository(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public IdentityLink insert(String issuer, String subject, long workerId, Long actingWorkerId) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO worker_identities (worker_id, issuer, subject, updated_by_worker_id)
				VALUES (:worker, :issuer, :subject, :actor) RETURNING %s
				""".formatted(COLUMNS)).param("worker", workerId).param("issuer", issuer).param("subject", subject)
				.param("actor", actingWorkerId).query(JdbcIdentityRepository::link).single());
	}

	@Override
	public Optional<IdentityLink> find(long workerIdentityId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM worker_identities WHERE worker_identity_id = :id")
				.param("id", workerIdentityId).query(JdbcIdentityRepository::link).optional();
	}

	@Override
	public Optional<IdentityLink> findEnabled(String issuer, String subject) {
		return this.jdbc.sql("SELECT " + COLUMNS
				+ " FROM worker_identities WHERE issuer = :issuer AND subject = :subject AND disabled_at IS NULL")
				.param("issuer", issuer).param("subject", subject).query(JdbcIdentityRepository::link).optional();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<IdentityLink> disable(long workerIdentityId, Instant at, Long actingWorkerId) {
		return this.failures.translate(() -> this.jdbc.sql("""
				UPDATE worker_identities SET disabled_at = :at, updated_by_worker_id = :actor
				WHERE worker_identity_id = :id AND disabled_at IS NULL RETURNING %s
				""".formatted(COLUMNS)).param("at", at.atOffset(ZoneOffset.UTC)).param("id", workerIdentityId)
				.param("actor", actingWorkerId).query(JdbcIdentityRepository::link).optional());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordAuthentication(String issuer, String subject, Instant at) {
		this.failures.translate(() -> this.jdbc.sql("""
				UPDATE worker_identities SET last_authenticated_at = :at
				WHERE issuer = :issuer AND subject = :subject AND disabled_at IS NULL
				""").param("at", at.atOffset(ZoneOffset.UTC)).param("issuer", issuer).param("subject", subject)
				.update());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public List<Long> revokeSessions(long workerId, Instant at) {
		return this.failures.translate(() -> this.jdbc.sql("""
				UPDATE application_sessions SET revoked_at = :at
				WHERE worker_id = :worker AND revoked_at IS NULL RETURNING application_session_id
				""").param("at", at.atOffset(ZoneOffset.UTC)).param("worker", workerId).query(Long.class).list()
				.stream().sorted().toList());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void requireSessionRotation(long workerId) {
		this.failures.translate(() -> this.jdbc.sql("""
				UPDATE application_sessions SET rotation_required = TRUE
				WHERE worker_id = :worker AND revoked_at IS NULL
				""").param("worker", workerId).update());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public long insertSession(long workerId, String sessionHash, String csrfHash, Instant at, Instant absoluteExpiry) {
		return this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO application_sessions (worker_id, session_hash, csrf_hash, issued_at, created_at,
				    last_used_at, absolute_expires_at)
				VALUES (:worker, :session, :csrf, :at, :at, :at, :expiry) RETURNING application_session_id
				""").param("worker", workerId).param("session", sessionHash).param("csrf", csrfHash)
				.param("at", at.atOffset(ZoneOffset.UTC)).param("expiry", absoluteExpiry.atOffset(ZoneOffset.UTC))
				.query(Long.class).single());
	}

	@Override
	public Optional<StoredSession> findSession(List<String> sessionHashes) {
		return this.jdbc.sql("""
				SELECT application_session_id, worker_id, issued_at, last_used_at, absolute_expires_at,
				    rotation_required
				FROM application_sessions WHERE session_hash IN (:hashes) AND revoked_at IS NULL
				""").param("hashes", sessionHashes).query(JdbcIdentityRepository::session).optional();
	}

	@Override
	public List<Long> liveSessions(long workerId, Instant at, Instant usedAfter) {
		return this.jdbc.sql("""
				SELECT application_session_id FROM application_sessions
				WHERE worker_id = :worker AND revoked_at IS NULL AND absolute_expires_at > :at
				    AND last_used_at > :usedAfter
				ORDER BY created_at, application_session_id
				""").param("worker", workerId).param("at", at.atOffset(ZoneOffset.UTC))
				.param("usedAfter", usedAfter.atOffset(ZoneOffset.UTC)).query(Long.class).list();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordSessionUse(long sessionId, Instant at) {
		this.failures.translate(() -> this.jdbc
				.sql("UPDATE application_sessions SET last_used_at = :at WHERE application_session_id = :id")
				.param("at", at.atOffset(ZoneOffset.UTC)).param("id", sessionId).update());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void rotateSession(long sessionId, String sessionHash, Instant at) {
		this.failures.translate(() -> this.jdbc.sql("""
				UPDATE application_sessions SET session_hash = :session, issued_at = :at, rotation_required = FALSE
				WHERE application_session_id = :id
				""").param("session", sessionHash).param("at", at.atOffset(ZoneOffset.UTC)).param("id", sessionId)
				.update());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Long> revokeSession(long sessionId, Instant at) {
		return this.failures.translate(() -> this.jdbc.sql("""
				UPDATE application_sessions SET revoked_at = :at
				WHERE application_session_id = :id AND revoked_at IS NULL RETURNING worker_id
				""").param("at", at.atOffset(ZoneOffset.UTC)).param("id", sessionId).query(Long.class).optional());
	}

	@Override
	public Optional<Long> findSessionWorker(long sessionId) {
		return this.jdbc.sql("""
				SELECT worker_id FROM application_sessions
				WHERE application_session_id = :id AND revoked_at IS NULL
				""").param("id", sessionId).query(Long.class).optional();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockAdministratorBootstrap() {
		this.failures.translate(
				() -> this.jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('administrator_bootstrap', 0))")
						.query().listOfRows());
	}

	@Override
	public boolean hasEnabledLink() {
		return this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM worker_identities WHERE disabled_at IS NULL)")
				.query(Boolean.class).single();
	}

	@Override
	public boolean hasEnabledLink(List<Long> workerIds) {
		return this.jdbc.sql(
				"SELECT EXISTS (SELECT 1 FROM worker_identities WHERE worker_id IN (:workers) AND disabled_at IS NULL)")
				.param("workers", workerIds).query(Boolean.class).single();
	}

	private static StoredSession session(ResultSet row, int ignored) throws SQLException {
		return new StoredSession(row.getLong("application_session_id"), row.getLong("worker_id"),
				JdbcRows.instant(row, "issued_at"), JdbcRows.instant(row, "last_used_at"),
				JdbcRows.instant(row, "absolute_expires_at"), row.getBoolean("rotation_required"));
	}

	private static IdentityLink link(ResultSet row, int ignored) throws SQLException {
		return new IdentityLink(row.getLong("worker_identity_id"), row.getLong("worker_id"), row.getString("issuer"),
				row.getString("subject"), JdbcRows.instant(row, "disabled_at"),
				JdbcRows.instant(row, "last_authenticated_at"), JdbcRows.audit(row));
	}
}
