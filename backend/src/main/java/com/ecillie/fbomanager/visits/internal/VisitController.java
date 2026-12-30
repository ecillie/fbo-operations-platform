package com.ecillie.fbomanager.visits.internal;

import static com.ecillie.fbomanager.web.RequestText.normalizedCode;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.AirportTime;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.visits.VisitModels.AircraftVisit;
import com.ecillie.fbomanager.visits.VisitModels.OperationalVisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.ServiceSummary;
import com.ecillie.fbomanager.visits.VisitModels.TaskSummary;
import com.ecillie.fbomanager.visits.VisitModels.VisitDetail;
import com.ecillie.fbomanager.visits.VisitModels.VisitFilter;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import com.ecillie.fbomanager.visits.VisitService;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reads aircraft visits. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/aircraft-visits")
class VisitController {

	// The repository breaks ties by ascending visit ID only.
	private static final ApiSort TIE_BREAKER = new ApiSort("visitId", ApiSort.Direction.ASC);

	// The form of a stored spot or area code.
	private static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9_-]{0,31}";

	// The form of a stored tail number.
	private static final String TAIL_NUMBER_FORMAT = "[A-Z0-9][A-Z0-9-]{1,11}";

	// LocalDate also parses signed years of more than four digits.
	private static final String DATE_FORMAT = "[0-9]{4}-[0-9]{2}-[0-9]{2}";

	private final VisitService visits;
	private final AirportTime time;
	private final Clock clock;

	VisitController(VisitService visits, AirportTime time, Clock clock) {
		this.visits = visits;
		this.time = time;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<VisitResponse> visits(@BoundedPage(allowedFilters = {"status", "tailNumber",
			"parkingSpotCode", "parkingAreaCode", "arrivalDateFrom", "arrivalDateTo", "departureDateFrom",
			"departureDateTo"}, allowedSorts = {"visitId", "tailNumber", "status", "estimatedArrivalAt",
					"estimatedDepartureAt",
					"updatedAt"}, defaultSort = "estimatedArrivalAt,asc", tieBreaker = "visitId") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		RepositoryPage<VisitDetail> found = this.visits.visits(filter(page), repositoryPage(page), actor);
		return new ApiCollectionResponse<>(
				found.items().stream().map(detail -> VisitResponse.of(detail.visit())).toList(),
				ApiPageMetadata.of(page, found.total()), ApiMeta.of(this.clock, response));
	}

	@GetMapping("/{visitId}")
	ApiResponse<VisitDetailResponse> visit(@PathVariable String visitId, ActorContext actor,
			HttpServletResponse response) {
		return new ApiResponse<>(VisitDetailResponse.of(this.visits.operationalDetail(id(visitId), actor)),
				ApiMeta.of(this.clock, response));
	}

	// No visit has an ID of another form.
	private static long id(String path) {
		try {
			return Long.parseLong(new GeneratedId(path).value());
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.NOT_FOUND, "VISIT_NOT_FOUND", "The aircraft visit was not found.");
		}
	}

	private VisitFilter filter(ApiPageRequest page) {
		DateWindow arrival = window(page, "arrivalDateFrom", "arrivalDateTo");
		DateWindow departure = window(page, "departureDateFrom", "departureDateTo");
		return new VisitFilter(statusFilter(page), codeFilter(page, "tailNumber", TAIL_NUMBER_FORMAT),
				codeFilter(page, "parkingSpotCode", CODE_FORMAT), arrival.from(), arrival.before(),
				codeFilter(page, "parkingAreaCode", CODE_FORMAT), departure.from(), departure.before());
	}

	// Both dates are airport days that the window includes, so it ends where the
	// day
	// after the last one starts.
	private DateWindow window(ApiPageRequest page, String fromName, String toName) {
		LocalDate from = dateFilter(page, fromName);
		LocalDate to = dateFilter(page, toName);
		if (from != null && to != null && from.isAfter(to)) {
			throw invalid(fromName + " must not be after " + toName + ".");
		}
		return new DateWindow(from == null ? null : startOfDay(from), to == null ? null : startOfDay(to.plusDays(1)));
	}

	private Instant startOfDay(LocalDate date) {
		return date.atStartOfDay(this.time.zoneId()).toInstant();
	}

	private static LocalDate dateFilter(ApiPageRequest page, String filter) {
		String value = single(page, filter);
		if (value == null) {
			return null;
		}
		String message = filter + " must be a date as YYYY-MM-DD.";
		if (!value.matches(DATE_FORMAT)) {
			throw invalid(message);
		}
		try {
			return LocalDate.parse(value);
		} catch (DateTimeParseException exception) {
			throw invalid(message);
		}
	}

	private static List<VisitStatus> statusFilter(ApiPageRequest page) {
		return page.filters().getOrDefault("status", List.of()).stream().map(value -> {
			try {
				return VisitStatus.valueOf(value);
			} catch (IllegalArgumentException exception) {
				throw invalid("status must be EXPECTED, INBOUND, ON_RAMP, DEPARTED or CANCELLED.");
			}
		}).toList();
	}

	private static String codeFilter(ApiPageRequest page, String filter, String format) {
		String value = single(page, filter);
		if (value == null) {
			return null;
		}
		String code = normalizedCode(value);
		if (!code.matches(format)) {
			throw invalid(filter + " has an unacceptable form.");
		}
		return code;
	}

	private static String single(ApiPageRequest page, String filter) {
		List<String> values = page.filters().get(filter);
		if (values == null) {
			return null;
		}
		if (values.size() != 1) {
			throw invalid(filter + " may be supplied only once.");
		}
		return values.getFirst();
	}

	private static RepositoryPageRequest repositoryPage(ApiPageRequest page) {
		ApiSort first = page.sort().getFirst();
		List<ApiSort> rest = page.sort().subList(1, page.sort().size());
		if (!rest.isEmpty() && !rest.equals(List.of(TIE_BREAKER))) {
			throw invalid("Only one sort field is supported, optionally followed by visitId,asc.");
		}
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		return new RepositoryPageRequest((int) offset, page.size(), first.field(),
				Direction.valueOf(first.direction().name()));
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}

	/** The instants a date window covers, the end excluded. Either may be null. */
	private record DateWindow(Instant from, Instant before) {
	}

	record VisitResponse(GeneratedId visitId, String tailNumber, VisitStatus status,
			@JsonInclude(JsonInclude.Include.ALWAYS) String parkingSpotCode,
			@JsonInclude(JsonInclude.Include.ALWAYS) Instant estimatedArrivalAt,
			@JsonInclude(JsonInclude.Include.ALWAYS) Instant actualArrivalAt,
			@JsonInclude(JsonInclude.Include.ALWAYS) Instant estimatedDepartureAt,
			@JsonInclude(JsonInclude.Include.ALWAYS) Instant actualDepartureAt,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes, Instant createdAt, Instant updatedAt) {

		static VisitResponse of(AircraftVisit visit) {
			return new VisitResponse(GeneratedId.from(visit.visitId()), visit.tailNumber(), visit.status(),
					visit.parkingSpotCode(), visit.estimatedArrivalAt(), visit.actualArrivalAt(),
					visit.estimatedDepartureAt(), visit.actualDepartureAt(), visit.notes(), visit.audit().createdAt(),
					visit.audit().updatedAt());
		}
	}

	record VisitDetailResponse(VisitResponse visit, VisitAircraftResponse aircraft,
			@JsonInclude(JsonInclude.Include.ALWAYS) VisitParkingResponse parking,
			List<VisitServiceResponse> serviceRequests, List<VisitTaskResponse> tasks) {

		static VisitDetailResponse of(OperationalVisitDetail operational) {
			VisitDetail detail = operational.visit();
			return new VisitDetailResponse(VisitResponse.of(detail.visit()), VisitAircraftResponse.of(detail),
					VisitParkingResponse.of(detail),
					operational.services().stream().map(VisitServiceResponse::of).toList(),
					operational.tasks().stream().map(VisitTaskResponse::of).toList());
		}
	}

	record VisitAircraftResponse(String manufacturerName, String modelName, String categoryCode,
			String operationTypeCode, String fuelTypeCode) {

		static VisitAircraftResponse of(VisitDetail detail) {
			return new VisitAircraftResponse(detail.manufacturerName(), detail.modelName(), detail.categoryCode(),
					detail.operationTypeCode(), detail.fuelTypeCode());
		}
	}

	record VisitParkingResponse(String spotCode, String spotName, String areaCode) {

		// Null when the visit holds no spot.
		static VisitParkingResponse of(VisitDetail detail) {
			String spotCode = detail.visit().parkingSpotCode();
			return spotCode == null
					? null
					: new VisitParkingResponse(spotCode, detail.parkingSpotName(), detail.parkingAreaCode());
		}
	}

	record VisitServiceResponse(GeneratedId serviceRequestId, String serviceTypeCode, String status,
			@JsonInclude(JsonInclude.Include.ALWAYS) String fuelTypeCode,
			@JsonInclude(JsonInclude.Include.ALWAYS) FixedPrecisionQuantity requestedQuantity,
			@JsonInclude(JsonInclude.Include.ALWAYS) String quantityUnit) {

		static VisitServiceResponse of(ServiceSummary service) {
			return new VisitServiceResponse(GeneratedId.from(service.serviceRequestId()), service.serviceTypeCode(),
					service.status(), service.fuelTypeCode(), service.requestedQuantity(), service.quantityUnit());
		}
	}

	record VisitTaskResponse(GeneratedId taskId, String title, String status,
			@JsonInclude(JsonInclude.Include.ALWAYS) GeneratedId assignedWorkerId,
			@JsonInclude(JsonInclude.Include.ALWAYS) String serviceVehicleIdentifier) {

		static VisitTaskResponse of(TaskSummary task) {
			return new VisitTaskResponse(GeneratedId.from(task.taskId()), task.title(), task.status(),
					task.assignedWorkerId() == null ? null : GeneratedId.from(task.assignedWorkerId()),
					task.serviceVehicleIdentifier());
		}
	}
}
