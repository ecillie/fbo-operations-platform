package com.ecillie.fbomanager.aircraft.internal;

import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftCategory;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftManufacturer;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModel;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelFilter;
import com.ecillie.fbomanager.aircraft.AircraftModels.AircraftModelKey;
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
import java.nio.charset.StandardCharsets;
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
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;

/** Reads and writes the aircraft catalog. */
@RestController
@RequestMapping(ApiConstants.V1_PATH)
class AircraftCatalogController {

	private static final String CATEGORIES = "/aircraft-categories";

	private static final String OPERATION_TYPES = "/aircraft-operation-types";

	private static final String MANUFACTURERS = "/aircraft-manufacturers";

	private static final String MODELS = MANUFACTURERS + "/{manufacturer}/models";

	private static final String CODE_FORMAT = "[A-Z][A-Z0-9_]{0,31}";

	private static final String CATEGORY_CODE_MESSAGE = "The category code must be a letter followed by up to 31 letters, digits or underscores.";

	// The service judges the form of an ICAO type code. This keeps out what the
	// model cannot hold: a blank value, and letters that uppercase into ASCII.
	private static final String ICAO_TEXT = "[\\x01-\\x7F]+";

	private static final String ICAO_TEXT_MESSAGE = "The ICAO type code must be ASCII text; send null when there is none.";

	private static final String ICAO_REQUIRED_MESSAGE = "The ICAO type code is required; send null when there is none.";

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

	@GetMapping(MANUFACTURERS)
	ApiCollectionResponse<ManufacturerResponse> manufacturers(
			@BoundedPage(allowedSorts = "name", defaultSort = {"name,asc"}, tieBreaker = "name") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		return collection(this.aircraft.manufacturers(repositoryPage(page), actor), ManufacturerResponse::of, page,
				response);
	}

