package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.AuthenticationProperties;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The application's own sessions. A session value is random and only its keyed
 * hash is stored.
 *
 * <p>
 * Every change takes the worker lock before it touches a session row, so that
 * creation, rotation, revocation and deactivation of one worker run one at a
 * time.
 */
@Service
@ConditionalOnWebApplication // AuthenticationProperties exists only there.
public class SessionService {

	private static final Duration IDLE_TIMEOUT = Duration.ofHours(8);
	private static final Duration ABSOLUTE_LIFETIME = Duration.ofHours(12);
	private static final Duration ROTATION_AGE = Duration.ofHours(4);
	private static final Duration USE_RECORDING_INTERVAL = Duration.ofMinutes(5);
	private static final int MAXIMUM_LIVE_SESSIONS = 5;

	private static final int VALUE_BYTES = 32;
	// The unpadded base64 of VALUE_BYTES.
	private static final int VALUE_LENGTH = 43;
	private static final String HASH_ALGORITHM = "HmacSHA256";

	private static final String TARGET = "APPLICATION_SESSION";
	private static final String CONFLICT = "IDENTITY_CONFLICT";

	private final IdentityRepository repository;
	private final WorkforceResourceAccess workers;
	private final AuditLog auditLog;
	private final Clock clock;
	private final SecretKeySpec currentKey;
	// The current key, then the previous key if there is one.
	private final List<SecretKeySpec> acceptedKeys;
	private final SecureRandom random = new SecureRandom();

	public SessionService(IdentityRepository repository, WorkforceResourceAccess workers, AuditLog auditLog,
			Clock clock, AuthenticationProperties authentication) {
		this.repository = repository;
		this.workers = workers;
		this.auditLog = auditLog;
		this.clock = clock;
		this.currentKey = key(authentication.session().currentKey());
		String previous = authentication.session().previousKey();
		this.acceptedKeys = previous == null ? List.of(this.currentKey) : List.of(this.currentKey, key(previous));
	}

	/**
	 * Starts a session for an active worker, first revoking the oldest live one
	 * when the worker already has five.
	 *
	 * @param sourceNetworkClass
	 *            recorded on the audit events, may be null
	 */
	@Transactional
	public CreatedSession create(long workerId, String sourceNetworkClass) {
		this.workers.lockActiveWorker(workerId);
		Instant now = now();
		String value = newValue();
		return DomainFailures.translate(CONFLICT, () -> {
			List<Long> live = this.repository.liveSessions(workerId, now, now.minus(IDLE_TIMEOUT));
			live.stream().limit(Math.max(0, live.size() - MAXIMUM_LIVE_SESSIONS + 1))
					.forEach(oldest -> revokeAndRecord(oldest, now, "session limit", sourceNetworkClass));
			// The column is required but unused: csrfToken derives the token instead.
			long sessionId = this.repository.insertSession(workerId, hash("session", value, this.currentKey),
					hash("csrf", newValue(), this.currentKey), now, now.plus(ABSOLUTE_LIFETIME));
			record(AuditAction.SESSION_CREATE, workerId, sessionId, now, null, sourceNetworkClass);
			return new CreatedSession(sessionId, value);
		});
	}

	/**
	 * The session a value identifies, or empty when it must be refused. Records the
	 * use, and replaces a value that is due for rotation: the caller must then give
	 * the client {@link ActiveSession#newValue()}, because the old value no longer
	 * works.
	 */
	@Transactional
	public Optional<ActiveSession> check(String value, String sourceNetworkClass) {
		if (value == null || value.length() != VALUE_LENGTH) {
			return Optional.empty();
		}
		List<String> hashes = this.acceptedKeys.stream().map(key -> hash("session", value, key)).toList();
		Optional<Worker> worker = this.repository.findSession(hashes)
				.flatMap(found -> this.workers.lockWorkerIfPresent(found.workerId())).filter(Worker::active);
		if (worker.isEmpty()) {
			return Optional.empty();
		}
		Instant now = now();
		// Read again: the session may have changed while this waited for the lock.
		return this.repository.findSession(hashes)
				.filter(session -> now.isBefore(session.absoluteExpiresAt())
						&& now.isBefore(session.lastUsedAt().plus(IDLE_TIMEOUT)))
				.map(session -> DomainFailures.translate(CONFLICT, () -> {
					if (!now.isBefore(session.lastUsedAt().plus(USE_RECORDING_INTERVAL))) {
						this.repository.recordSessionUse(session.sessionId(), now);
					}
					String replacement = null;
					if (session.rotationRequired() || !now.isBefore(session.issuedAt().plus(ROTATION_AGE))) {
						replacement = newValue();
						this.repository.rotateSession(session.sessionId(),
								hash("session", replacement, this.currentKey), now);
						record(AuditAction.SESSION_ROTATE, session.workerId(), session.sessionId(), now, null,
								sourceNetworkClass);
					}
					String role = worker.get().roleName();
					return new ActiveSession(session.sessionId(), session.workerId(), role,
							this.workers.roleCapabilities(role), replacement);
				}));
	}

