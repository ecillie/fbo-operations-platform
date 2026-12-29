package com.ecillie.fbomanager.aircraft.internal;

import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.CODE_FORMAT;
import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.activeFilter;
import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.invalid;
import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.normalizedCode;
import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.nullableText;
import static com.ecillie.fbomanager.aircraft.internal.AircraftCatalogController.text;

import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.aircraft.AircraftModels.Aircraft;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftDetail;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftFuelType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
import com.ecillie.fbomanager.aircraft.AircraftService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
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
import java.time.temporal.ChronoUnit;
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

/** Reads and writes aircraft. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/aircraft")
class AircraftController {

	// The repository breaks ties by ascending tail number only.
	private static final ApiSort TIE_BREAKER = new ApiSort("tailNumber", ApiSort.Direction.ASC);

	// The form of a stored tail number.
	private static final String STORED_TAIL_NUMBER = "[A-Z0-9][A-Z0-9-]{1,11}";

	// The service judges the form of a tail number. This keeps out what the model
	// cannot hold: a blank value, and letters that uppercase into ASCII.
	private static final String TAIL_TEXT = "[\\x01-\\x7F]+";

	private static final String TAIL_TEXT_MESSAGE = "The tail number must be ASCII text.";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String CHARACTER = "[^\\x00\\p{Cs}]";

	private static final String NAME_FORMAT = CHARACTER + "{1,120}";

	private static final String NAME_MESSAGE = "The name must be 1 to 120 characters.";

	private static final String CODE_MESSAGE = "The code must be a letter followed by up to 31 letters, digits or underscores.";

	private static final String ID_FORMAT = "[1-9][0-9]{0,18}";

	private static final String ID_MESSAGE = "The customer ID must be a positive base-10 BIGINT string.";

	private static final String OWNER_REQUIRED_MESSAGE = "The owner is required; send null when there is none.";

	private static final String OPERATOR_REQUIRED_MESSAGE = "The operator is required; send null when there is none.";

	private static final String NOTES_REQUIRED_MESSAGE = "The notes are required; send null when there are none.";

	private static final String NOTES_FORMAT = CHARACTER + "+";

	private static final String NOTES_MESSAGE = "The notes must not be blank; send null when there are none.";

	private final AircraftService aircraft;
	private final Clock clock;

	AircraftController(AircraftService aircraft, Clock clock) {
		this.aircraft = aircraft;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<AircraftResponse> aircraft(
			@BoundedPage(allowedFilters = {"active", "operationTypeCode", "categoryCode", "q"}, allowedSorts = {
					"tailNumber", "manufacturerName", "modelName",
					"updatedAt"}, defaultSort = "tailNumber,asc", tieBreaker = "tailNumber") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		AircraftFilter filter = new AircraftFilter(activeFilter(page), codeFilter(page, "operationTypeCode"),
				codeFilter(page, "categoryCode"), textFilter(page));
		RepositoryPage<Aircraft> found = this.aircraft.aircraft(filter, repositoryPage(page), actor);
		return new ApiCollectionResponse<>(found.items().stream().map(AircraftResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), meta(response));
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<AircraftResponse>> createAircraft(@Valid @RequestBody CreateAircraftRequest request,
			ActorContext actor, HttpServletResponse response) {
		Aircraft created = this.aircraft.createAircraft(new Aircraft(request.tailNumber(),
				new AircraftModelKey(request.manufacturerName(), request.modelName()), request.operationTypeCode(),
				request.fuelTypeCode(), customerId(request.ownerCustomerId()), customerId(request.operatorCustomerId()),
				request.notes().orElse(null), true, null), actor);
		// A stored tail number needs no encoding.
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/aircraft/" + created.tailNumber()))
				.body(envelope(AircraftResponse.of(created), response));
	}

	@GetMapping("/{tailNumber}")
	ApiResponse<AircraftDetailResponse> aircraft(@PathVariable String tailNumber, ActorContext actor,
			HttpServletResponse response) {
		return envelope(AircraftDetailResponse.of(this.aircraft.aircraft(tailNumber(tailNumber), actor)), response);
	}

	@PutMapping(path = "/{tailNumber}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AircraftResponse> updateAircraft(@PathVariable String tailNumber,
			@Valid @RequestBody UpdateAircraftRequest request, ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored active state, whatever is passed here.
		Aircraft replacement = new Aircraft(tailNumber(tailNumber),
				new AircraftModelKey(request.manufacturerName(), request.modelName()), request.operationTypeCode(),
				request.fuelTypeCode(), customerId(request.ownerCustomerId()), customerId(request.operatorCustomerId()),
				request.notes().orElse(null), true, null);
		return envelope(AircraftResponse.of(this.aircraft.updateAircraft(replacement, actor)), response);
	}

	@PostMapping(path = "/{tailNumber}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AircraftResponse> deactivateAircraft(@PathVariable String tailNumber, ActorContext actor,
			HttpServletResponse response) {
		return envelope(AircraftResponse.of(this.aircraft.deactivateAircraft(tailNumber(tailNumber), actor)), response);
	}

	@PostMapping(path = "/{tailNumber}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AircraftResponse> activateAircraft(@PathVariable String tailNumber, ActorContext actor,
			HttpServletResponse response) {
		return envelope(AircraftResponse.of(this.aircraft.activateAircraft(tailNumber(tailNumber), actor)), response);
	}

	private <T> ApiResponse<T> envelope(T data, HttpServletResponse response) {
		return new ApiResponse<>(data, meta(response));
	}

	// The correlation filter has already put the request ID on the response.
	private ApiMeta meta(HttpServletResponse response) {
		return new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
	}

	// No aircraft has a tail number of another form, and the service fails on a
	// blank one.
	private static String tailNumber(String path) {
		String tailNumber = normalizedCode(path);
		if (!tailNumber.matches(STORED_TAIL_NUMBER)) {
			throw new ApiException(HttpStatus.NOT_FOUND, "AIRCRAFT_NOT_FOUND", "The aircraft was not found.");
		}
		return tailNumber;
	}

	// The body's format admits 19 digits, some of which no BIGINT holds, so no
	// customer has them.
	private static Long customerId(Optional<String> sent) {
		return sent.map(value -> {
			try {
				return Long.valueOf(value);
			} catch (NumberFormatException exception) {
				throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "The customer was not found.");
			}
		}).orElse(null);
	}

	private static RepositoryPageRequest repositoryPage(ApiPageRequest page) {
		ApiSort first = page.sort().getFirst();
		List<ApiSort> rest = page.sort().subList(1, page.sort().size());
		if (!rest.isEmpty() && !rest.equals(List.of(TIE_BREAKER))) {
			throw invalid("Only one sort field is supported, optionally followed by tailNumber,asc.");
		}
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		return new RepositoryPageRequest((int) offset, page.size(), first.field(),
				Direction.valueOf(first.direction().name()));
	}

	private static String codeFilter(ApiPageRequest page, String filter) {
		String value = single(page, filter);
		if (value == null) {
			return null;
		}
		String code = normalizedCode(value);
		if (!code.matches(CODE_FORMAT)) {
			throw invalid(filter + " must be a code.");
		}
		return code;
	}

	private static String textFilter(ApiPageRequest page) {
		String value = single(page, "q");
		// PostgreSQL text cannot hold the NUL character.
		if (value != null && value.indexOf('\0') >= 0) {
			throw invalid("q must not contain the NUL character.");
		}
		return value;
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

	private static String code(JsonNode value) {
		String sent = text(value);
		return sent == null ? null : normalizedCode(sent);
	}

	/** A new aircraft, trimmed, with its tail number and codes uppercased. */
	record CreateAircraftRequest(@NotNull @Pattern(regexp = TAIL_TEXT, message = TAIL_TEXT_MESSAGE) String tailNumber,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String manufacturerName,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String modelName,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String operationTypeCode,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String fuelTypeCode,
			@NotNull(message = OWNER_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ID_FORMAT, message = ID_MESSAGE) String> ownerCustomerId,
			@NotNull(message = OPERATOR_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ID_FORMAT, message = ID_MESSAGE) String> operatorCustomerId,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static CreateAircraftRequest fromJson(@JsonProperty("tailNumber") JsonNode tailNumber,
				@JsonProperty("manufacturerName") JsonNode manufacturerName,
				@JsonProperty("modelName") JsonNode modelName,
				@JsonProperty("operationTypeCode") JsonNode operationTypeCode,
				@JsonProperty("fuelTypeCode") JsonNode fuelTypeCode,
				@JsonProperty("ownerCustomerId") JsonNode ownerCustomerId,
				@JsonProperty("operatorCustomerId") JsonNode operatorCustomerId,
				@JsonProperty("notes") JsonNode notes) {
			return new CreateAircraftRequest(text(tailNumber), text(manufacturerName), text(modelName),
					code(operationTypeCode), code(fuelTypeCode), nullableText(ownerCustomerId),
					nullableText(operatorCustomerId), nullableText(notes));
		}
	}

	/**
	 * A replacement of everything but the tail number and the active state.
	 */
	record UpdateAircraftRequest(
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String manufacturerName,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String modelName,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String operationTypeCode,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String fuelTypeCode,
			@NotNull(message = OWNER_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ID_FORMAT, message = ID_MESSAGE) String> ownerCustomerId,
			@NotNull(message = OPERATOR_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ID_FORMAT, message = ID_MESSAGE) String> operatorCustomerId,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static UpdateAircraftRequest fromJson(@JsonProperty("manufacturerName") JsonNode manufacturerName,
				@JsonProperty("modelName") JsonNode modelName,
				@JsonProperty("operationTypeCode") JsonNode operationTypeCode,
				@JsonProperty("fuelTypeCode") JsonNode fuelTypeCode,
				@JsonProperty("ownerCustomerId") JsonNode ownerCustomerId,
				@JsonProperty("operatorCustomerId") JsonNode operatorCustomerId,
				@JsonProperty("notes") JsonNode notes) {
			return new UpdateAircraftRequest(text(manufacturerName), text(modelName), code(operationTypeCode),
					code(fuelTypeCode), nullableText(ownerCustomerId), nullableText(operatorCustomerId),
					nullableText(notes));
		}
	}

	record AircraftResponse(String tailNumber, String manufacturerName, String modelName, String operationTypeCode,
			String fuelTypeCode, @JsonInclude(JsonInclude.Include.ALWAYS) GeneratedId ownerCustomerId,
			@JsonInclude(JsonInclude.Include.ALWAYS) GeneratedId operatorCustomerId,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes, boolean active, Instant createdAt,
			Instant updatedAt) {

		static AircraftResponse of(Aircraft aircraft) {
			return new AircraftResponse(aircraft.tailNumber(), aircraft.modelKey().manufacturerName(),
					aircraft.modelKey().modelName(), aircraft.operationTypeCode(), aircraft.fuelTypeCode(),
					generatedId(aircraft.ownerCustomerId()), generatedId(aircraft.operatorCustomerId()),
					aircraft.notes(), aircraft.active(), aircraft.audit().createdAt(), aircraft.audit().updatedAt());
		}

		private static GeneratedId generatedId(Long id) {
			return id == null ? null : GeneratedId.from(id);
		}
	}

	record AircraftDetailResponse(AircraftResponse aircraft, AircraftCatalogController.ModelResponse model,
			AircraftCatalogController.CategoryResponse category, FuelTypeResponse fuelType,
			@JsonInclude(JsonInclude.Include.ALWAYS) CustomerSummaryResponse owner,
			@JsonInclude(JsonInclude.Include.ALWAYS) CustomerSummaryResponse operator) {

		static AircraftDetailResponse of(AircraftDetail detail) {
			return new AircraftDetailResponse(AircraftResponse.of(detail.aircraft()),
					AircraftCatalogController.ModelResponse.of(detail.model()),
					AircraftCatalogController.CategoryResponse.of(detail.category()),
					FuelTypeResponse.of(detail.fuelType()), CustomerSummaryResponse.of(detail.owner()),
					CustomerSummaryResponse.of(detail.operator()));
		}
	}

	record FuelTypeResponse(String code, String name, String defaultUnit, boolean active) {

		static FuelTypeResponse of(AircraftFuelType type) {
			return new FuelTypeResponse(type.code(), type.name(), type.defaultUnit(), type.active());
		}
	}

	record CustomerSummaryResponse(GeneratedId customerId, String name, boolean active) {

		// Null when the aircraft has no such customer.
		static CustomerSummaryResponse of(CustomerSummary customer) {
			return customer == null
					? null
					: new CustomerSummaryResponse(GeneratedId.from(customer.customerId()), customer.name(),
							customer.active());
		}
	}
}
