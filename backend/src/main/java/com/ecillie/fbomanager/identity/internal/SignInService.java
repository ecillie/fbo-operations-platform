package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.identity.IdentityService;
import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.AuthenticationProperties;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Turns a subject the provider has authenticated into a session. */
@Service
@ConditionalOnWebApplication // AuthenticationProperties exists only there.
public class SignInService {

	private static final ActorContext UNKNOWN_ACTOR = new ActorContext("anonymous", Set.of());

	private final IdentityService identities;
	private final SessionService sessions;
	private final AuditLog auditLog;
	private final Clock clock;
	private final String issuer;

	public SignInService(IdentityService identities, SessionService sessions, AuditLog auditLog, Clock clock,
			AuthenticationProperties authentication) {
		this.identities = identities;
		this.sessions = sessions;
		this.auditLog = auditLog;
		this.clock = clock;
		this.issuer = authentication.oidc().issuer().toString();
	}

	/**
	 * Starts a session for the worker linked to the subject, and records the
	 * sign-in in the same transaction. Empty, with nothing recorded, when no active
	 * worker has an enabled link.
	 */
	@Transactional
	public Optional<CreatedSession> signIn(String subject, String sourceNetworkClass) {
		return this.identities.resolve(this.issuer, subject).map(identity -> {
			this.identities.recordAuthentication(this.issuer, subject);
			CreatedSession session = this.sessions.create(identity.workerId(), sourceNetworkClass);
			return DomainFailures.translate("IDENTITY_CONFLICT", () -> {
				this.auditLog.record(new ActorContext("worker:" + identity.workerId(), Set.of()),
						event(AuditOutcome.SUCCESS, identity.workerId(), subject, sourceNetworkClass, null));
				return session;
			});
		});
	}

	/**
	 * Records a failed sign-in in a transaction of its own. Never throws when the
	 * event cannot be stored.
	 *
	 * @param subject
	 *            null when the provider authenticated nobody
	 */
	public void recordFailure(String subject, String sourceNetworkClass, String errorCode) {
		this.auditLog.recordDenial(UNKNOWN_ACTOR,
				event(AuditOutcome.FAILURE, null, subject, sourceNetworkClass, errorCode));
	}

	private AuditEvent event(AuditOutcome outcome, Long workerId, String subject, String sourceNetworkClass,
			String errorCode) {
		String subjectHash = subject == null ? null : this.sessions.subjectHash(this.issuer, subject);
		return new AuditEvent(AuditAction.SIGN_IN, outcome, this.clock.instant(), workerId, this.issuer, subjectHash,
				null, null, sourceNetworkClass, List.of(), Map.of(), Map.of(), null, errorCode);
	}
}
