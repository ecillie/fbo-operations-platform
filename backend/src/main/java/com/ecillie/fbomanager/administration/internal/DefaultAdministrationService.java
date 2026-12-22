package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultAdministrationService implements AdministrationService {

	private final AdministrationRepository repository;

	public DefaultAdministrationService(AdministrationRepository repository) {
		this.repository = repository;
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
	public AirportSettings saveAirportSettings(AirportSettings settings, ActorContext actor) {
		actor.require(Capability.ADMINISTRATION_WRITE);
		return DomainFailures.translate("ADMINISTRATION_CONFLICT", () -> this.repository.saveAirportSettings(settings));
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

}
