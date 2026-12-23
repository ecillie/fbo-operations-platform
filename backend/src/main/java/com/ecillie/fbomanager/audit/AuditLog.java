package com.ecillie.fbomanager.audit;

import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.ActorContext;

/** Writes audit events. */
public interface AuditLog {

	/**
	 * Records an event in the caller's transaction, so that it commits or rolls
	 * back with the change it describes. The actor subject comes from {@code actor}
	 * and the request ID from the current request, if there is one.
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException
	 *             if there is no surrounding transaction
	 * @throws PersistenceFailure
	 *             if the event cannot be stored; the transaction can then only roll
	 *             back
	 */
	void record(ActorContext actor, AuditEvent event);
}
