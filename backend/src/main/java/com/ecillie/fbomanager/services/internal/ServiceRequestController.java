package com.ecillie.fbomanager.services.internal;

import static com.ecillie.fbomanager.services.internal.ServiceTypeController.CODE_FORMAT;
import static com.ecillie.fbomanager.services.internal.ServiceTypeController.CODE_MESSAGE;
import static com.ecillie.fbomanager.web.ApiQuery.invalid;
import static com.ecillie.fbomanager.web.ApiQuery.repositoryPage;
import static com.ecillie.fbomanager.web.ApiQuery.single;
import static com.ecillie.fbomanager.web.ApiQuery.values;
import static com.ecillie.fbomanager.web.RequestText.normalizedCode;
import static com.ecillie.fbomanager.web.RequestText.nullableCode;
import static com.ecillie.fbomanager.web.RequestText.nullableText;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import com.ecillie.fbomanager.services.ServiceModels.QueuedServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequest;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestFilter;
import com.ecillie.fbomanager.services.ServiceModels.ServiceRequestStatus;
import com.ecillie.fbomanager.services.ServiceRequestService;
import com.ecillie.fbomanager.services.ServiceRequestService.CreateServiceRequest;
import com.ecillie.fbomanager.services.ServiceRequestService.UpdateServiceRequest;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.IdempotencyKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.visits.VisitModels.VisitStatus;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.BoundedPage;
import com.ecillie.fbomanager.web.IdempotentOperation;
import com.ecillie.fbomanager.web.RequestText;
import com.ecillie.fbomanager.web.UtcTimestamp;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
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

/** Creates, lists, reads, edits and moves service requests. */
@RestController
@RequestMapping(ApiConstants.V1_PATH)
class ServiceRequestController {

	// The wire form only: the service rules on the sign.
	private static final String QUANTITY_FORMAT = "[0-9]{1,11}\\.[0-9]{3}";

	private static final String QUANTITY_MESSAGE = "The quantity must be a decimal with three fractional digits.";

	private static final String FUEL_TYPE_REQUIRED_MESSAGE = "The fuel type is required; send null when there is none.";

	private static final String QUANTITY_REQUIRED_MESSAGE = "The quantity is required; send null when there is none.";

	private static final String UNIT_REQUIRED_MESSAGE = "The quantity unit is required; send null when there is none.";

	private static final String NOTES_REQUIRED_MESSAGE = "The notes are required; send null when there are none.";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String NOTES_FORMAT = "[^\\x00\\p{Cs}]+";

	private static final String NOTES_MESSAGE = "The notes must not be blank; send null when there are none.";

	// Blank is accepted and counts as no reason.
	private static final String REASON_FORMAT = "[^\\x00\\p{Cs}]{0,500}";

	private static final String REASON_MESSAGE = "The reason must be at most 500 characters.";

	private final ServiceRequestService requests;
	private final Clock clock;

