package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationType;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftOperationTypeFilter;
import com.ecillie.fbomanager.aircraft.AircraftService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.NaturalKey;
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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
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

/** Reads and writes the aircraft categories and operation types. */
@RestController
@RequestMapping(ApiConstants.V1_PATH)
class AircraftCatalogController {

	private static final String CATEGORIES = "/aircraft-categories";

	private static final String OPERATION_TYPES = "/aircraft-operation-types";

	private static final String CODE_FORMAT = "[A-Z][A-Z0-9_]{0,31}";

	private final AircraftService aircraft;
	private final Clock clock;

	AircraftCatalogController(AircraftService aircraft, Clock clock) {
		this.aircraft = aircraft;
		this.clock = clock;
	}

	@GetMapping(CATEGORIES)
	ApiCollectionResponse<CategoryResponse> categories(
			@BoundedPage(allowedSorts = {"code", "name"}, defaultSort = {
					"name,asc"}, tieBreaker = "code") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		return collection(this.aircraft.categories(repositoryPage(page), actor), CategoryResponse::of, page, response);
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(path = CATEGORIES, produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<CategoryResponse>> createCategory(@Valid @RequestBody CreateRequest request,
			ActorContext actor, HttpServletResponse response) {
		AircraftCategory category = this.aircraft.createCategory(
				new AircraftCategory(request.code(), request.name(), request.description().orElse(null), null), actor);
		return created(CATEGORIES, category.code(), envelope(CategoryResponse.of(category), response));
	}

	@GetMapping(CATEGORIES + "/{code}")
	ApiResponse<CategoryResponse> category(@PathVariable String code, ActorContext actor,
			HttpServletResponse response) {
		return envelope(CategoryResponse.of(this.aircraft.category(categoryCode(code), actor)), response);
	}

	@PutMapping(path = CATEGORIES + "/{code}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CategoryResponse> updateCategory(@PathVariable String code, @Valid @RequestBody UpdateRequest request,
			ActorContext actor, HttpServletResponse response) {
		AircraftCategory category = new AircraftCategory(categoryCode(code), request.name(),
				request.description().orElse(null), null);
		return envelope(CategoryResponse.of(this.aircraft.updateCategory(category, actor)), response);
	}

	@GetMapping(OPERATION_TYPES)
	ApiCollectionResponse<OperationTypeResponse> operationTypes(
			@BoundedPage(allowedFilters = "active", allowedSorts = {"code", "name"}, defaultSort = {
					"name,asc"}, tieBreaker = "code") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		AircraftOperationTypeFilter filter = new AircraftOperationTypeFilter(activeFilter(page));
		return collection(this.aircraft.operationTypes(filter, repositoryPage(page), actor), OperationTypeResponse::of,
				page, response);
	}

	@PostMapping(path = OPERATION_TYPES, produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<OperationTypeResponse>> createOperationType(@Valid @RequestBody CreateRequest request,
			ActorContext actor, HttpServletResponse response) {
		AircraftOperationType type = this.aircraft.createOperationType(new AircraftOperationType(request.code(),
				request.name(), request.description().orElse(null), true, null), actor);
		return created(OPERATION_TYPES, type.code(), envelope(OperationTypeResponse.of(type), response));
	}

	@GetMapping(OPERATION_TYPES + "/{code}")
	ApiResponse<OperationTypeResponse> operationType(@PathVariable String code, ActorContext actor,
			HttpServletResponse response) {
		return envelope(OperationTypeResponse.of(this.aircraft.operationType(operationTypeCode(code), actor)),
				response);
	}

	@PutMapping(path = OPERATION_TYPES + "/{code}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<OperationTypeResponse> updateOperationType(@PathVariable String code,
			@Valid @RequestBody UpdateRequest request, ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored active state, whatever is passed here.
		AircraftOperationType type = new AircraftOperationType(operationTypeCode(code), request.name(),
				request.description().orElse(null), true, null);
		return envelope(OperationTypeResponse.of(this.aircraft.updateOperationType(type, actor)), response);
	}

	@PostMapping(path = OPERATION_TYPES + "/{code}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<OperationTypeResponse> deactivateOperationType(@PathVariable String code, ActorContext actor,
			HttpServletResponse response) {
		return envelope(OperationTypeResponse.of(this.aircraft.deactivateOperationType(operationTypeCode(code), actor)),
				response);
	}

	@PostMapping(path = OPERATION_TYPES + "/{code}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<OperationTypeResponse> activateOperationType(@PathVariable String code, ActorContext actor,
			HttpServletResponse response) {
		return envelope(OperationTypeResponse.of(this.aircraft.activateOperationType(operationTypeCode(code), actor)),
				response);
	}

	private <T> ApiResponse<T> envelope(T data, HttpServletResponse response) {
		return new ApiResponse<>(data, meta(response));
	}

	private <S, T> ApiCollectionResponse<T> collection(RepositoryPage<S> found, Function<S, T> mapper,
			ApiPageRequest page, HttpServletResponse response) {
		return new ApiCollectionResponse<>(found.items().stream().map(mapper).toList(),
				ApiPageMetadata.of(page, found.total()), meta(response));
	}

	// The correlation filter has already put the request ID on the response.
	private ApiMeta meta(HttpServletResponse response) {
		return new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
	}

	private static <T> ResponseEntity<T> created(String collection, String code, T body) {
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + collection + "/" + code)).body(body);
	}

	private static RepositoryPageRequest repositoryPage(ApiPageRequest page) {
		ApiSort first = page.sort().getFirst();
		// The repository breaks ties by ascending code only.
		if (!first.field().equals("code")
				&& page.sort().stream().anyMatch(sort -> sort.equals(new ApiSort("code", ApiSort.Direction.DESC)))) {
			throw invalid("code can only break ties in ascending order.");
		}
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		return new RepositoryPageRequest((int) offset, page.size(), first.field(),
				Direction.valueOf(first.direction().name()));
	}

	private static Boolean activeFilter(ApiPageRequest page) {
		List<String> values = page.filters().get("active");
		if (values == null) {
			return null;
		}
		if (values.size() != 1 || !(values.getFirst().equals("true") || values.getFirst().equals("false"))) {
			throw invalid("active must be true or false, supplied once.");
		}
		return Boolean.valueOf(values.getFirst());
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}

	private static String categoryCode(String path) {
		return pathCode(path, "AIRCRAFT_CATEGORY_NOT_FOUND", "The aircraft category was not found.");
	}

	private static String operationTypeCode(String path) {
		return pathCode(path, "OPERATION_TYPE_NOT_FOUND", "The operation type was not found.");
	}

	// No record can have a code of another form, and the service fails on a blank
	// one.
	private static String pathCode(String path, String errorCode, String message) {
		String code = normalizedCode(path);
		if (!code.matches(CODE_FORMAT)) {
			throw new ApiException(HttpStatus.NOT_FOUND, errorCode, message);
		}
		return code;
	}

	// Uppercasing turns some other letters into ASCII ones, so a value holding any
	// is left for the format to refuse. So is a blank one, on which NaturalKey
	// throws.
	private static String normalizedCode(String value) {
		String stripped = value.strip();
		return stripped.matches("\\p{ASCII}+") ? NaturalKey.code(stripped) : stripped;
	}

	// The exception makes the body unreadable, so the request is refused as a
	// whole.
	private static String text(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isString()) {
			throw new IllegalArgumentException("The value must be a string.");
		}
		return value.stringValue().strip();
	}

