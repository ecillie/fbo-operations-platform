package com.ecillie.fbomanager.visits;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;
import java.time.Instant;

public interface VisitService {

	record CreateVisit(String tailNumber, Instant estimatedArrivalAt, Instant estimatedDepartureAt, String notes) {
	}

	record VisitTransition(long visitId, Instant occurredAt) {
	}

	/** The override reason is optional, and a blank one is the same as none. */
	record ArriveVisit(long visitId, String parkingSpotCode, Instant actualArrivalAt, String overrideReason) {
		public ArriveVisit {
			overrideReason = optionalReason(overrideReason);
		}
	}

	/** The override reason is optional, and a blank one is the same as none. */
	record AssignParking(long visitId, String parkingSpotCode, String overrideReason) {
		public AssignParking {
			overrideReason = optionalReason(overrideReason);
		}
	}

	/** The reason is optional, and a blank one is the same as none. */
	record CancelVisit(long visitId, String reason) {
		public CancelVisit {
			reason = optionalReason(reason);
		}
	}

	/** Each value replaces the stored one, so null notes clear them. */
	record UpdateVisit(long visitId, Instant estimatedArrivalAt, Instant estimatedDepartureAt, String notes) {
	}

	IdempotentResult<AircraftVisit> create(CreateVisit command, ActorContext actor, IdempotencyKey key);

	/** Takes no retry key: the last save wins. */
	AircraftVisit update(UpdateVisit command, ActorContext actor);

	IdempotentResult<AircraftVisit> markInbound(long visitId, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> arrive(ArriveVisit command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> assignParking(AssignParking command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> depart(VisitTransition command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> cancel(CancelVisit command, ActorContext actor, IdempotencyKey key);

	VisitDetail detail(long visitId, ActorContext actor);

	OperationalVisitDetail operationalDetail(long visitId, ActorContext actor);

	RepositoryPage<VisitDetail> visits(VisitFilter filter, RepositoryPageRequest page, ActorContext actor);

	private static String optionalReason(String reason) {
		return reason == null || reason.isBlank() ? null : reason.strip();
	}
}