	ServiceRequestController(ServiceRequestService requests, Clock clock) {
		this.requests = requests;
		this.clock = clock;
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(path = "/aircraft-visits/{visitId}/service-requests", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<ServiceRequestResponse>> createRequest(@PathVariable String visitId,
			@Valid @RequestBody CreateRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		CreateServiceRequest command = new CreateServiceRequest(
				id(visitId, "VISIT_NOT_FOUND", "The aircraft visit was not found."), request.serviceTypeCode(),
				request.fuelTypeCode().orElse(null),
				request.requestedQuantity().map(FixedPrecisionQuantity::new).orElse(null),
				request.quantityUnit().orElse(null), request.notes().orElse(null),
				request.dueAt() == null ? null : Instant.parse(request.dueAt()));
		IdempotentResult<ServiceRequest> created = this.requests.create(command, actor, key);
		return commandStatus(created)
				.location(URI.create(ApiConstants.V1_PATH + "/service-requests/" + created.value().serviceRequestId()))
				.body(ApiResponse.of(ServiceRequestResponse.of(created.value()), this.clock, response));
	}

	@GetMapping("/service-requests")
	ApiCollectionResponse<QueuedServiceRequestResponse> queue(
			@BoundedPage(allowedFilters = {"status", "serviceTypeCode", "aircraftVisitId"}, allowedSorts = {
					"serviceRequestId", "aircraftVisitId", "status", "serviceTypeCode", "createdAt",
					"completedAt"}, defaultSort = "createdAt,asc", tieBreaker = "serviceRequestId") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		RepositoryPage<QueuedServiceRequest> found = this.requests.requests(filter(page, visitFilter(page)),
				repositoryPage(page, "serviceRequestId"), actor);
		return collection(found, page, response);
	}

	@GetMapping("/aircraft-visits/{visitId}/service-requests")
	ApiCollectionResponse<QueuedServiceRequestResponse> visitRequests(@PathVariable String visitId,
			@BoundedPage(allowedFilters = {"status", "serviceTypeCode"}, allowedSorts = {"serviceRequestId",
					"aircraftVisitId", "status", "serviceTypeCode", "createdAt",
					"completedAt"}, defaultSort = "createdAt,asc", tieBreaker = "serviceRequestId") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		long visit = id(visitId, "VISIT_NOT_FOUND", "The aircraft visit was not found.");
		RepositoryPage<QueuedServiceRequest> found = this.requests.visitRequests(filter(page, visit),
				repositoryPage(page, "serviceRequestId"), actor);
		return collection(found, page, response);
	}

	@GetMapping("/service-requests/{serviceRequestId}")
	ApiResponse<ServiceRequestResponse> request(@PathVariable String serviceRequestId, ActorContext actor,
			HttpServletResponse response) {
		long id = id(serviceRequestId, "SERVICE_REQUEST_NOT_FOUND", "The service request was not found.");
		return ApiResponse.of(ServiceRequestResponse.of(this.requests.request(id, actor)), this.clock, response);
	}

	@PutMapping(path = "/service-requests/{serviceRequestId}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<ServiceRequestResponse> updateRequest(@PathVariable String serviceRequestId,
			@Valid @RequestBody UpdateRequest request, ActorContext actor, HttpServletResponse response) {
		UpdateServiceRequest command = new UpdateServiceRequest(
				id(serviceRequestId, "SERVICE_REQUEST_NOT_FOUND", "The service request was not found."),
				request.fuelTypeCode().orElse(null),
				request.requestedQuantity().map(FixedPrecisionQuantity::new).orElse(null),
				request.quantityUnit().orElse(null), request.notes().orElse(null));
		return ApiResponse.of(ServiceRequestResponse.of(this.requests.update(command, actor)), this.clock, response);
	}

	@PostMapping(path = "/service-requests/{serviceRequestId}/start", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<ServiceRequestResponse>> start(@PathVariable String serviceRequestId, ActorContext actor,
			IdempotencyKey key, HttpServletResponse response) {
		long id = id(serviceRequestId, "SERVICE_REQUEST_NOT_FOUND", "The service request was not found.");
		return transitioned(this.requests.start(id, actor, key), response);
	}

	@PostMapping(path = "/service-requests/{serviceRequestId}/completion", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<ServiceRequestResponse>> complete(@PathVariable String serviceRequestId,
			@Valid @RequestBody(required = false) CompleteRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		long id = id(serviceRequestId, "SERVICE_REQUEST_NOT_FOUND", "The service request was not found.");
		Instant completedAt = request == null || request.actualCompletionAt() == null
				? null
				: Instant.parse(request.actualCompletionAt());
		return transitioned(this.requests.complete(id, completedAt, actor, key), response);
	}

	@PostMapping(path = "/service-requests/{serviceRequestId}/cancellation", produces = MediaType.APPLICATION_JSON_VALUE)
	@IdempotentOperation
	ResponseEntity<ApiResponse<ServiceRequestResponse>> cancel(@PathVariable String serviceRequestId,
			@Valid @RequestBody(required = false) CancelRequest request, ActorContext actor, IdempotencyKey key,
			HttpServletResponse response) {
		long id = id(serviceRequestId, "SERVICE_REQUEST_NOT_FOUND", "The service request was not found.");
		String reason = request == null ? null : request.reason();
		return transitioned(this.requests.cancel(id, reason, actor, key), response);
	}

	// The status a command first answered with, marked when this is a replay.
	private static ResponseEntity.BodyBuilder commandStatus(IdempotentResult<?> result) {
		ResponseEntity.BodyBuilder answer = ResponseEntity.status(result.responseStatus());
		if (result.replayed()) {
			answer.header(ApiConstants.IDEMPOTENCY_REPLAYED_HEADER, "true");
		}
		return answer;
	}

	private ResponseEntity<ApiResponse<ServiceRequestResponse>> transitioned(IdempotentResult<ServiceRequest> result,
			HttpServletResponse response) {
		return commandStatus(result)
				.body(ApiResponse.of(ServiceRequestResponse.of(result.value()), this.clock, response));
	}

	private ApiCollectionResponse<QueuedServiceRequestResponse> collection(RepositoryPage<QueuedServiceRequest> found,
			ApiPageRequest page, HttpServletResponse response) {
		return new ApiCollectionResponse<>(found.items().stream().map(QueuedServiceRequestResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), ApiMeta.of(this.clock, response));
	}

	private static ServiceRequestFilter filter(ApiPageRequest page, Long visitId) {
		return new ServiceRequestFilter(visitId, values(page, "status", ServiceRequestStatus.class),
				serviceTypeFilter(page));
	}

	// An ID that no visit has is accepted and matches nothing.
	private static Long visitFilter(ApiPageRequest page) {
		String value = single(page, "aircraftVisitId");
		if (value == null) {
			return null;
		}
		try {
			return Long.parseLong(new GeneratedId(value).value());
		} catch (IllegalArgumentException exception) {
			throw invalid("aircraftVisitId must be a positive integer.");
		}
	}

	private static String serviceTypeFilter(ApiPageRequest page) {
		String value = single(page, "serviceTypeCode");
		if (value == null) {
			return null;
		}
		String code = normalizedCode(value);
		if (!code.matches(CODE_FORMAT)) {
			throw invalid("serviceTypeCode has an unacceptable form.");
		}
		return code;
	}

	// Nothing has an ID of another form.
	private static long id(String path, String error, String message) {
		try {
			return Long.parseLong(new GeneratedId(path).value());
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.NOT_FOUND, error, message);
		}
	}

	/** A new request, trimmed, with its codes uppercased. */
	record CreateRequest(@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String serviceTypeCode,
			@NotNull(message = FUEL_TYPE_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> fuelTypeCode,
			@NotNull(message = QUANTITY_REQUIRED_MESSAGE) Optional<@Pattern(regexp = QUANTITY_FORMAT, message = QUANTITY_MESSAGE) String> requestedQuantity,
			@NotNull(message = UNIT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> quantityUnit,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes,
			@UtcTimestamp String dueAt) {

		@JsonCreator
		static CreateRequest fromJson(@JsonProperty("serviceTypeCode") JsonNode serviceTypeCode,
				@JsonProperty("fuelTypeCode") JsonNode fuelTypeCode,
				@JsonProperty("requestedQuantity") JsonNode requestedQuantity,
				@JsonProperty("quantityUnit") JsonNode quantityUnit, @JsonProperty("notes") JsonNode notes,
				@JsonProperty("dueAt") JsonNode dueAt) {
			return new CreateRequest(RequestText.code(serviceTypeCode), nullableCode(fuelTypeCode),
					nullableText(requestedQuantity), nullableCode(quantityUnit), nullableText(notes), text(dueAt));
		}
	}

	/** The fields an edit replaces, trimmed, with its codes uppercased. */
	record UpdateRequest(
			@NotNull(message = FUEL_TYPE_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> fuelTypeCode,
			@NotNull(message = QUANTITY_REQUIRED_MESSAGE) Optional<@Pattern(regexp = QUANTITY_FORMAT, message = QUANTITY_MESSAGE) String> requestedQuantity,
			@NotNull(message = UNIT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> quantityUnit,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static UpdateRequest fromJson(@JsonProperty("fuelTypeCode") JsonNode fuelTypeCode,
				@JsonProperty("requestedQuantity") JsonNode requestedQuantity,
				@JsonProperty("quantityUnit") JsonNode quantityUnit, @JsonProperty("notes") JsonNode notes) {
			return new UpdateRequest(nullableCode(fuelTypeCode), nullableText(requestedQuantity),
					nullableCode(quantityUnit), nullableText(notes));
		}
	}

	/** When the work ended. The body and the time may both be absent. */
	record CompleteRequest(@UtcTimestamp String actualCompletionAt) {

		@JsonCreator
		static CompleteRequest fromJson(@JsonProperty("actualCompletionAt") JsonNode actualCompletionAt) {
			return new CompleteRequest(text(actualCompletionAt));
		}
	}

	/**
	 * Why a request is cancelled, trimmed. The body and the reason may both be
	 * absent.
	 */
	record CancelRequest(@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String reason) {

		@JsonCreator
		static CancelRequest fromJson(@JsonProperty("reason") JsonNode reason) {
			return new CancelRequest(text(reason));
		}
	}

	record ServiceRequestResponse(GeneratedId serviceRequestId, GeneratedId aircraftVisitId, String serviceTypeCode,
			@JsonInclude(JsonInclude.Include.ALWAYS) String fuelTypeCode, ServiceRequestStatus status,
			@JsonInclude(JsonInclude.Include.ALWAYS) FixedPrecisionQuantity requestedQuantity,
			@JsonInclude(JsonInclude.Include.ALWAYS) String quantityUnit,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes,
			@JsonInclude(JsonInclude.Include.ALWAYS) Instant completedAt, Instant createdAt, Instant updatedAt) {

		static ServiceRequestResponse of(ServiceRequest request) {
			return new ServiceRequestResponse(GeneratedId.from(request.serviceRequestId()),
					GeneratedId.from(request.aircraftVisitId()), request.serviceTypeCode(), request.fuelTypeCode(),
					request.status(), request.requestedQuantity(), request.quantityUnit(), request.notes(),
					request.completedAt(), request.audit().createdAt(), request.audit().updatedAt());
		}
	}

	/** A listed request, with its visit's aircraft, status and parking spot. */
	record QueuedServiceRequestResponse(@JsonUnwrapped ServiceRequestResponse request, String tailNumber,
			VisitStatus visitStatus, @JsonInclude(JsonInclude.Include.ALWAYS) String parkingSpotCode) {

		static QueuedServiceRequestResponse of(QueuedServiceRequest queued) {
			return new QueuedServiceRequestResponse(ServiceRequestResponse.of(queued.request()), queued.tailNumber(),
					queued.visitStatus(), queued.parkingSpotCode());
		}
	}
}
