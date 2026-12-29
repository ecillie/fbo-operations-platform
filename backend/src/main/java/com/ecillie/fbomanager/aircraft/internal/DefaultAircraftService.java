package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftDetail;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFuelType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.aircraft.AircraftResourceAccess;
import com.ecillie.fbomanager.aircraft.AircraftService;
import com.ecillie.fbomanager.aircraft.FuelTypeLookup;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultAircraftService implements AircraftService, AircraftResourceAccess {

	private static final String CATEGORY_TARGET = "AIRCRAFT_CATEGORY";

	private static final String OPERATION_TYPE_TARGET = "OPERATION_TYPE";

	private static final String MANUFACTURER_TARGET = "AIRCRAFT_MANUFACTURER";

	private static final String MODEL_TARGET = "AIRCRAFT_MODEL";

	private static final String AIRCRAFT_TARGET = "AIRCRAFT";

	// Named as changed in audit events, but their values are never stored.
	private static final Set<String> UNSTORED_AUDIT_VALUES = Set.of("notes");

	// The database's format, which leaves nothing a URL path cannot carry.
	private static final Pattern TAIL_NUMBER = Pattern.compile("[A-Z0-9][A-Z0-9-]{1,11}");

	// These change or are rejected inside a URL path, where names are looked up.
	// "." and ".." as a whole name are path steps.
	private static final Pattern UNADDRESSABLE_NAME = Pattern
			.compile("[/;%\\\\\\p{Cc}\\p{Cs}\\u2028\\u2029]|^\\.\\.?$");

	private static final Pattern ICAO_TYPE_CODE = Pattern.compile("[A-Z0-9]{2,4}");

	// The longest target ID an audit event accepts.
	private static final int TARGET_ID_LIMIT = 200;

	private final AircraftRepository repository;
	private final AdministrationService administration;
	private final FuelTypeLookup fuelTypes;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultAircraftService(AircraftRepository repository, AdministrationService administration,
			FuelTypeLookup fuelTypes, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.administration = administration;
		this.fuelTypes = fuelTypes;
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
	@RefusalAuditedAs(action = AuditAction.MANUFACTURER_CREATE, targetType = MANUFACTURER_TARGET)
	@Transactional
	public AircraftManufacturer createManufacturer(AircraftManufacturer manufacturer, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		requireAddressable(manufacturer.name());
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftManufacturer saved = this.repository.insertManufacturer(manufacturer);
			record(actor, AuditAction.MANUFACTURER_CREATE, MANUFACTURER_TARGET, saved.name(), Map.of(),
					Map.of("name", saved.name()));
			return saved;
		});
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftManufacturer manufacturer(String name, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return requiredManufacturer(name);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<AircraftManufacturer> manufacturers(RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findManufacturers(page);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_MODEL_CREATE, targetType = MODEL_TARGET)
	@Transactional
	public AircraftModel createModel(AircraftModel model, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		requireAddressable(model.key().modelName());
		requireIcaoTypeCode(model.icaoTypeCode());
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			requiredManufacturer(model.key().manufacturerName());
			requireCategory(model.aircraftCategoryCode());
			AircraftModel saved = this.repository.insertModel(model);
			record(actor, AuditAction.AIRCRAFT_MODEL_CREATE, MODEL_TARGET, targetId(saved.key()), Map.of(),
					auditValues(saved));
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_MODEL_UPDATE, targetType = MODEL_TARGET)
	@Transactional
	public AircraftModel updateModel(AircraftModel model, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		requireIcaoTypeCode(model.icaoTypeCode());
		return changeModel(model.key(), AuditAction.AIRCRAFT_MODEL_UPDATE, actor, previous -> {
			requireCategory(model.aircraftCategoryCode());
			return new AircraftModel(previous.key(), model.aircraftCategoryCode(), model.icaoTypeCode(),
					previous.active(), null);
		});
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<AircraftModel> models(AircraftModelFilter filter, RepositoryPageRequest page,
			ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findModels(filter, page);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_MODEL_DEACTIVATE, targetType = MODEL_TARGET)
	@Transactional
	public AircraftModel deactivateModel(AircraftModelKey key, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeModel(key, AuditAction.AIRCRAFT_MODEL_DEACTIVATE, actor, previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_MODEL_ACTIVATE, targetType = MODEL_TARGET)
	@Transactional
	public AircraftModel activateModel(AircraftModelKey key, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeModel(key, AuditAction.AIRCRAFT_MODEL_ACTIVATE, actor, previous -> withActive(previous, true));
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftModel model(AircraftModelKey key, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findModel(key).orElseThrow(DefaultAircraftService::modelNotFound);
	}

	@Override
	@Transactional(readOnly = true)
	public List<AircraftModel> modelsByCategory(String categoryCode, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findModelsByCategory(categoryCode);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_CREATE, targetType = AIRCRAFT_TARGET)
	@Transactional
	public Aircraft createAircraft(Aircraft aircraft, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		requireTailNumber(aircraft.tailNumber());
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			requireUsableReferences(aircraft, null, actor);
			Aircraft saved = this.repository.insertAircraft(aircraft);
			record(actor, AuditAction.AIRCRAFT_CREATE, AIRCRAFT_TARGET, saved.tailNumber(), Map.of(),
					auditValues(saved));
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_UPDATE, targetType = AIRCRAFT_TARGET)
	@Transactional
	public Aircraft updateAircraft(Aircraft aircraft, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeAircraft(aircraft.tailNumber(), AuditAction.AIRCRAFT_UPDATE, actor, previous -> {
			requireUsableReferences(aircraft, previous, actor);
			return new Aircraft(previous.tailNumber(), aircraft.modelKey(), aircraft.operationTypeCode(),
					aircraft.fuelTypeCode(), aircraft.ownerCustomerId(), aircraft.operatorCustomerId(),
					aircraft.notes(), previous.active(), null);
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_DEACTIVATE, targetType = AIRCRAFT_TARGET)
	@Transactional
	public Aircraft deactivateAircraft(String tailNumber, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeAircraft(tailNumber, AuditAction.AIRCRAFT_DEACTIVATE, actor,
				previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.AIRCRAFT_ACTIVATE, targetType = AIRCRAFT_TARGET)
	@Transactional
	public Aircraft activateAircraft(String tailNumber, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_WRITE);
		return changeAircraft(tailNumber, AuditAction.AIRCRAFT_ACTIVATE, actor, previous -> withActive(previous, true));
	}

	@Override
	@Transactional(readOnly = true)
	public AircraftDetail aircraft(String tailNumber, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		Aircraft aircraft = required(tailNumber, false);
		AircraftModel model = this.repository.findModel(aircraft.modelKey()).orElseThrow();
		Map<Long, CustomerSummary> customers = customerSummaries(
				Stream.of(aircraft.ownerCustomerId(), aircraft.operatorCustomerId()), actor);
		return new AircraftDetail(aircraft, model,
				this.repository.findCategory(model.aircraftCategoryCode()).orElseThrow(),
				this.fuelTypes.findFuelType(aircraft.fuelTypeCode()).orElseThrow(),
				customers.get(aircraft.ownerCustomerId()), customers.get(aircraft.operatorCustomerId()));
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

	private Aircraft changeAircraft(String tailNumber, AuditAction action, ActorContext actor,
			UnaryOperator<Aircraft> change) {
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			Aircraft previous = required(tailNumber, true);
			Aircraft saved = this.repository.updateAircraft(change.apply(previous));
			record(actor, action, AIRCRAFT_TARGET, saved.tailNumber(), auditValues(previous), auditValues(saved));
			return saved;
		});
	}

	// Only a reference that is new or changed is checked, so an aircraft can still
	// be edited after something it already points at is deactivated.
	private void requireUsableReferences(Aircraft aircraft, Aircraft previous, ActorContext actor) {
		if (previous == null || !aircraft.modelKey().equals(previous.modelKey())) {
			requireActiveModel(aircraft.modelKey());
		}
		if (previous == null || !aircraft.operationTypeCode().equals(previous.operationTypeCode())) {
			requireActiveOperationType(aircraft.operationTypeCode());
		}
		if (previous == null || !aircraft.fuelTypeCode().equals(previous.fuelTypeCode())) {
			requireActiveFuelType(aircraft.fuelTypeCode());
		}
		Long owner = changedCustomer(aircraft.ownerCustomerId(), previous == null ? null : previous.ownerCustomerId());
		Long operator = changedCustomer(aircraft.operatorCustomerId(),
				previous == null ? null : previous.operatorCustomerId());
		Map<Long, CustomerSummary> customers = customerSummaries(Stream.of(owner, operator), actor);
		Stream.of(owner, operator).filter(Objects::nonNull).forEach(id -> requireActiveCustomer(id, customers.get(id)));
	}

	private void requireActiveModel(AircraftModelKey key) {
		if (!this.repository.findModel(key).orElseThrow(DefaultAircraftService::modelNotFound).active()) {
			throw new DomainValidationException("AIRCRAFT_MODEL_INACTIVE", "The aircraft model is not active.");
		}
	}

	private void requireActiveOperationType(String code) {
		if (!this.repository.findOperationType(code).orElseThrow(() -> operationTypeNotFound(code)).active()) {
			throw new DomainValidationException("OPERATION_TYPE_INACTIVE", "The operation type is not active.",
					Map.of("code", code));
		}
	}

	private void requireActiveFuelType(String code) {
		AircraftFuelType type = this.fuelTypes.findFuelType(code)
				.orElseThrow(() -> new DomainNotFoundException("FUEL_TYPE_NOT_FOUND", "The fuel type was not found.",
						Map.of("code", code)));
		if (!type.active()) {
			throw new DomainValidationException("FUEL_TYPE_INACTIVE", "The fuel type is not active.",
					Map.of("code", code));
		}
	}

	private static void requireActiveCustomer(long customerId, CustomerSummary customer) {
		if (customer == null) {
			throw new DomainNotFoundException("CUSTOMER_NOT_FOUND", "The customer was not found.",
					Map.of("customerId", Long.toString(customerId)));
		}
		if (!customer.active()) {
			throw new DomainValidationException("CUSTOMER_INACTIVE", "The customer is not active.",
					Map.of("customerId", Long.toString(customerId)));
		}
	}

	private static Long changedCustomer(Long customerId, Long previousId) {
		return Objects.equals(customerId, previousId) ? null : customerId;
	}

	// A mutable map, because absent owners and operators are looked up as null.
	private Map<Long, CustomerSummary> customerSummaries(Stream<Long> customerIds, ActorContext actor) {
		List<Long> ids = customerIds.filter(Objects::nonNull).distinct().toList();
		return ids.isEmpty() ? new HashMap<>() : new HashMap<>(this.administration.customerSummaries(ids, actor));
	}

	private static void requireTailNumber(String tailNumber) {
		if (!TAIL_NUMBER.matcher(tailNumber).matches()) {
			throw new DomainValidationException("AIRCRAFT_TAIL_NUMBER_INVALID",
					"A tail number is 2 to 12 letters, digits or hyphens and does not start with a hyphen.");
		}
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

	private AircraftModel changeModel(AircraftModelKey key, AuditAction action, ActorContext actor,
			UnaryOperator<AircraftModel> change) {
		return DomainFailures.translate("AIRCRAFT_CONFLICT", () -> {
			AircraftModel previous = this.repository.lockModel(key).orElseThrow(DefaultAircraftService::modelNotFound);
			AircraftModel saved = this.repository.updateModel(change.apply(previous));
			record(actor, action, MODEL_TARGET, targetId(saved.key()), auditValues(previous), auditValues(saved));
			return saved;
		});
	}

	private AircraftManufacturer requiredManufacturer(String name) {
		return this.repository.findManufacturer(name)
				.orElseThrow(() -> new DomainNotFoundException("AIRCRAFT_MANUFACTURER_NOT_FOUND",
						"The aircraft manufacturer was not found.", Map.of("name", NaturalKey.name(name))));
	}

	private void requireCategory(String code) {
		if (this.repository.findCategory(code).isEmpty()) {
			throw categoryNotFound(code);
		}
	}

	private static void requireAddressable(String name) {
		if (UNADDRESSABLE_NAME.matcher(name).find()) {
			throw new DomainValidationException("AIRCRAFT_NAME_INVALID",
					"A manufacturer or model name cannot be \".\" or \"..\", or contain \"/\", \";\", \"%\", a backslash or a control character.");
		}
	}

	private static void requireIcaoTypeCode(String code) {
		if (code != null && !ICAO_TYPE_CODE.matcher(code).matches()) {
			throw new DomainValidationException("ICAO_TYPE_CODE_INVALID",
					"An ICAO type code is 2 to 4 letters or digits.");
		}
	}

	// Names cannot contain "/", so it separates the two without ambiguity. Two
	// 120-character names overrun the limit and are cut.
	private static String targetId(AircraftModelKey key) {
		String id = key.manufacturerName() + "/" + key.modelName();
		if (id.codePointCount(0, id.length()) <= TARGET_ID_LIMIT) {
			return id;
		}
		return id.substring(0, id.offsetByCodePoints(0, TARGET_ID_LIMIT)).strip();
	}

	private static AircraftModel withActive(AircraftModel model, boolean active) {
		return new AircraftModel(model.key(), model.aircraftCategoryCode(), model.icaoTypeCode(), active,
				model.audit());
	}

	private static Aircraft withActive(Aircraft aircraft, boolean active) {
		return new Aircraft(aircraft.tailNumber(), aircraft.modelKey(), aircraft.operationTypeCode(),
				aircraft.fuelTypeCode(), aircraft.ownerCustomerId(), aircraft.operatorCustomerId(), aircraft.notes(),
				active, aircraft.audit());
	}

	private static AircraftOperationType withActive(AircraftOperationType type, boolean active) {
		return new AircraftOperationType(type.code(), type.name(), type.description(), active, type.audit());
	}

	private static DomainNotFoundException modelNotFound() {
		return new DomainNotFoundException("AIRCRAFT_MODEL_NOT_FOUND", "The aircraft model was not found.");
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
		changed.stream().filter(field -> !UNSTORED_AUDIT_VALUES.contains(field)).forEach(field -> {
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

	private static Map<String, String> auditValues(AircraftModel model) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("manufacturerName", model.key().manufacturerName());
		values.put("modelName", model.key().modelName());
		values.put("aircraftCategoryCode", model.aircraftCategoryCode());
		values.put("icaoTypeCode", model.icaoTypeCode());
		values.put("active", Boolean.toString(model.active()));
		return values;
	}

	private static Map<String, String> auditValues(Aircraft aircraft) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("tailNumber", aircraft.tailNumber());
		values.put("manufacturerName", aircraft.modelKey().manufacturerName());
		values.put("modelName", aircraft.modelKey().modelName());
		values.put("operationTypeCode", aircraft.operationTypeCode());
		values.put("fuelTypeCode", aircraft.fuelTypeCode());
		values.put("ownerCustomerId", Objects.toString(aircraft.ownerCustomerId(), null));
		values.put("operatorCustomerId", Objects.toString(aircraft.operatorCustomerId(), null));
		values.put("notes", aircraft.notes());
		values.put("active", Boolean.toString(aircraft.active()));
		return values;
	}

}
