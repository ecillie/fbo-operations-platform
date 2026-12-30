package com.ecillie.fbomanager.visits.internal;

import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitQueries;
import java.util.Optional;
import java.util.Set;

public interface VisitRepository extends VisitQueries {

	AircraftVisit save(AircraftVisit visit);

	Optional<AircraftVisit> find(long visitId);

	Optional<AircraftVisit> lock(long visitId);

	Optional<VisitDetail> findDetail(long visitId);

	Optional<OperationalVisitDetail> findOperationalDetail(long visitId);

	Set<String> findOccupiedSpotCodes();

}
