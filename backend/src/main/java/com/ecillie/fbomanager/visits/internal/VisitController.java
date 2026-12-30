package com.ecillie.fbomanager.visits.internal;

import static com.ecillie.fbomanager.web.RequestText.normalizedCode;
import static com.ecillie.fbomanager.web.RequestText.nullableText;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.AirportTime;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.IdempotencyKey;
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
import com.ecillie.fbomanager.visits.VisitService.ArriveVisit;
import com.ecillie.fbomanager.visits.VisitService.AssignParking;
import com.ecillie.fbomanager.visits.VisitService.CancelVisit;
import com.ecillie.fbomanager.visits.VisitService.CreateVisit;
import com.ecillie.fbomanager.visits.VisitService.UpdateVisit;
import com.ecillie.fbomanager.visits.VisitService.VisitTransition;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import com.ecillie.fbomanager.web.IdempotentOperation;
import com.ecillie.fbomanager.web.RequestText;
import com.ecillie.fbomanager.web.UtcTimestamp;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Reads and writes aircraft visits. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/aircraft-visits")
class VisitController {

	// The repository breaks ties by ascending visit ID only.
	private static final ApiSort TIE_BREAKER = new ApiSort("visitId", ApiSort.Direction.ASC);

	// The form of a stored spot or area code.
	private static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9_-]{0,31}";

	// The form of a stored tail number.
	private static final String TAIL_NUMBER_FORMAT = "[A-Z0-9][A-Z0-9-]{1,11}";

	private static final String SPOT_CODE_MESSAGE = "The spot code must be a letter or digit followed by up to 31 letters, digits, underscores or hyphens.";

	// LocalDate also parses signed years of more than four digits.
	private static final String DATE_FORMAT = "[0-9]{4}-[0-9]{2}-[0-9]{2}";

	private static final String TAIL_NUMBER_MESSAGE = "The tail number must be a letter or digit followed by 1 to 11 letters, digits or hyphens.";

	private static final String NOTES_REQUIRED_MESSAGE = "The notes are required; send null when there are none.";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String NOTES_FORMAT = "[^\\x00\\p{Cs}]+";

	private static final String NOTES_MESSAGE = "The notes must not be blank; send null when there are none.";

	// Blank is accepted and counts as no reason.
	private static final String REASON_FORMAT = "[^\\x00\\p{Cs}]{0,500}";

	private static final String REASON_MESSAGE = "The reason must be at most 500 characters.";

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

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> createVisit(@Valid @RequestBody CreateVisitRequest request,
			ActorContext actor, IdempotencyKey key, HttpServletResponse response) {
		CreateVisit command = new CreateVisit(request.tailNumber(), Instant.parse(request.estimatedArrivalAt()),
				Instant.parse(request.estimatedDepartureAt()), request.notes().orElse(null));
		IdempotentResult<AircraftVisit> created = this.visits.create(command, actor, key);
		return commandStatus(created)
				.location(URI.create(ApiConstants.V1_PATH + "/aircraft-visits/" + created.value().visitId()))
				.body(envelope(created.value(), response));
	}

	@PutMapping(path = "/{visitId}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<VisitResponse> updateVisit(@PathVariable String visitId, @Valid @RequestBody UpdateVisitRequest request,
			ActorContext actor, HttpServletResponse response) {
		UpdateVisit command = new UpdateVisit(id(visitId), Instant.parse(request.estimatedArrivalAt()),
				Instant.parse(request.estimatedDepartureAt()), request.notes().orElse(null));
		return envelope(this.visits.update(command, actor), response);
	}

	@GetMapping("/{visitId}")
	ApiResponse<VisitDetailResponse> visit(@PathVariable String visitId, ActorContext actor,
			HttpServletResponse response) {
		return new ApiResponse<>(VisitDetailResponse.of(this.visits.operationalDetail(id(visitId), actor)),
				ApiMeta.of(this.clock, response));
	}

	@PostMapping(path = "/{visitId}/inbound", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> markInbound(@PathVariable String visitId, ActorContext actor,
			IdempotencyKey key, HttpServletResponse response) {
		return transitioned(this.visits.markInbound(id(visitId), actor, key), response);
	}

	@PostMapping(path = "/{visitId}/arrival", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> arrive(@PathVariable String visitId,
			@Valid @RequestBody ArriveVisitRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		ArriveVisit command = new ArriveVisit(id(visitId), request.parkingSpotCode(),
				Instant.parse(request.actualArrivalAt()), request.overrideReason());
		return transitioned(this.visits.arrive(command, actor, key), response);
	}

	@PostMapping(path = "/{visitId}/parking", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> assignParking(@PathVariable String visitId,
			@Valid @RequestBody AssignParkingRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		AssignParking command = new AssignParking(id(visitId), request.parkingSpotCode(), request.overrideReason());
		return transitioned(this.visits.assignParking(command, actor, key), response);
	}

	@PostMapping(path = "/{visitId}/departure", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> depart(@PathVariable String visitId,
			@Valid @RequestBody DepartVisitRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		VisitTransition command = new VisitTransition(id(visitId), Instant.parse(request.actualDepartureAt()));
		return transitioned(this.visits.depart(command, actor, key), response);
	}

	@PostMapping(path = "/{visitId}/cancellation", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<VisitResponse>> cancel(@PathVariable String visitId,
			@Valid @RequestBody(required = false) CancelVisitRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		CancelVisit command = new CancelVisit(id(visitId), request == null ? null : request.reason());
		return transitioned(this.visits.cancel(command, actor, key), response);
	}

	// The status a command first answered with, marked when this is a replay.
	private static ResponseEntity.BodyBuilder commandStatus(IdempotentResult<?> result) {
		ResponseEntity.BodyBuilder answer = ResponseEntity.status(result.responseStatus());
		if (result.replayed()) {
			answer.header(ApiConstants.IDEMPOTENCY_REPLAYED_HEADER, "true");
		}
		return answer;
	}

	private ResponseEntity<ApiResponse<VisitResponse>> transitioned(IdempotentResult<AircraftVisit> result,
			HttpServletResponse response) {
		return commandStatus(result).body(envelope(result.value(), response));
	}

	private ApiResponse<VisitResponse> envelope(AircraftVisit visit, HttpServletResponse response) {
		return new ApiResponse<>(VisitResponse.of(visit), ApiMeta.of(this.clock, response));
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

	// Both dates are airport days that the window includes, so it ends
	// where the day after the last one starts.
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

	/** A new visit, trimmed, with its tail number uppercased. */
	record CreateVisitRequest(
			@NotNull @Pattern(regexp = TAIL_NUMBER_FORMAT, message = TAIL_NUMBER_MESSAGE) String tailNumber,
			@NotNull @UtcTimestamp String estimatedArrivalAt, @NotNull @UtcTimestamp String estimatedDepartureAt,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static CreateVisitRequest fromJson(@JsonProperty("tailNumber") JsonNode tailNumber,
				@JsonProperty("estimatedArrivalAt") JsonNode estimatedArrivalAt,
				@JsonProperty("estimatedDepartureAt") JsonNode estimatedDepartureAt,
				@JsonProperty("notes") JsonNode notes) {
			return new CreateVisitRequest(RequestText.code(tailNumber), text(estimatedArrivalAt),
					text(estimatedDepartureAt), nullableText(notes));
		}
	}

	/** A replacement of the estimated times and the notes. */
	record UpdateVisitRequest(@NotNull @UtcTimestamp String estimatedArrivalAt,
			@NotNull @UtcTimestamp String estimatedDepartureAt,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static UpdateVisitRequest fromJson(@JsonProperty("estimatedArrivalAt") JsonNode estimatedArrivalAt,
				@JsonProperty("estimatedDepartureAt") JsonNode estimatedDepartureAt,
				@JsonProperty("notes") JsonNode notes) {
			return new UpdateVisitRequest(text(estimatedArrivalAt), text(estimatedDepartureAt), nullableText(notes));
		}
	}

	/** When the aircraft arrived and where it parks, the spot code uppercased. */
	record ArriveVisitRequest(@NotNull @UtcTimestamp String actualArrivalAt,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = SPOT_CODE_MESSAGE) String parkingSpotCode,
			@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String overrideReason) {

		@JsonCreator
		static ArriveVisitRequest fromJson(@JsonProperty("actualArrivalAt") JsonNode actualArrivalAt,
				@JsonProperty("parkingSpotCode") JsonNode parkingSpotCode,
				@JsonProperty("overrideReason") JsonNode overrideReason) {
			return new ArriveVisitRequest(text(actualArrivalAt), RequestText.code(parkingSpotCode),
					text(overrideReason));
		}
	}

	/** The spot a parked aircraft moves to, its code uppercased. */
	record AssignParkingRequest(
			@NotNull @Pattern(regexp = CODE_FORMAT, message = SPOT_CODE_MESSAGE) String parkingSpotCode,
			@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String overrideReason) {

		@JsonCreator
		static AssignParkingRequest fromJson(@JsonProperty("parkingSpotCode") JsonNode parkingSpotCode,
				@JsonProperty("overrideReason") JsonNode overrideReason) {
			return new AssignParkingRequest(RequestText.code(parkingSpotCode), text(overrideReason));
		}
	}

	/** When the aircraft left. */
	record DepartVisitRequest(@NotNull @UtcTimestamp String actualDepartureAt) {

		@JsonCreator
		static DepartVisitRequest fromJson(@JsonProperty("actualDepartureAt") JsonNode actualDepartureAt) {
			return new DepartVisitRequest(text(actualDepartureAt));
		}
	}

	/**
	 * Why a visit is cancelled, trimmed. The body and the reason may both be
	 * absent.
	 */
	record CancelVisitRequest(@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String reason) {

		@JsonCreator
		static CancelVisitRequest fromJson(@JsonProperty("reason") JsonNode reason) {
			return new CancelVisitRequest(text(reason));
		}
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
