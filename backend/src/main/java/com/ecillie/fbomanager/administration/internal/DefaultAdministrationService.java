package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultAdministrationService implements AdministrationService {

	private static final String AIRPORT_SETTINGS_TARGET = "AIRPORT_SETTINGS";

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
	@Transactional
	public AirportSettings saveAirportSettings(AirportSettings settings, String reason, ActorContext actor) {
		requireSettingsWrite(actor);
		String statedReason = requireReason(reason);
		this.repository.lockAirportSettings();
		AirportSettings previous = this.repository.findAirportSettings().orElse(null);
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> {
			AirportSettings saved = this.repository.saveAirportSettings(settings);
			this.auditLog.record(actor, settingsChanged(previous, saved, statedReason));
			return saved;
		});
	}

	@Override
	@Transactional(readOnly = true)
	public Customer customer(long customerId, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
		return this.repository.findCustomer(customerId)
				.orElseThrow(() -> new DomainNotFoundException("CUSTOMER_NOT_FOUND", "The customer was not found.",
						Map.of("customerId", Long.toString(customerId))));
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<Customer> customers(CustomerFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_READ);
		return this.repository.findCustomers(filter, page);
	}

	@Override
	@Transactional
	public Customer saveCustomer(Customer customer, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> this.repository.saveCustomer(customer));
	}

	// A denial omits the requested settings: the caller may not write them.
	private void requireSettingsWrite(ActorContext actor) {
		try {
			actor.require(Capability.ADMINISTRATION_WRITE);
		} catch (DomainAuthorizationException refusal) {
			this.auditLog.recordDenial(actor,
					new AuditEvent(AuditAction.CONFIGURATION_CHANGE, AuditOutcome.DENIED, this.clock.instant(), null,
							null, null, AIRPORT_SETTINGS_TARGET, null, null, List.of(), Map.of(), Map.of(), null,
							refusal.code()));
			throw refusal;
		}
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
