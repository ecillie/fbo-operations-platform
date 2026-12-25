package com.ecillie.fbomanager.identity;

import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.identity.IdentityModels.ResolvedIdentity;
import com.ecillie.fbomanager.shared.ActorContext;
import java.util.Optional;

/**
 * Links OIDC identities to workers. The issuer and subject are matched exactly
 * and are the only lookup key.
 */
public interface IdentityService {

	/**
	 * Links the identity to an active worker and records the change in the same
	 * transaction. A refused attempt is recorded too. An issuer and subject can be
	 * linked once, even after the link is disabled.
	 *
	 * @param reason
	 *            required, stored without leading or trailing whitespace, at most
	 *            500 characters
	 */
	IdentityLink link(String issuer, String subject, long workerId, String reason, ActorContext actor);

	/**
	 * Disables the link, revokes the worker's unrevoked sessions, and records each
	 * change in the same transaction. A refused attempt is recorded too. Disabling
	 * the only enabled link of the last active administrator able to sign in is
	 * refused.
	 *
	 * @param reason
	 *            required, with the same limits as for {@link #link}
	 */
	IdentityLink disable(long workerIdentityId, String reason, ActorContext actor);

	/**
	 * The worker behind an enabled link, if that worker is active. The worker stays
	 * locked until the surrounding transaction ends, so a caller that creates a
	 * session in that transaction cannot miss a concurrent {@link #disable}.
	 */
	Optional<ResolvedIdentity> resolve(String issuer, String subject);

	/** Sets the last-authenticated time of an enabled link. */
	void recordAuthentication(String issuer, String subject);
}
