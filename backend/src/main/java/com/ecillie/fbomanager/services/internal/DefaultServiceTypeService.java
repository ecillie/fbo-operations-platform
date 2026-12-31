package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.services.ServiceTypeService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.StatedReason;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultServiceTypeService implements ServiceTypeService {

	private static final String TYPE_TARGET = "SERVICE_TYPE";

	private final ServiceTypeRepository repository;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultServiceTypeService(ServiceTypeRepository repository, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<ServiceType> types(Boolean active, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.SERVICES_READ);
		return this.repository.findTypes(active, page);
	}

	@Override
	@Transactional(readOnly = true)
	public ServiceType type(String code, ActorContext actor) {
		actor.require(Capability.SERVICES_READ);
		return this.repository.findType(code).orElseThrow(() -> typeNotFound(code));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_TYPE_CREATE, targetType = TYPE_TARGET)
	@Transactional
	public ServiceType createType(ServiceType type, ActorContext actor) {
		actor.require(Capability.SERVICES_WRITE);
		return DomainFailures.translate("SERVICE_TYPE_CONFLICT", () -> {
			ServiceType saved = this.repository.insertType(withActive(type, true));
			record(actor, AuditAction.SERVICE_TYPE_CREATE, saved.code(), Map.of(), auditValues(saved), null);
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_TYPE_UPDATE, targetType = TYPE_TARGET)
	@Transactional
	public ServiceType updateType(ServiceType type, ActorContext actor) {
		actor.require(Capability.SERVICES_WRITE);
		return change(type.code(), AuditAction.SERVICE_TYPE_UPDATE, null, actor, previous -> {
			if (previous.fuelService() != type.fuelService() && this.repository.isTypeUsed(previous.code())) {
				throw new DomainConflictException("SERVICE_TYPE_IN_USE",
						"The fuel flag of a service type with requests cannot change.",
						Map.of("code", previous.code()));
			}
			return new ServiceType(previous.code(), type.name(), type.fuelService(), type.defaultUnit(),
					previous.active(), previous.audit());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_TYPE_DEACTIVATE, targetType = TYPE_TARGET)
	@Transactional
	public ServiceType deactivateType(String code, String reason, ActorContext actor) {
		actor.require(Capability.SERVICES_WRITE);
		return change(code, AuditAction.SERVICE_TYPE_DEACTIVATE, StatedReason.optional(reason), actor,
				previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.SERVICE_TYPE_ACTIVATE, targetType = TYPE_TARGET)
	@Transactional
	public ServiceType activateType(String code, ActorContext actor) {
		actor.require(Capability.SERVICES_WRITE);
		return change(code, AuditAction.SERVICE_TYPE_ACTIVATE, null, actor, previous -> withActive(previous, true));
	}

	// A change that leaves the locked type as it is saves and records nothing.
	private ServiceType change(String code, AuditAction action, String reason, ActorContext actor,
			UnaryOperator<ServiceType> change) {
		return DomainFailures.translate("SERVICE_TYPE_CONFLICT", () -> {
			ServiceType previous = this.repository.lockType(code).orElseThrow(() -> typeNotFound(code));
			ServiceType next = change.apply(previous);
			if (next.equals(previous)) {
				return previous;
			}
			ServiceType saved = this.repository.updateType(next);
			record(actor, action, saved.code(), auditValues(previous), auditValues(saved), reason);
			return saved;
		});
	}

	private void record(ActorContext actor, AuditAction action, String code, Map<String, String> previous,
			Map<String, String> current, String reason) {
		this.auditLog.record(actor, AuditEvent.change(action, this.clock.instant(), TYPE_TARGET, code, previous,
				current, Set.of(), reason));
	}

	private static DomainNotFoundException typeNotFound(String code) {
		return new DomainNotFoundException("SERVICE_TYPE_NOT_FOUND", "The service type was not found.",
				Map.of("code", NaturalKey.code(code)));
	}

	private static ServiceType withActive(ServiceType type, boolean active) {
		return new ServiceType(type.code(), type.name(), type.fuelService(), type.defaultUnit(), active, type.audit());
	}

	// The allowlist of the values an audit event may store.
	private static Map<String, String> auditValues(ServiceType type) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("code", type.code());
		values.put("name", type.name());
		values.put("fuelService", Boolean.toString(type.fuelService()));
		values.put("defaultUnit", type.defaultUnit());
		values.put("active", Boolean.toString(type.active()));
		return values;
	}

}
