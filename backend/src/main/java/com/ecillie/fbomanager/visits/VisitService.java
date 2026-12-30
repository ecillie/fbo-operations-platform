package com.ecillie.fbomanager.visits;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.StatedReason;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

public interface VisitService {

	/** Cuts the estimated times to the microseconds the database stores. */
	record CreateVisit(String tailNumber, Instant estimatedArrivalAt, Instant estimatedDepartureAt, String notes) {
		public CreateVisit {
			estimatedArrivalAt = storedPrecision(estimatedArrivalAt);
			estimatedDepartureAt = storedPrecision(estimatedDepartureAt);
		}
	}

	record VisitTransition(long visitId, Instant occurredAt) {
	}

	/** The override reason is optional, and a blank one is the same as none. */
	record ArriveVisit(long visitId, String parkingSpotCode, Instant actualArrivalAt, String overrideReason) {
		public ArriveVisit {
			overrideReason = StatedReason.optional(overrideReason);
		}
	}

	/** The override reason is optional, and a blank one is the same as none. */
	record AssignParking(long visitId, String parkingSpotCode, String overrideReason) {
		public AssignParking {
			overrideReason = StatedReason.optional(overrideReason);
		}
	}

	/** The reason is optional, and a blank one is the same as none. */
	record CancelVisit(long visitId, String reason) {
		public CancelVisit {
			reason = StatedReason.optional(reason);
		}
	}

	/**
	 * Each value replaces the stored one, so null notes clear them. The estimated
	 * times are cut to the microsecond, as the database keeps them, so that an
	 * unchanged time compares equal to the stored one.
	 */
	record UpdateVisit(long visitId, Instant estimatedArrivalAt, Instant estimatedDepartureAt, String notes) {
		public UpdateVisit {
			estimatedArrivalAt = storedPrecision(estimatedArrivalAt);
			estimatedDepartureAt = storedPrecision(estimatedDepartureAt);
		}
	}

	IdempotentResult<AircraftVisit> create(CreateVisit command, ActorContext actor, IdempotencyKey key);

	/** Takes no retry key: the last save wins. */
	AircraftVisit update(UpdateVisit command, ActorContext actor);

	IdempotentResult<AircraftVisit> markInbound(long visitId, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> arrive(ArriveVisit command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> assignParking(AssignParking command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> depart(VisitTransition command, ActorContext actor, IdempotencyKey key);

	IdempotentResult<AircraftVisit> cancel(CancelVisit command, ActorContext actor, IdempotencyKey key);

	/**
	 * Refuses an actor who may not read visits. The reads below check this too; a
	 * caller that has to parse its input calls this first, so that such an actor is
	 * refused whatever the input is.
	 */
	void requireRead(ActorContext actor);

	VisitDetail detail(long visitId, ActorContext actor);

	OperationalVisitDetail operationalDetail(long visitId, ActorContext actor);

	RepositoryPage<VisitDetail> visits(VisitFilter filter, RepositoryPageRequest page, ActorContext actor);

	// A missing time stays null, for the service to refuse.
	private static Instant storedPrecision(Instant time) {
		return time == null ? null : time.truncatedTo(ChronoUnit.MICROS);
	}
}