	/**
	 * Revokes a session at its worker's request. Takes the ID, not the value, which
	 * may have been rotated earlier in the same request.
	 *
	 * @return false when the session was already revoked
	 */
	@Transactional
	public boolean revoke(long sessionId, String sourceNetworkClass) {
		return this.repository.findSessionWorker(sessionId).map(workerId -> {
			this.workers.lockWorkerIfPresent(workerId);
			return DomainFailures.translate(CONFLICT,
					() -> revokeAndRecord(sessionId, now(), "logout", sourceNetworkClass));
		}).orElse(false);
	}

	/**
	 * Revokes the session its worker is using, and records the sign-out. Records
	 * nothing when the session was already revoked.
	 */
	@Transactional
	public void signOut(long sessionId, long workerId, String sourceNetworkClass) {
		if (revoke(sessionId, sourceNetworkClass)) {
			DomainFailures.translate(CONFLICT, () -> {
				record(AuditAction.SIGN_OUT, workerId, sessionId, now(), null, sourceNetworkClass);
				return null;
			});
		}
	}

	/**
	 * The CSRF token of a session value. It is derived, so it needs no storage and
	 * is the same in every tab until the value or the current key changes.
	 */
	public String csrfToken(String value) {
		return hash("csrf", value, this.currentKey);
	}

	/**
	 * Whether the token belongs to the session value, under the current or the
	 * previous key.
	 */
	boolean acceptsCsrfToken(String value, String token) {
		if (value == null || token == null) {
			return false;
		}
		byte[] presented = token.getBytes(StandardCharsets.UTF_8);
		return this.acceptedKeys.stream().anyMatch(
				key -> MessageDigest.isEqual(hash("csrf", value, key).getBytes(StandardCharsets.UTF_8), presented));
	}

	/**
	 * A one-way fingerprint of a provider subject, for audit events. It changes
	 * with the current key.
	 */
	public String subjectHash(String issuer, String subject) {
		// A URI holds no newline, so no other pair gives the same text.
		return hash("subject", issuer + "\n" + subject, this.currentKey);
	}

	private boolean revokeAndRecord(long sessionId, Instant at, String reason, String sourceNetworkClass) {
		Optional<Long> worker = this.repository.revokeSession(sessionId, at);
		worker.ifPresent(
				workerId -> record(AuditAction.SESSION_REVOKE, workerId, sessionId, at, reason, sourceNetworkClass));
		return worker.isPresent();
	}

	private void record(AuditAction action, long workerId, long sessionId, Instant at, String reason,
			String sourceNetworkClass) {
		this.auditLog.record(new ActorContext("worker:" + workerId, Set.of()),
				new AuditEvent(action, AuditOutcome.SUCCESS, at, workerId, null, null, TARGET, Long.toString(sessionId),
						sourceNetworkClass, List.of(), Map.of(), Map.of(), reason, null));
	}

	// The precision PostgreSQL stores, so that a stored time compares as written.
	private Instant now() {
		return this.clock.instant().truncatedTo(ChronoUnit.MICROS);
	}

	private String newValue() {
		byte[] bytes = new byte[VALUE_BYTES];
		this.random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static SecretKeySpec key(String base64) {
		return new SecretKeySpec(Base64.getDecoder().decode(base64), HASH_ALGORITHM);
	}

	// The purpose keeps a session hash from ever equalling a CSRF hash.
	private static String hash(String purpose, String value, SecretKeySpec key) {
		try {
			Mac mac = Mac.getInstance(HASH_ALGORITHM);
			mac.init(key);
			return HexFormat.of().formatHex(mac.doFinal((purpose + ":" + value).getBytes(StandardCharsets.UTF_8)));
		} catch (GeneralSecurityException exception) {
			throw new IllegalStateException("The session hash is unavailable", exception);
		}
	}

	/** A new session and the value the client presents for it. */
	public record CreatedSession(long sessionId, String value) {

		@Override
		public String toString() {
			return "CreatedSession[sessionId=" + this.sessionId + ", value=<redacted>]";
		}
	}

	/** An accepted session. {@code newValue} is null unless it was just rotated. */
	public record ActiveSession(long sessionId, long workerId, String roleName, Set<Capability> capabilities,
			String newValue) {

		@Override
		public String toString() {
			return "ActiveSession[sessionId=" + this.sessionId + ", workerId=" + this.workerId + ", roleName="
					+ this.roleName + ", newValue=" + (this.newValue == null ? "null" : "<redacted>") + "]";
		}
	}
}
