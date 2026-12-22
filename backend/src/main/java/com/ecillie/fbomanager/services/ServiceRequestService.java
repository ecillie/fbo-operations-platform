package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Instant;

public interface ServiceRequestService {

	record CreateServiceRequest(long aircraftVisitId, String serviceTypeCode, String fuelTypeCode,
			FixedPrecisionQuantity requestedQuantity, String quantityUnit, String notes, Instant dueAt) {
	}

	ServiceType saveType(ServiceType type, ActorContext actor);

	IdempotentResult<ServiceRequest> create(CreateServiceRequest command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<ServiceRequest> start(long serviceRequestId, ActorContext actor, IdempotencyKey key);

	IdempotentResult<ServiceRequest> complete(long serviceRequestId, ActorContext actor, IdempotencyKey key);

	IdempotentResult<ServiceRequest> cancel(long serviceRequestId, ActorContext actor, IdempotencyKey key);

	ServiceRequest request(long serviceRequestId, ActorContext actor);

	RepositoryPage<ServiceRequest> requests(ServiceRequestFilter filter, RepositoryPageRequest page,
			ActorContext actor);
}
