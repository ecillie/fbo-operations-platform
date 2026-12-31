package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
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

	IdempotentResult<ServiceRequest> create(CreateServiceRequest command, ActorContext actor, IdempotencyKey key);

	record UpdateServiceRequest(long serviceRequestId, String fuelTypeCode, FixedPrecisionQuantity requestedQuantity,
			String quantityUnit, String notes) {
	}

	/** Replaces all four fields of an unfinished request. */
	ServiceRequest update(UpdateServiceRequest command, ActorContext actor);

	IdempotentResult<ServiceRequest> start(long serviceRequestId, ActorContext actor, IdempotencyKey key);

	/** A null completion time means the server's time. */
	IdempotentResult<ServiceRequest> complete(long serviceRequestId, Instant actualCompletionAt, ActorContext actor,
			IdempotencyKey key);

	/** The reason is optional, and a blank one is the same as none. */
	IdempotentResult<ServiceRequest> cancel(long serviceRequestId, String reason, ActorContext actor,
			IdempotencyKey key);

	ServiceRequest request(long serviceRequestId, ActorContext actor);

	RepositoryPage<QueuedServiceRequest> requests(ServiceRequestFilter filter, RepositoryPageRequest page,
			ActorContext actor);

	/**
	 * The requests of the visit that the filter names. An unknown visit is refused;
	 * a cancelled one is not.
	 */
	RepositoryPage<QueuedServiceRequest> visitRequests(ServiceRequestFilter filter, RepositoryPageRequest page,
			ActorContext actor);
}
