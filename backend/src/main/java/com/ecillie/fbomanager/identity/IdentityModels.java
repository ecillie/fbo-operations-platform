package com.ecillie.fbomanager.identity;

import com.ecillie.fbomanager.shared.AuditMetadata;
import java.time.Instant;

public final class IdentityModels {

	private IdentityModels() {
	}

	/** A provider subject linked to a worker. */
	public record IdentityLink(long workerIdentityId, long workerId, String issuer, String subject, Instant disabledAt,
			Instant lastAuthenticatedAt, AuditMetadata audit) {
	}

	/** The worker an enabled identity link signs in. */
	public record ResolvedIdentity(long workerId, String roleName) {
	}
}
