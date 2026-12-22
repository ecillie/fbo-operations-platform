package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface AdministrationRepository {

	Optional<AirportSettings> findAirportSettings();

	AirportSettings saveAirportSettings(AirportSettings settings);

	Optional<Customer> findCustomer(long customerId);

	RepositoryPage<Customer> findCustomers(CustomerFilter filter, RepositoryPageRequest page);

	Customer saveCustomer(Customer customer);
}
