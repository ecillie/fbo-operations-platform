package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.aircraft.AircraftResourceAccess;
import com.ecillie.fbomanager.aircraft.AircraftService;
import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultAircraftService implements AircraftService, AircraftResourceAccess {

	private static final String CATEGORY_TARGET = "AIRCRAFT_CATEGORY";

	private static final String OPERATION_TYPE_TARGET = "OPERATION_TYPE";

	private final AircraftRepository repository;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultAircraftService(AircraftRepository repository, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_CATEGORY_CREATE, targetType = CATEGORY_TARGET)
	@Transactional
	public AircraftCategory createCategory(AircraftCategory category, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftCategory saved = this.repository.insertCategory(category);
			record(actor, AuditAction.AIRCRAFT_CATEGORY_CREATE, CATEGORY_TARGET, saved.code(), Map.of(),
					auditValues(saved));
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_CATEGORY_UPDATE, targetType = CATEGORY_TARGET)
	@Transactional
	public AircraftCategory updateCategory(AircraftCategory category, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftCategory previous = this.repository.lockCategory(category.code())
					.orElseThrow(() -> categoryNotFound(category.code()));
			AircraftCategory saved = this.repository.updateCategory(category);
			record(actor, AuditAction.AIRCRAFT_CATEGORY_UPDATE, CATEGORY_TARGET, saved.code(), auditValues(previous),
					auditValues(saved));
			return saved;
		});
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftCategory category(String code, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findCategory(code).orElseThrow(() -> categoryNotFound(code));
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<AircraftCategory> categories(RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findCategories(page);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.OPERATION_TYPE_CREATE, targetType = OPERATION_TYPE_TARGET)
	@Transactional
	public AircraftOperationType createOperationType(AircraftOperationType operationType, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftOperationType saved = this.repository.insertOperationType(operationType);
			record(actor, AuditAction.OPERATION_TYPE_CREATE, OPERATION_TYPE_TARGET, saved.code(), Map.of(),
					auditValues(saved));
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.OPERATION_TYPE_UPDATE, targetType = OPERATION_TYPE_TARGET)
	@Transactional
	public AircraftOperationType updateOperationType(AircraftOperationType operationType, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeOperationType(operationType.code(), AuditAction.OPERATION_TYPE_UPDATE, actor,
				previous -> new AircraftOperationType(previous.code(), operationType.name(),
						operationType.description(), previous.active(), null));
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftOperationType operationType(String code, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findOperationType(code).orElseThrow(() -> operationTypeNotFound(code));
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<AircraftOperationType> operationTypes(AircraftOperationTypeFilter filter,
			RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findOperationTypes(filter, page);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.OPERATION_TYPE_DEACTIVATE, targetType = OPERATION_TYPE_TARGET)
	@Transactional
	public AircraftOperationType deactivateOperationType(String code, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeOperationType(code, AuditAction.OPERATION_TYPE_DEACTIVATE, actor,
				previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.OPERATION_TYPE_ACTIVATE, targetType = OPERATION_TYPE_TARGET)
	@Transactional
	public AircraftOperationType activateOperationType(String code, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeOperationType(code, AuditAction.OPERATION_TYPE_ACTIVATE, actor,
				previous -> withActive(previous, true));
	}

	@Override
	@Transactional
	public AircraftManufacturer saveManufacturer(AircraftManufacturer manufacturer, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> this.repository.saveManufacturer(manufacturer));
	}

	@Override
	@Transactional
	public AircraftModel saveModel(AircraftModel model, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> this.repository.saveModel(model));
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftModel model(AircraftModelKey key, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findModel(key).orElseThrow(
				() -> new DomainNotFoundException("AIRCRAFT_MODEL_NOT_FOUND", "The aircraft model was not found."));
	}

	@Override
	@Transactional(readOnly = true)
	public List<AircraftModel> modelsByCategory(String categoryCode, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findModelsByCategory(categoryCode);
	}

	@Override
	@Transactional
	public Aircraft saveAircraft(Aircraft aircraft, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> this.repository.saveAircraft(aircraft));
	}

	@Override
	@Transactional(readOnly = true)
	public Aircraft aircraft(String tailNumber, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return required(tailNumber, false);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<Aircraft> aircraft(AircraftFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findAircraft(filter, page);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Aircraft lockActiveAircraft(String tailNumber) {
		Aircraft aircraft = required(tailNumber, true);
		if (!aircraft.active()) {
			throw new DomainValidationException("AIRCRAFT_INACTIVE", "The aircraft is not active.",
					Map.of("tailNumber", aircraft.tailNumber()));
		}
		return aircraft;
	}

	private Aircraft required(String tailNumber, boolean lock) {
		return (lock ? this.repository.lockAircraft(tailNumber) : this.repository.findAircraft(tailNumber))
				.orElseThrow(() -> new DomainNotFoundException("AIRCRAFT_NOT_FOUND", "The aircraft was not found.",
						Map.of("tailNumber", tailNumber)));
	}

	private AircraftOperationType changeOperationType(String code, AuditAction action, ActorContext actor,
			UnaryOperator<AircraftOperationType> change) {
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftOperationType previous = this.repository.lockOperationType(code)
					.orElseThrow(() -> operationTypeNotFound(code));
			AircraftOperationType saved = this.repository.updateOperationType(change.apply(previous));
			record(actor, action, OPERATION_TYPE_TARGET, saved.code(), auditValues(previous), auditValues(saved));
			return saved;
		});
	}

	private static AircraftOperationType withActive(AircraftOperationType type, boolean active) {
		return new AircraftOperationType(type.code(), type.name(), type.description(), active, type.audit());
	}

	private static DomainNotFoundException categoryNotFound(String code) {
		return new DomainNotFoundException("AIRCRAFT_CATEGORY_NOT_FOUND", "The aircraft category was not found.",
				Map.of("code", NaturalKey.code(code)));
	}

	private static DomainNotFoundException operationTypeNotFound(String code) {
		return new DomainNotFoundException("OPERATION_TYPE_NOT_FOUND", "The operation type was not found.",
				Map.of("code", NaturalKey.code(code)));
	}

	private void record(ActorContext actor, AuditAction action, String targetType, String targetId,
			Map<String, String> previous, Map<String, String> current) {
		List<String> changed = current.keySet().stream()
				.filter(field -> !Objects.equals(previous.get(field), current.get(field))).toList();
		Map<String, String> before = new LinkedHashMap<>();
		Map<String, String> after = new LinkedHashMap<>();
		changed.forEach(field -> {
			if (!previous.isEmpty()) {
				before.put(field, previous.get(field));
			}
			after.put(field, current.get(field));
		});
		this.auditLog.record(actor, new AuditEvent(action, AuditOutcome.SUCCESS, this.clock.instant(), null, null, null,
				targetType, targetId, null, changed, before, after, null, null));
	}

	// Allowlists of the values an audit event may store.
	private static Map<String, String> auditValues(AircraftCategory category) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("code", category.code());
		values.put("name", category.name());
		values.put("description", category.description());
		return values;
	}

	private static Map<String, String> auditValues(AircraftOperationType type) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("code", type.code());
		values.put("name", type.name());
		values.put("description", type.description());
		values.put("active", Boolean.toString(type.active()));
		return values;
	}

}
