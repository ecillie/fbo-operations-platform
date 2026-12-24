package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface IdentityRepository {

	IdentityLink insert(String issuer, String subject, long workerId);

	Optional<IdentityLink> find(long workerIdentityId);

	Optional<IdentityLink> findEnabled(String issuer, String subject);

	/** Empty when the link is already disabled. */
	Optional<IdentityLink> disable(long workerIdentityId, Instant at);

	void recordAuthentication(String issuer, String subject, Instant at);

	/** Returns the IDs of the sessions this call revoked, in ascending order. */
	List<Long> revokeSessions(long workerId, Instant at);
}
