package com.ecillie.fbomanager.audit;

import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.ActorContext;

/** Writes audit events. */
public interface AuditLog {

	/**
	 * Records an event in the caller's transaction, so that it commits or rolls
	 * back with the change it describes. The actor subject and worker ID come from
	 * {@code actor} and the request ID from the current request, if there is one.
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException
	 *             if there is no surrounding transaction
	 * @throws PersistenceFailure
	 *             if the event cannot be stored; the transaction can then only roll
	 *             back
	 */
	void record(ActorContext actor, AuditEvent event);

	/**
	 * Records a refused attempt in a new transaction, so that it stays stored when
	 * the refused command rolls back. This is the approved exception to the rule
	 * that core workflows do not use {@code REQUIRES_NEW}; use it for denials only.
	 *
	 * <p>
	 * The caller waits a few seconds at most, including the wait for a database
	 * connection. It never throws when the event cannot be stored in that time: it
	 * logs an error and returns, so that the caller's refusal is what propagates.
	 */
	void recordDenial(ActorContext actor, AuditEvent event);
}
