package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface IdentityRepository {

	/**
	 * @param actingWorkerId
	 *            the worker making the change, or null when no worker is
	 */
	IdentityLink insert(String issuer, String subject, long workerId, Long actingWorkerId);

	Optional<IdentityLink> find(long workerIdentityId);

	Optional<IdentityLink> findEnabled(String issuer, String subject);

	/**
	 * Empty when the link is already disabled.
	 *
	 * @param actingWorkerId
	 *            as for {@link #insert}
	 */
	Optional<IdentityLink> disable(long workerIdentityId, Instant at, Long actingWorkerId);

	void recordAuthentication(String issuer, String subject, Instant at);

	/** Returns the IDs of the sessions this call revoked, in ascending order. */
	List<Long> revokeSessions(long workerId, Instant at);

	/**
	 * Marks the worker's unrevoked sessions to get a new value on their next use.
	 */
	void requireSessionRotation(long workerId);

	long insertSession(long workerId, String sessionHash, String csrfHash, Instant at, Instant absoluteExpiry);

	/** The unrevoked session stored under any of the hashes. */
	Optional<StoredSession> findSession(List<String> sessionHashes);

	/**
	 * The worker's unrevoked sessions that have not reached their absolute expiry
	 * and were used after {@code usedAfter}, oldest first.
	 */
	List<Long> liveSessions(long workerId, Instant at, Instant usedAfter);

	void recordSessionUse(long sessionId, Instant at);

	/** Replaces the session value and clears the rotation mark. */
	void rotateSession(long sessionId, String sessionHash, Instant at);

	/** The worker of the session, or empty when this call did not revoke it. */
	Optional<Long> revokeSession(long sessionId, Instant at);

	/** The worker of an unrevoked session. */
	Optional<Long> findSessionWorker(long sessionId);

	/**
	 * Waits for any other bootstrap, and holds the others off until the transaction
	 * ends.
	 */
	void lockAdministratorBootstrap();

	boolean hasEnabledLink();

	/** Whether any of the workers, at least one, has an enabled link. */
	boolean hasEnabledLink(List<Long> workerIds);

	record StoredSession(long sessionId, long workerId, Instant issuedAt, Instant lastUsedAt, Instant absoluteExpiresAt,
			boolean rotationRequired) {
	}
}
