package com.ecillie.fbomanager.administration;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Collection;
import java.util.Map;

public interface AdministrationService {

	AirportSettings airportSettings(ActorContext actor);

	/**
	 * Saves the airport settings and records the change in the same transaction. A
	 * refused attempt is recorded too. The first save fixes the airport's ICAO
	 * code: a later save naming another one is a conflict. Unusable codes, names
	 * and timezones are validation failures.
	 *
	 * @param reason
	 *            why the settings change: required, stored without leading or
	 *            trailing whitespace, at most 500 characters
	 */
	AirportSettings saveAirportSettings(AirportSettings settings, String reason, ActorContext actor);

	/**
	 * Refuses an actor who may not read administration records. A caller that
	 * parses request values asks this first, so that the refusal does not depend on
	 * them.
	 */
	void requireAdministrationRead(ActorContext actor);

	Customer customer(long customerId, ActorContext actor);

	RepositoryPage<Customer> customers(CustomerFilter filter, RepositoryPageRequest page, ActorContext actor);

	/**
	 * The named customers by ID, active or not, for whoever may read aircraft. An
	 * ID no customer has is absent from the result.
	 */
	Map<Long, CustomerSummary> customerSummaries(Collection<Long> customerIds, ActorContext actor);

	/**
	 * Creates a customer under a new ID, ignoring any ID given. A name another
	 * customer has, whatever its case, is a conflict.
	 */
	Customer createCustomer(Customer customer, ActorContext actor);

	/**
	 * Replaces the customer's name, contact details and notes. The stored active
	 * flag is kept.
	 */
	Customer updateCustomer(Customer customer, ActorContext actor);

	Customer deactivateCustomer(long customerId, ActorContext actor);

	Customer activateCustomer(long customerId, ActorContext actor);
}
