package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface ServiceRepository {

	ServiceType saveType(ServiceType type);

	Optional<ServiceType> findType(String code);

	ServiceRequest saveRequest(ServiceRequest request);

	Optional<ServiceRequest> findRequest(long serviceRequestId);

	Optional<ServiceRequest> lockRequest(long serviceRequestId);

	RepositoryPage<ServiceRequest> findRequests(ServiceRequestFilter filter, RepositoryPageRequest page);
}
