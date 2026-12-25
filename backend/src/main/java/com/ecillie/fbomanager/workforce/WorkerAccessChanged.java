package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.shared.ActorContext;

/**
 * Published synchronously, in the saving transaction, when a saved worker's
 * role or active state changes.
 *
 * @param administratorRemoved
 *            whether the worker was an active administrator and no longer is;
 *            the {@link WorkforceResourceAccess#lockActiveAdministrators() lock
 *            on the administrators} is then already held
 */
public record WorkerAccessChanged(long workerId, boolean active, boolean roleChanged, boolean administratorRemoved,
		ActorContext actor) {
}
