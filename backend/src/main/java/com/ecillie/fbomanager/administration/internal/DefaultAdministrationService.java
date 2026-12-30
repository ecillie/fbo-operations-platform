package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultAdministrationService implements AdministrationService {

	private static final String AIRPORT_SETTINGS_TARGET = "AIRPORT_SETTINGS";

	private static final String CUSTOMER_TARGET = "CUSTOMER";

	private static final Set<String> AUDITED_CUSTOMER_VALUES = Set.of("name", "active");

	private static final int MAXIMUM_REASON_LENGTH = 500;

	private final AdministrationRepository repository;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultAdministrationService(AdministrationRepository repository, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public AirportSettings airportSettings(ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
		return this.repository.findAirportSettings()
				.orElseThrow(() -> new DomainNotFoundException("AIRPORT_SETTINGS_NOT_FOUND",
						"Airport settings have not been configured."));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.CONFIGURATION_CHANGE, targetType = AIRPORT_SETTINGS_TARGET)
	@Transactional
	public AirportSettings saveAirportSettings(AirportSettings settings, String reason, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		String statedReason = requireReason(reason);
		AirportSettingsRules.requireValid(settings);
		this.repository.lockAirportSettings();
		AirportSettings previous = this.repository.findAirportSettings().orElse(null);
		if (previous != null && !previous.icaoCode().equals(settings.icaoCode())) {
			throw new DomainConflictException("AIRPORT_ALREADY_CONFIGURED",
					"A different airport is already configured.");
		}
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> {
			AirportSettings saved = this.repository.saveAirportSettings(settings);
			this.auditLog.record(actor, settingsChanged(previous, saved, statedReason));
			return saved;
		});
	}

	@Override
	public void requireAdministrationRead(ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
	}

	@Override
	@Transactional(readOnly = true)
	public Customer customer(long customerId, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
		return this.repository.findCustomer(customerId).orElseThrow(() -> customerNotFound(customerId));
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<Customer> customers(CustomerFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
		return this.repository.findCustomers(filter, page);
	}

	@Override
	@Transactional(readOnly = true)
	public Map<Long, CustomerSummary> customerSummaries(Collection<Long> customerIds, ActorContext actor) {
		actor.require(Capability.AIRCRAFT_READ);
		return this.repository.findCustomerSummaries(customerIds).stream()
				.collect(Collectors.toMap(CustomerSummary::customerId, Function.identity()));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.CUSTOMER_CREATE, targetType = CUSTOMER_TARGET)
	@Transactional
	public Customer createCustomer(Customer customer, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		Customer unsaved = new Customer(null, customer.name(), customer.phone(), customer.email(), customer.notes(),
				customer.active(), null);
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> {
			Customer saved = this.repository.saveCustomer(unsaved);
			this.auditLog.record(actor, customerChanged(AuditAction.CUSTOMER_CREATE, null, saved));
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.CUSTOMER_UPDATE, targetType = CUSTOMER_TARGET)
	@Transactional
	public Customer updateCustomer(Customer customer, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		return changeCustomer(customer.customerId(), AuditAction.CUSTOMER_UPDATE, actor,
				previous -> new Customer(previous.customerId(), customer.name(), customer.phone(), customer.email(),
						customer.notes(), previous.active(), null));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.CUSTOMER_DEACTIVATE, targetType = CUSTOMER_TARGET)
	@Transactional
	public Customer deactivateCustomer(long customerId, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		return changeCustomer(customerId, AuditAction.CUSTOMER_DEACTIVATE, actor,
				previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.CUSTOMER_ACTIVATE, targetType = CUSTOMER_TARGET)
	@Transactional
	public Customer activateCustomer(long customerId, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		return changeCustomer(customerId, AuditAction.CUSTOMER_ACTIVATE, actor, previous -> withActive(previous, true));
	}

	private Customer changeCustomer(long customerId, AuditAction action, ActorContext actor,
			UnaryOperator<Customer> change) {
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> {
			Customer previous = this.repository.lockCustomer(customerId)
					.orElseThrow(() -> customerNotFound(customerId));
			Customer saved = this.repository.saveCustomer(change.apply(previous));
			this.auditLog.record(actor, customerChanged(action, previous, saved));
			return saved;
		});
	}

	private static Customer withActive(Customer customer, boolean active) {
		return new Customer(customer.customerId(), customer.name(), customer.phone(), customer.email(),
				customer.notes(), active, customer.audit());
	}

	private static DomainNotFoundException customerNotFound(long customerId) {
		return new DomainNotFoundException("CUSTOMER_NOT_FOUND", "The customer was not found.",
				Map.of("customerId", Long.toString(customerId)));
	}

	private static String requireReason(String reason) {
		String stripped = reason == null ? "" : reason.strip();
		// PostgreSQL text cannot hold the NUL character.
		if (stripped.isEmpty() || stripped.codePointCount(0, stripped.length()) > MAXIMUM_REASON_LENGTH
				|| stripped.indexOf('\0') >= 0) {
			throw new DomainValidationException("CHANGE_REASON_INVALID",
					"A reason of at most 500 characters is required for this change.");
		}
		return stripped;
	}

	private AuditEvent settingsChanged(AirportSettings previous, AirportSettings saved, String reason) {
		Map<String, String> old = previous == null ? Map.of() : allowlistedValues(previous);
		Map<String, String> current = allowlistedValues(saved);
		List<String> changed = current.keySet().stream()
				.filter(field -> !Objects.equals(old.get(field), current.get(field))).toList();
		Map<String, String> before = new LinkedHashMap<>();
		Map<String, String> after = new LinkedHashMap<>();
		changed.forEach(field -> {
			if (previous != null) {
				before.put(field, old.get(field));
			}
			after.put(field, current.get(field));
		});
		return new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.SUCCESS, this.clock.instant(), null, null,
				null, AIRPORT_SETTINGS_TARGET, saved.icaoCode(), null, changed, before, after, reason, null);
	}

	private AuditEvent customerChanged(AuditAction action, Customer previous, Customer saved) {
		Map<String, String> old = previous == null ? Map.of() : comparedValues(previous);
		Map<String, String> current = comparedValues(saved);
		List<String> changed = current.keySet().stream()
				.filter(field -> !Objects.equals(old.get(field), current.get(field))).toList();
		Map<String, String> before = new LinkedHashMap<>();
		Map<String, String> after = new LinkedHashMap<>();
		// Contact fields and notes are named as changed, but their values are never
		// stored.
		changed.stream().filter(AUDITED_CUSTOMER_VALUES::contains).forEach(field -> {
			if (previous != null) {
				before.put(field, old.get(field));
			}
			after.put(field, current.get(field));
		});
		return new AuditEvent(action, AuditOutcome.SUCCESS, this.clock.instant(), null, null, null, CUSTOMER_TARGET,
				Long.toString(saved.customerId()), null, changed, before, after, null, null);
	}

	private static Map<String, String> comparedValues(Customer customer) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("name", customer.name());
		values.put("phone", customer.phone());
		values.put("email", customer.email());
		values.put("notes", customer.notes());
		values.put("active", Boolean.toString(customer.active()));
		return values;
	}

	// Allowlist of the values an audit event may store.
	private static Map<String, String> allowlistedValues(AirportSettings settings) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("icaoCode", settings.icaoCode());
		values.put("name", settings.name());
		values.put("iataCode", settings.iataCode());
		values.put("timezone", settings.timezone().getId());
		return values;
	}

}
