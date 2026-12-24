package com.ecillie.fbomanager.administration;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

public interface AdministrationService {

	AirportSettings airportSettings(ActorContext actor);

	/**
	 * Saves the airport settings and records the change in the same transaction. A
	 * refused attempt is recorded too.
	 *
	 * @param reason
	 *            why the settings change: required, stored without leading or
	 *            trailing whitespace, at most 500 characters
	 */
	AirportSettings saveAirportSettings(AirportSettings settings, String reason, ActorContext actor);

	Customer customer(long customerId, ActorContext actor);

	RepositoryPage<Customer> customers(CustomerFilter filter, RepositoryPageRequest page, ActorContext actor);

	Customer saveCustomer(Customer customer, ActorContext actor);
}
