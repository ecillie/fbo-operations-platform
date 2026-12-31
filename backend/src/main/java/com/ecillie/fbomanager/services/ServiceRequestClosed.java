package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import java.time.Instant;

/**
 * Synchronous transactional notice that a service request was completed or
 * cancelled directly, not through its task. {@code completedAt} is null for a
 * cancellation.
 */
public record ServiceRequestClosed(long serviceRequestId, ServiceRequestStatus status, Instant completedAt) {
}
