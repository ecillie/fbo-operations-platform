package com.ecillie.fbomanager.services.internal;

import static com.ecillie.fbomanager.web.ApiQuery.invalid;
import static com.ecillie.fbomanager.web.ApiQuery.repositoryPage;
import static com.ecillie.fbomanager.web.ApiQuery.single;
import static com.ecillie.fbomanager.web.RequestText.nullableCode;
import static com.ecillie.fbomanager.web.RequestText.pathCode;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.services.ServiceTypeService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.BoundedPage;
import com.ecillie.fbomanager.web.RequestText;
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
import java.util.Optional;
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

/** Reads and writes service types. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/service-types")
class ServiceTypeController {

	// The form of a stored type or unit code.
	private static final String CODE_FORMAT = "[A-Z][A-Z0-9_]{0,31}";

	private static final String CODE_MESSAGE = "The code must be a letter followed by up to 31 letters, digits or underscores.";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String CHARACTER = "[^\\x00\\p{Cs}]";

	private static final String NAME_FORMAT = CHARACTER + "{1,120}";

	private static final String NAME_MESSAGE = "The name must be 1 to 120 characters.";

	private static final String FUEL_SERVICE_MESSAGE = "The fuel flag is required.";

	private static final String UNIT_REQUIRED_MESSAGE = "The default unit is required; send null when there is none.";

	// The service does not bound a reason, and the audit log fails on a longer one.
	private static final String REASON_FORMAT = CHARACTER + "{1,500}";

	private static final String REASON_MESSAGE = "The reason must be 1 to 500 characters.";

	private final ServiceTypeService types;
	private final Clock clock;

	ServiceTypeController(ServiceTypeService types, Clock clock) {
		this.types = types;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<TypeResponse> types(
			@BoundedPage(allowedFilters = "active", allowedSorts = {"code",
					"name"}, defaultSort = "code,asc", tieBreaker = "code") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		RepositoryPage<ServiceType> found = this.types.types(activeFilter(page), repositoryPage(page, "code"), actor);
		return new ApiCollectionResponse<>(found.items().stream().map(TypeResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), ApiMeta.of(this.clock, response));
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<TypeResponse>> createType(@Valid @RequestBody CreateTypeRequest request,
			ActorContext actor, HttpServletResponse response) {
		ServiceType created = this.types.createType(new ServiceType(request.code(), request.name(),
				request.fuelService(), request.defaultUnit().orElse(null), true, null), actor);
		// A stored type code needs no encoding.
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/service-types/" + created.code()))
				.body(ApiResponse.of(TypeResponse.of(created), this.clock, response));
	}

	@GetMapping("/{code}")
	ApiResponse<TypeResponse> type(@PathVariable String code, ActorContext actor, HttpServletResponse response) {
		return ApiResponse.of(TypeResponse.of(this.types.type(typeCode(code), actor)), this.clock, response);
	}

	@PutMapping(path = "/{code}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<TypeResponse> updateType(@PathVariable String code, @Valid @RequestBody UpdateTypeRequest request,
			ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored active state.
		ServiceType update = new ServiceType(typeCode(code), request.name(), request.fuelService(),
				request.defaultUnit().orElse(null), true, null);
		return ApiResponse.of(TypeResponse.of(this.types.updateType(update, actor)), this.clock, response);
	}

	@PostMapping(path = "/{code}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<TypeResponse> deactivateType(@PathVariable String code,
			@Valid @RequestBody(required = false) DeactivateTypeRequest request, ActorContext actor,
			HttpServletResponse response) {
		String reason = request == null ? null : request.reason();
		return ApiResponse.of(TypeResponse.of(this.types.deactivateType(typeCode(code), reason, actor)), this.clock,
				response);
	}

	@PostMapping(path = "/{code}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<TypeResponse> activateType(@PathVariable String code, ActorContext actor,
			HttpServletResponse response) {
		return ApiResponse.of(TypeResponse.of(this.types.activateType(typeCode(code), actor)), this.clock, response);
	}

	private static String typeCode(String path) {
		return pathCode(path, CODE_FORMAT, "SERVICE_TYPE_NOT_FOUND", "The service type was not found.");
	}

	private static Boolean activeFilter(ApiPageRequest page) {
		String value = single(page, "active");
		if (value == null) {
			return null;
		}
		if (!value.equals("true") && !value.equals("false")) {
			throw invalid("active must be true or false.");
		}
		return Boolean.valueOf(value);
	}

	// Null when not sent; any JSON type but a boolean makes the body unreadable.
	private static Boolean flag(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isBoolean()) {
			throw new IllegalArgumentException("The value must be a boolean.");
		}
		return value.booleanValue();
	}

	/** A new type, trimmed, with its codes uppercased. */
	record CreateTypeRequest(@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String code,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = FUEL_SERVICE_MESSAGE) Boolean fuelService,
			@NotNull(message = UNIT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> defaultUnit) {

		@JsonCreator
		static CreateTypeRequest fromJson(@JsonProperty("code") JsonNode code, @JsonProperty("name") JsonNode name,
				@JsonProperty("fuelService") JsonNode fuelService, @JsonProperty("defaultUnit") JsonNode defaultUnit) {
			return new CreateTypeRequest(RequestText.code(code), text(name), flag(fuelService),
					nullableCode(defaultUnit));
		}
	}

	/** A replacement of everything but the code and the active state. */
	record UpdateTypeRequest(@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = FUEL_SERVICE_MESSAGE) Boolean fuelService,
			@NotNull(message = UNIT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> defaultUnit) {

		@JsonCreator
		static UpdateTypeRequest fromJson(@JsonProperty("name") JsonNode name,
				@JsonProperty("fuelService") JsonNode fuelService, @JsonProperty("defaultUnit") JsonNode defaultUnit) {
			return new UpdateTypeRequest(text(name), flag(fuelService), nullableCode(defaultUnit));
		}
	}

	/**
	 * Why a type is retired, trimmed. The body and the reason may both be absent.
	 */
	record DeactivateTypeRequest(@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String reason) {

		@JsonCreator
		static DeactivateTypeRequest fromJson(@JsonProperty("reason") JsonNode reason) {
			return new DeactivateTypeRequest(text(reason));
		}
	}

	record TypeResponse(String code, String name, boolean fuelService,
			@JsonInclude(JsonInclude.Include.ALWAYS) String defaultUnit, boolean active, Instant createdAt,
			Instant updatedAt) {

		static TypeResponse of(ServiceType type) {
			return new TypeResponse(type.code(), type.name(), type.fuelService(), type.defaultUnit(), type.active(),
					type.audit().createdAt(), type.audit().updatedAt());
		}
	}
}
