package com.ecillie.fbomanager.administration;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

public interface AdministrationService {

	AirportSettings airportSettings(ActorContext actor);

	AirportSettings saveAirportSettings(AirportSettings settings, ActorContext actor);

	Customer customer(long customerId, ActorContext actor);

	RepositoryPage<Customer> customers(CustomerFilter filter, RepositoryPageRequest page, ActorContext actor);

	Customer saveCustomer(Customer customer, ActorContext actor);
}
