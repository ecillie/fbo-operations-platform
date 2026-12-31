package com.ecillie.fbomanager.visits;

import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;

/** Transaction-aware visit access used by service workflows. */
public interface VisitResourceAccess {

	AircraftVisit lockUncancelledVisit(long visitId);
}
