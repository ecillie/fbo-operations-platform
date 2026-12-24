package com.ecillie.fbomanager.workforce;

import com.ecillie.fbomanager.shared.ActorContext;

/**
 * Published synchronously, in the saving transaction, when a saved worker's
 * role or active state changes.
 */
public record WorkerAccessChanged(long workerId, boolean active, boolean roleChanged, ActorContext actor) {
}
