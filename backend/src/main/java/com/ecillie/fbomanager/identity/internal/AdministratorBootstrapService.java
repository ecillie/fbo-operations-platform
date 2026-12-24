package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.identity.IdentityModels.IdentityLink;
import com.ecillie.fbomanager.identity.IdentityService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.workforce.WorkforceModels.Worker;
import com.ecillie.fbomanager.workforce.WorkforceModels.WorkerFilter;
import com.ecillie.fbomanager.workforce.WorkforceService;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates the first administrator, see section 9 of docs/security.md. */
@Service
@Profile("admin-bootstrap")
public class AdministratorBootstrapService {

	private static final String ROLE = "ADMINISTRATOR";
	private static final String REASON = "administrator bootstrap";

	private static final ActorContext ACTOR = new ActorContext("system:admin-bootstrap",
			Set.of(Capability.WORKFORCE_READ, Capability.WORKFORCE_WRITE, Capability.ADMINISTRATION_WRITE));

	private final IdentityRepository repository;
	private final IdentityService identities;
	private final WorkforceService workforce;
	private final AuditLog auditLog;
	private final Clock clock;

	public AdministratorBootstrapService(IdentityRepository repository, IdentityService identities,
			WorkforceService workforce, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.identities = identities;
		this.workforce = workforce;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * Creates the worker, identity link and audit events in one transaction.
	 * Refuses when an enabled link or an administrator, active or not, already
	 * exists.
	 */
	@Transactional
	public void bootstrap(String issuer, String subject, String firstName, String lastName, String email,
			String phone) {
		// Taken first, so that the checks see what an earlier run committed.
		this.repository.lockAdministratorBootstrap();
		if (this.repository.hasEnabledLink()) {
			throw new BootstrapRefusedException("BOOTSTRAP_IDENTITY_LINK_EXISTS",
					"An enabled identity link already exists");
		}
		WorkerFilter administrators = new WorkerFilter(null, ROLE, List.of(), null);
		RepositoryPageRequest first = new RepositoryPageRequest(0, 1, "workerId", RepositoryPageRequest.Direction.ASC);
		if (this.workforce.workers(administrators, first, ACTOR).total() > 0) {
			throw new BootstrapRefusedException("BOOTSTRAP_ADMINISTRATOR_EXISTS",
					"An administrator worker already exists");
		}
		Worker worker = this.workforce.saveWorker(new Worker(null, ROLE, firstName, lastName, phone, email, true, null),
				ACTOR);
		IdentityLink link = this.identities.link(issuer, subject, worker.workerId(), REASON, ACTOR);
		Map<String, String> created = Map.of("roleName", ROLE, "workerIdentityId",
				Long.toString(link.workerIdentityId()));
		this.auditLog.record(ACTOR,
				new AuditEvent(AuditAction.ADMINISTRATOR_BOOTSTRAP, AuditOutcome.SUCCESS, this.clock.instant(), null,
						issuer, null, "WORKER", Long.toString(worker.workerId()), null,
						List.of("roleName", "workerIdentityId"), Map.of(), created, REASON, null));
	}
}
