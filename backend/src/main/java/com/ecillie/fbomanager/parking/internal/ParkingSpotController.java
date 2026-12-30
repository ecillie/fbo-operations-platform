package com.ecillie.fbomanager.parking.internal;

import static com.ecillie.fbomanager.parking.internal.ParkingResponses.envelope;
import static com.ecillie.fbomanager.parking.internal.ParkingResponses.meta;
import static com.ecillie.fbomanager.parking.internal.ParkingResponses.pathCode;
import static com.ecillie.fbomanager.web.RequestText.code;
import static com.ecillie.fbomanager.web.RequestText.normalizedCode;
import static com.ecillie.fbomanager.web.RequestText.nullableText;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingSpotModels.PreferenceSource;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotPreference;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.parking.ParkingSpotService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import com.ecillie.fbomanager.web.RequestText;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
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

/** Reads and writes parking spots. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/parking-spots")
class ParkingSpotController {

	// The repository breaks ties by ascending spot code only.
	private static final ApiSort TIE_BREAKER = new ApiSort("spotCode", ApiSort.Direction.ASC);

	// The form of a stored spot or area code.
	private static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9_-]{0,31}";

	private static final String CODE_MESSAGE = "The code must be a letter or digit followed by up to 31 letters, digits, underscores or hyphens.";

	// The form of a stored aircraft category code.
	private static final String CATEGORY_FORMAT = "[A-Z][A-Z0-9_]{0,31}";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String CHARACTER = "[^\\x00\\p{Cs}]";

	private static final String NAME_FORMAT = CHARACTER + "{1,120}";

	private static final String NAME_MESSAGE = "The name must be 1 to 120 characters.";

	private static final String NOTES_REQUIRED_MESSAGE = "The notes are required; send null when there are none.";

	private static final String NOTES_FORMAT = CHARACTER + "+";

	private static final String NOTES_MESSAGE = "The notes must not be blank; send null when there are none.";

	// The service does not bound a reason, and the audit log fails on a longer one.
	private static final String REASON_FORMAT = CHARACTER + "{1,500}";

	private static final String REASON_MESSAGE = "The reason must be 1 to 500 characters.";

	private final ParkingSpotService spots;
	private final Clock clock;

	ParkingSpotController(ParkingSpotService spots, Clock clock) {
		this.spots = spots;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<SpotResponse> spots(@BoundedPage(allowedFilters = {"areaCode", "operationalStatus",
			"occupied", "available", "preferredForCategory"}, allowedSorts = {"spotCode", "name", "areaCode",
					"operationalStatus"}, defaultSort = "spotCode,asc", tieBreaker = "spotCode") ApiPageRequest page,
			ActorContext actor, HttpServletRequest request, HttpServletResponse response) {
		SpotViewFilter filter = new SpotViewFilter(areaFilter(page), statusFilter(page),
				booleanFilter(page, "occupied"), booleanFilter(page, "available"), categoryFilter(page));
		// Preferred spots come by rank. The page request cannot tell a sent sort from
		// the default one, so the raw parameter is read.
		if (filter.preferredForCategory() != null && request.getParameter("sort") != null) {
			throw invalid("sort cannot be combined with preferredForCategory.");
		}
		RepositoryPage<SpotView> found = this.spots.spots(filter, repositoryPage(page), actor);
		return new ApiCollectionResponse<>(found.items().stream().map(SpotResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), meta(this.clock, response));
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<SpotResponse>> createSpot(@Valid @RequestBody CreateSpotRequest request,
			ActorContext actor, HttpServletResponse response) {
		SpotView created = this.spots.createSpot(new ParkingSpot(request.code(), request.areaCode(), request.name(),
				OperationalStatus.AVAILABLE, request.notes().orElse(null), null), actor);
		// A stored spot code needs no encoding.
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/parking-spots/" + created.spot().spotCode()))
				.body(envelope(SpotResponse.of(created), this.clock, response));
	}

	@GetMapping("/{spotCode}")
	ApiResponse<SpotResponse> spot(@PathVariable String spotCode, ActorContext actor, HttpServletResponse response) {
		return envelope(SpotResponse.of(this.spots.spot(spotCode(spotCode), actor)), this.clock, response);
	}

	@PutMapping(path = "/{spotCode}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<SpotResponse> updateSpot(@PathVariable String spotCode, @Valid @RequestBody UpdateSpotRequest request,
			ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored status, whatever is passed here.
		ParkingSpot replacement = new ParkingSpot(spotCode(spotCode), request.areaCode(), request.name(),
				OperationalStatus.AVAILABLE, request.notes().orElse(null), null);
		return envelope(SpotResponse.of(this.spots.updateSpot(replacement, actor)), this.clock, response);
	}

	@PostMapping(path = "/{spotCode}/take-out-of-service", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<SpotResponse> takeOutOfService(@PathVariable String spotCode,
			@Valid @RequestBody(required = false) TakeOutOfServiceRequest request, ActorContext actor,
			HttpServletResponse response) {
		String reason = request == null ? null : request.reason();
		return envelope(SpotResponse.of(this.spots.takeOutOfService(spotCode(spotCode), reason, actor)), this.clock,
				response);
	}

	@PostMapping(path = "/{spotCode}/return-to-service", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<SpotResponse> returnToService(@PathVariable String spotCode, ActorContext actor,
			HttpServletResponse response) {
		return envelope(SpotResponse.of(this.spots.returnToService(spotCode(spotCode), actor)), this.clock, response);
	}

	private static String spotCode(String path) {
		return pathCode(path, CODE_FORMAT, "PARKING_SPOT_NOT_FOUND", "The parking spot was not found.");
	}

	private static RepositoryPageRequest repositoryPage(ApiPageRequest page) {
		ApiSort first = page.sort().getFirst();
		List<ApiSort> rest = page.sort().subList(1, page.sort().size());
		if (!rest.isEmpty() && !rest.equals(List.of(TIE_BREAKER))) {
			throw invalid("Only one sort field is supported, optionally followed by spotCode,asc.");
		}
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		String field = first.field().equals("areaCode") ? "parkingAreaCode" : first.field();
		return new RepositoryPageRequest((int) offset, page.size(), field, Direction.valueOf(first.direction().name()));
	}

	// An area that cannot exist is refused as one that does not.
	private static String areaFilter(ApiPageRequest page) {
		String value = single(page, "areaCode");
		return value == null
				? null
				: pathCode(value, CODE_FORMAT, "PARKING_AREA_NOT_FOUND", "The parking area was not found.");
	}

	private static String categoryFilter(ApiPageRequest page) {
		String value = single(page, "preferredForCategory");
		if (value == null) {
			return null;
		}
		String code = normalizedCode(value);
		if (!code.matches(CATEGORY_FORMAT)) {
			throw invalid("preferredForCategory must be a code.");
		}
		return code;
	}

	private static OperationalStatus statusFilter(ApiPageRequest page) {
		String value = single(page, "operationalStatus");
		if (value == null) {
			return null;
		}
		try {
			return OperationalStatus.valueOf(value);
		} catch (IllegalArgumentException exception) {
			throw invalid("operationalStatus must be AVAILABLE or OUT_OF_SERVICE.");
		}
	}

	private static Boolean booleanFilter(ApiPageRequest page, String filter) {
		String value = single(page, filter);
		if (value == null) {
			return null;
		}
		if (!value.equals("true") && !value.equals("false")) {
			throw invalid(filter + " must be true or false.");
		}
		return Boolean.valueOf(value);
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

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}

	/** A new spot, trimmed, with its codes uppercased. */
	record CreateSpotRequest(@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String code,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String areaCode,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static CreateSpotRequest fromJson(@JsonProperty("code") JsonNode code,
				@JsonProperty("areaCode") JsonNode areaCode, @JsonProperty("name") JsonNode name,
				@JsonProperty("notes") JsonNode notes) {
			return new CreateSpotRequest(RequestText.code(code), RequestText.code(areaCode), text(name),
					nullableText(notes));
		}
	}

	/** A replacement of everything but the code and the status. */
	record UpdateSpotRequest(@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String areaCode,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static UpdateSpotRequest fromJson(@JsonProperty("areaCode") JsonNode areaCode,
				@JsonProperty("name") JsonNode name, @JsonProperty("notes") JsonNode notes) {
			return new UpdateSpotRequest(code(areaCode), text(name), nullableText(notes));
		}
	}

	/** Why a spot closes, trimmed. The body and the reason may both be absent. */
	record TakeOutOfServiceRequest(@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String reason) {

		@JsonCreator
		static TakeOutOfServiceRequest fromJson(@JsonProperty("reason") JsonNode reason) {
			return new TakeOutOfServiceRequest(text(reason));
		}
	}

	record SpotResponse(String code, String areaCode, String name,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes, OperationalStatus operationalStatus,
			boolean occupied, boolean available, @JsonInclude(JsonInclude.Include.ALWAYS) PreferenceResponse preference,
			Instant createdAt, Instant updatedAt) {

		static SpotResponse of(SpotView view) {
			ParkingSpot spot = view.spot();
			return new SpotResponse(spot.spotCode(), spot.parkingAreaCode(), spot.name(), spot.notes(), spot.status(),
					view.occupied(), view.available(), PreferenceResponse.of(view.preference()),
					spot.audit().createdAt(), spot.audit().updatedAt());
		}
	}

	record PreferenceResponse(short rank, PreferenceSource source, String sourceCode) {

		// Null unless the spots were asked for by category.
		static PreferenceResponse of(SpotPreference preference) {
			return preference == null
					? null
					: new PreferenceResponse(preference.rank(), preference.source(), preference.sourceCode());
		}
	}
}
