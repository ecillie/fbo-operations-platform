package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.shared.AuditMetadata;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import java.time.Instant;
import java.util.List;

public final class ServiceModels {

	private ServiceModels() {
	}

	public enum ServiceRequestStatus {
		REQUESTED, IN_PROGRESS, COMPLETED, CANCELLED
	}

	public record ServiceType(String code, String name, boolean fuelService, String defaultUnit, boolean active,
			AuditMetadata audit) {
		public ServiceType {
			code = NaturalKey.code(code);
			name = NaturalKey.name(name);
			defaultUnit = NaturalKey.optionalCode(defaultUnit);
		}
	}

	public record ServiceRequest(Long serviceRequestId, long aircraftVisitId, String serviceTypeCode,
			String fuelTypeCode, ServiceRequestStatus status, FixedPrecisionQuantity requestedQuantity,
			String quantityUnit, String notes, Instant completedAt, AuditMetadata audit) {
		public ServiceRequest {
			serviceTypeCode = NaturalKey.code(serviceTypeCode);
			fuelTypeCode = NaturalKey.optionalCode(fuelTypeCode);
			quantityUnit = NaturalKey.optionalCode(quantityUnit);
			if (status == null) {
				throw new IllegalArgumentException("status must not be null");
			}
		}
	}

	/**
	 * A request as the service queue lists it, with its visit's aircraft, status
	 * and parking spot.
	 */
	public record QueuedServiceRequest(ServiceRequest request, String tailNumber, VisitStatus visitStatus,
			String parkingSpotCode) {
	}

	public record ServiceRequestFilter(Long aircraftVisitId, List<ServiceRequestStatus> statuses,
			String serviceTypeCode) {
		public ServiceRequestFilter {
			statuses = statuses == null ? List.of() : List.copyOf(statuses);
			serviceTypeCode = NaturalKey.optionalCode(serviceTypeCode);
		}
	}
}
