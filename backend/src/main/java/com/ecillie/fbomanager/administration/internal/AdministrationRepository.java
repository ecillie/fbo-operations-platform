package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AdministrationRepository {

	Optional<AirportSettings> findAirportSettings();

	/**
	 * Blocks other holders until the current transaction ends, even while no
	 * settings row exists.
	 */
	void lockAirportSettings();

	AirportSettings saveAirportSettings(AirportSettings settings);

	Optional<Customer> findCustomer(long customerId);

	RepositoryPage<Customer> findCustomers(CustomerFilter filter, RepositoryPageRequest page);

	List<CustomerSummary> findCustomerSummaries(Collection<Long> customerIds);

	/** Locks the customer's row until the transaction ends. */
	Optional<Customer> lockCustomer(long customerId);

	Customer saveCustomer(Customer customer);
}
