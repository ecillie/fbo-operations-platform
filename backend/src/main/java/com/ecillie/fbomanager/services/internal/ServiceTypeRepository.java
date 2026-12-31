package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface ServiceTypeRepository {

	/** Returns all types when {@code active} is null. */
	RepositoryPage<ServiceType> findTypes(Boolean active, RepositoryPageRequest page);

	Optional<ServiceType> findType(String code);

	/** Locks a service type before changing it. */
	Optional<ServiceType> lockType(String code);

	ServiceType insertType(ServiceType type);

	ServiceType updateType(ServiceType type);

	/** Whether any service request uses the type. */
	boolean isTypeUsed(String code);
}
