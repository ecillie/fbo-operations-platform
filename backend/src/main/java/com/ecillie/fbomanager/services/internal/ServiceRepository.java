package com.ecillie.fbomanager.services.internal;

import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.util.Optional;

public interface ServiceRepository {

	Optional<ServiceType> findType(String code);

	Optional<Boolean> findFuelTypeActive(String code);

	Optional<String> findAircraftFuelType(long visitId);

	boolean visitExists(long visitId);

	ServiceRequest saveRequest(ServiceRequest request);

	Optional<ServiceRequest> findRequest(long serviceRequestId);

	Optional<ServiceRequest> lockRequest(long serviceRequestId);

	boolean hasRecordedFuel(long serviceRequestId);

	RepositoryPage<QueuedServiceRequest> findRequests(ServiceRequestFilter filter, RepositoryPageRequest page);
}