	@PostMapping(path = MANUFACTURERS, produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<ManufacturerResponse>> createManufacturer(
			@Valid @RequestBody ManufacturerRequest request, ActorContext actor, HttpServletResponse response) {
		AircraftManufacturer manufacturer = this.aircraft
				.createManufacturer(new AircraftManufacturer(request.name(), null), actor);
		return created(MANUFACTURERS, manufacturer.name(), envelope(ManufacturerResponse.of(manufacturer), response));
	}

	@GetMapping(MANUFACTURERS + "/{manufacturer}")
	ApiResponse<ManufacturerResponse> manufacturer(@PathVariable String manufacturer, ActorContext actor,
			HttpServletResponse response) {
		return envelope(ManufacturerResponse.of(this.aircraft.manufacturer(manufacturerName(manufacturer), actor)),
				response);
	}

	@GetMapping(MODELS)
	ApiCollectionResponse<ModelResponse> models(@PathVariable String manufacturer,
			@BoundedPage(allowedFilters = "active", allowedSorts = "modelName", defaultSort = {
					"modelName,asc"}, tieBreaker = "modelName") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		Boolean active = activeFilter(page);
		// An unknown manufacturer is not found, rather than a list without models.
		String stored = this.aircraft.manufacturer(manufacturerName(manufacturer), actor).name();
		return collection(this.aircraft.models(new AircraftModelFilter(stored, active), repositoryPage(page), actor),
				ModelResponse::of, page, response);
	}

	@PostMapping(path = MODELS, produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<ModelResponse>> createModel(@PathVariable String manufacturer,
			@Valid @RequestBody CreateModelRequest request, ActorContext actor, HttpServletResponse response) {
		AircraftModelKey key = new AircraftModelKey(manufacturerName(manufacturer), request.modelName());
		AircraftModel model = this.aircraft.createModel(
				new AircraftModel(key, request.aircraftCategoryCode(), request.icaoTypeCode().orElse(null), true, null),
				actor);
		return created(MANUFACTURERS + "/" + pathSegment(model.key().manufacturerName()) + "/models",
				model.key().modelName(), envelope(ModelResponse.of(model), response));
	}

	@GetMapping(MODELS + "/{model}")
	ApiResponse<ModelResponse> model(@PathVariable String manufacturer, @PathVariable String model, ActorContext actor,
			HttpServletResponse response) {
		return envelope(ModelResponse.of(this.aircraft.model(modelKey(manufacturer, model), actor)), response);
	}

	@PutMapping(path = MODELS + "/{model}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<ModelResponse> updateModel(@PathVariable String manufacturer, @PathVariable String model,
			@Valid @RequestBody UpdateModelRequest request, ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored active state, whatever is passed here.
		AircraftModel replacement = new AircraftModel(modelKey(manufacturer, model), request.aircraftCategoryCode(),
				request.icaoTypeCode().orElse(null), true, null);
		return envelope(ModelResponse.of(this.aircraft.updateModel(replacement, actor)), response);
	}

	@PostMapping(path = MODELS + "/{model}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<ModelResponse> deactivateModel(@PathVariable String manufacturer, @PathVariable String model,
			ActorContext actor, HttpServletResponse response) {
		return envelope(ModelResponse.of(this.aircraft.deactivateModel(modelKey(manufacturer, model), actor)),
				response);
	}

	@PostMapping(path = MODELS + "/{model}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<ModelResponse> activateModel(@PathVariable String manufacturer, @PathVariable String model,
			ActorContext actor, HttpServletResponse response) {
		return envelope(ModelResponse.of(this.aircraft.activateModel(modelKey(manufacturer, model), actor)), response);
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

	private static <T> ResponseEntity<T> created(String collection, String key, T body) {
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + collection + "/" + pathSegment(key)))
				.body(body);
	}

	private static String pathSegment(String value) {
		return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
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

	private static String manufacturerName(String path) {
		return pathName(path, "AIRCRAFT_MANUFACTURER_NOT_FOUND", "The aircraft manufacturer was not found.");
	}

	private static AircraftModelKey modelKey(String manufacturer, String model) {
		return new AircraftModelKey(
				pathName(manufacturer, "AIRCRAFT_MODEL_NOT_FOUND", "The aircraft model was not found."),
				pathName(model, "AIRCRAFT_MODEL_NOT_FOUND", "The aircraft model was not found."));
	}

	// No record has a blank name, and the key types fail on one.
	private static String pathName(String path, String errorCode, String message) {
		if (path.isBlank()) {
			throw new ApiException(HttpStatus.NOT_FOUND, errorCode, message);
		}
		return path;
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

	record ManufacturerRequest(
			@NotNull @Pattern(regexp = "[^\\x00]{1,120}", message = "The name must be 1 to 120 characters.") String name) {

		@JsonCreator
		static ManufacturerRequest fromJson(@JsonProperty("name") JsonNode name) {
			return new ManufacturerRequest(text(name));
		}
	}

	/** A new model, trimmed, with its category code uppercased. */
	record CreateModelRequest(
			@NotNull @Pattern(regexp = "[^\\x00]{1,120}", message = "The name must be 1 to 120 characters.") String modelName,
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CATEGORY_CODE_MESSAGE) String aircraftCategoryCode,
			@NotNull(message = ICAO_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ICAO_TEXT, message = ICAO_TEXT_MESSAGE) String> icaoTypeCode) {

		@JsonCreator
		static CreateModelRequest fromJson(@JsonProperty("modelName") JsonNode modelName,
				@JsonProperty("aircraftCategoryCode") JsonNode aircraftCategoryCode,
				@JsonProperty("icaoTypeCode") JsonNode icaoTypeCode) {
			String category = text(aircraftCategoryCode);
			return new CreateModelRequest(text(modelName), category == null ? null : normalizedCode(category),
					nullableText(icaoTypeCode));
		}
	}

	/** A replacement of everything but the names and the active state. */
	record UpdateModelRequest(
			@NotNull @Pattern(regexp = CODE_FORMAT, message = CATEGORY_CODE_MESSAGE) String aircraftCategoryCode,
			@NotNull(message = ICAO_REQUIRED_MESSAGE) Optional<@Pattern(regexp = ICAO_TEXT, message = ICAO_TEXT_MESSAGE) String> icaoTypeCode) {

		@JsonCreator
		static UpdateModelRequest fromJson(@JsonProperty("aircraftCategoryCode") JsonNode aircraftCategoryCode,
				@JsonProperty("icaoTypeCode") JsonNode icaoTypeCode) {
			String category = text(aircraftCategoryCode);
			return new UpdateModelRequest(category == null ? null : normalizedCode(category),
					nullableText(icaoTypeCode));
		}
	}

	record ManufacturerResponse(String name) {

		static ManufacturerResponse of(AircraftManufacturer manufacturer) {
			return new ManufacturerResponse(manufacturer.name());
		}
	}

	record ModelResponse(String manufacturerName, String modelName, String aircraftCategoryCode,
			@JsonInclude(JsonInclude.Include.ALWAYS) String icaoTypeCode, boolean active) {

		static ModelResponse of(AircraftModel model) {
			return new ModelResponse(model.key().manufacturerName(), model.key().modelName(),
					model.aircraftCategoryCode(), model.icaoTypeCode(), model.active());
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