	// Null only when the property was not sent.
	private static Optional<String> nullableText(JsonNode value) {
		return value == null ? null : Optional.ofNullable(text(value));
	}

	/** A new category or operation type, trimmed, with its code uppercased. */
	record CreateRequest(
			@NotNull @Pattern(regexp = CODE_FORMAT, message = "The code must be a letter followed by up to 31 letters, digits or underscores.") String code,
			@NotNull @Pattern(regexp = "[^\\x00]{1,120}", message = "The name must be 1 to 120 characters.") String name,
			@NotNull(message = "The description is required; send null when there is none.") Optional<@Pattern(regexp = "[^\\x00]+", message = "The description must not be blank; send null when there is none.") String> description) {

		@JsonCreator
		static CreateRequest fromJson(@JsonProperty("code") JsonNode code, @JsonProperty("name") JsonNode name,
				@JsonProperty("description") JsonNode description) {
			String sent = text(code);
			return new CreateRequest(sent == null ? null : normalizedCode(sent), text(name), nullableText(description));
		}
	}

	/** A replacement of everything but the code, which never changes. */
	record UpdateRequest(
			@NotNull @Pattern(regexp = "[^\\x00]{1,120}", message = "The name must be 1 to 120 characters.") String name,
			@NotNull(message = "The description is required; send null when there is none.") Optional<@Pattern(regexp = "[^\\x00]+", message = "The description must not be blank; send null when there is none.") String> description) {

		@JsonCreator
		static UpdateRequest fromJson(@JsonProperty("name") JsonNode name,
				@JsonProperty("description") JsonNode description) {
			return new UpdateRequest(text(name), nullableText(description));
		}
	}

	record CategoryResponse(String code, String name, @JsonInclude(JsonInclude.Include.ALWAYS) String description) {

		static CategoryResponse of(AircraftCategory category) {
			return new CategoryResponse(category.code(), category.name(), category.description());
		}
	}

	record OperationTypeResponse(String code, String name, @JsonInclude(JsonInclude.Include.ALWAYS) String description,
			boolean active) {

		static OperationTypeResponse of(AircraftOperationType type) {
			return new OperationTypeResponse(type.code(), type.name(), type.description(), type.active());
		}
	}
}
