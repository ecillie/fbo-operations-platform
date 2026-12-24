package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.identity.IdentityModels.ResolvedIdentity;
import com.ecillie.fbomanager.identity.IdentityService;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.workforce.WorkerAccessChanged;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceResourceAccess;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultIdentityService implements IdentityService {

	private static final String IDENTITY_TARGET = "WORKER_IDENTITY";
	private static final String SESSION_TARGET = "APPLICATION_SESSION";
	private static final String CONFLICT = "IDENTITY_CONFLICT";

	private static final int MAXIMUM_ISSUER_LENGTH = 2048;
	private static final int MAXIMUM_SUBJECT_LENGTH = 255;
	private static final int MAXIMUM_REASON_LENGTH = 500;

	private final IdentityRepository repository;
	private final WorkforceResourceAccess workers;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultIdentityService(IdentityRepository repository, WorkforceResourceAccess workers, AuditLog auditLog,
			Clock clock) {
		this.repository = repository;
		this.workers = workers;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional
	public IdentityLink link(String issuer, String subject, long workerId, String reason, ActorContext actor) {
		requireWrite(actor, AuditAction.IDENTITY_LINK);
		String statedReason = requireReason(reason);
		if (!isKey(issuer, MAXIMUM_ISSUER_LENGTH) || !isKey(subject, MAXIMUM_SUBJECT_LENGTH)) {
			throw new DomainValidationException("IDENTITY_INVALID",
					"An issuer and subject without surrounding whitespace are required.");
		}
		this.workers.lockActiveWorker(workerId);
		return DomainFailures.translate(CONFLICT, () -> {
			IdentityLink link = this.repository.insert(issuer, subject, workerId, actor.workerId());
			this.auditLog.record(actor, identityChanged(AuditAction.IDENTITY_LINK, link, "workerId",
					Long.toString(workerId), statedReason));
			return link;
		});
	}

	@Override
	@Transactional
	public IdentityLink disable(long workerIdentityId, String reason, ActorContext actor) {
		requireWrite(actor, AuditAction.IDENTITY_DISABLE);
		String statedReason = requireReason(reason);
		long workerId = this.repository.find(workerIdentityId)
				.orElseThrow(() -> new DomainNotFoundException("IDENTITY_NOT_FOUND", "The identity link was not found.",
						Map.of("workerIdentityId", Long.toString(workerIdentityId))))
				.workerId();
		// Waits for a sign-in that resolved this link, so its session is revoked too.
		this.workers.lockWorkerIfPresent(workerId);
		List<Long> administrators = this.workers.lockActiveAdministrators();
		return DomainFailures.translate(CONFLICT, () -> {
			Instant now = this.clock.instant();
			IdentityLink link = this.repository.disable(workerIdentityId, now, actor.workerId())
					.orElseThrow(() -> new DomainConflictException("IDENTITY_ALREADY_DISABLED",
							"The identity link is already disabled."));
			if (administrators.contains(workerId)) {
				requireAdministratorSignIn(administrators);
			}
			this.auditLog.record(actor, identityChanged(AuditAction.IDENTITY_DISABLE, link, "disabledAt",
					link.disabledAt().toString(), statedReason));
			this.repository.revokeSessions(workerId, now)
					.forEach(sessionId -> this.auditLog.record(actor, sessionRevoked(sessionId, now, statedReason)));
			return link;
		});
	}

	@Override
	@Transactional
	public Optional<ResolvedIdentity> resolve(String issuer, String subject) {
		if (!isKey(issuer, MAXIMUM_ISSUER_LENGTH) || !isKey(subject, MAXIMUM_SUBJECT_LENGTH)) {
			return Optional.empty();
		}
		Optional<Worker> worker = this.repository.findEnabled(issuer, subject)
				.flatMap(link -> this.workers.lockWorkerIfPresent(link.workerId())).filter(Worker::active);
		// The link may have been disabled while this waited for the worker lock.
		return worker.filter(found -> this.repository.findEnabled(issuer, subject).isPresent())
				.map(found -> new ResolvedIdentity(found.workerId(), found.roleName()));
	}

	@Override
	@Transactional
	public void recordAuthentication(String issuer, String subject) {
		DomainFailures.translate(CONFLICT, () -> {
			this.repository.recordAuthentication(issuer, subject, this.clock.instant());
			return null;
		});
	}

	/**
	 * Ends the sessions of a deactivated worker, and marks those of a worker whose
	 * role changed for rotation on their next use.
	 */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void applyWorkerAccessChange(WorkerAccessChanged event) {
		DomainFailures.translate(CONFLICT, () -> {
			// The saved worker is no longer among the administrators, so this refuses
			// only the removal of the last one able to sign in.
			if (event.administratorRemoved() && this.repository.hasEnabledLink(List.of(event.workerId()))) {
				requireAdministratorSignIn(this.workers.lockActiveAdministrators());
			}
			if (!event.active()) {
				Instant now = this.clock.instant();
				this.repository.revokeSessions(event.workerId(), now).forEach(sessionId -> this.auditLog
						.record(event.actor(), sessionRevoked(sessionId, now, "worker deactivated")));
			} else if (event.roleChanged()) {
				this.repository.requireSessionRotation(event.workerId());
			}
			return null;
		});
	}

	private void requireAdministratorSignIn(List<Long> administrators) {
		if (!this.repository.hasEnabledLink(administrators)) {
			throw new DomainConflictException("LAST_ADMINISTRATOR", "The last administrator cannot be removed.");
		}
	}

	// A denial omits the requested link: the caller may not write it.
	private void requireWrite(ActorContext actor, AuditAction action) {
		try {
			actor.require(Capability.SECURITY_WRITE);
		} catch (DomainAuthorizationException refusal) {
			this.auditLog.recordDenial(actor, new AuditEvent(action, AuditOutcome.DENIED, this.clock.instant(), null,
					null, null, IDENTITY_TARGET, null, null, List.of(), Map.of(), Map.of(), null, refusal.code()));
			throw refusal;
		}
	}

	private AuditEvent identityChanged(AuditAction action, IdentityLink link, String field, String value,
			String reason) {
		return new AuditEvent(action, AuditOutcome.SUCCESS, this.clock.instant(), null, link.issuer(), null,
				IDENTITY_TARGET, Long.toString(link.workerIdentityId()), null, List.of(field), Map.of(),
				Map.of(field, value), reason, null);
	}

	private static AuditEvent sessionRevoked(long sessionId, Instant at, String reason) {
		return new AuditEvent(AuditAction.SESSION_REVOKE, AuditOutcome.SUCCESS, at, null, null, null, SESSION_TARGET,
				Long.toString(sessionId), null, List.of(), Map.of(), Map.of(), reason, null);
	}

	// PostgreSQL text cannot hold the NUL character.
	private static boolean isKey(String value, int maximumLength) {
		return value != null && !value.isEmpty() && value.equals(value.strip())
				&& value.codePointCount(0, value.length()) <= maximumLength && value.indexOf('\0') < 0;
	}

	private static String requireReason(String reason) {
		String stripped = reason == null ? "" : reason.strip();
		if (stripped.isEmpty() || stripped.codePointCount(0, stripped.length()) > MAXIMUM_REASON_LENGTH
				|| stripped.indexOf('\0') >= 0) {
			throw new DomainValidationException("CHANGE_REASON_INVALID",
					"A reason of at most 500 characters is required for this change.");
		}
		return stripped;
	}
}
