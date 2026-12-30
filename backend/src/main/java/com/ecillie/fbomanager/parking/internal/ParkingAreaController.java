package com.ecillie.fbomanager.parking.internal;

import static com.ecillie.fbomanager.parking.internal.ParkingResponses.envelope;
import static com.ecillie.fbomanager.parking.internal.ParkingResponses.pathCode;
import static com.ecillie.fbomanager.web.RequestText.nullableCode;
import static com.ecillie.fbomanager.web.RequestText.nullableText;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.parking.ParkingAreaService;
import com.ecillie.fbomanager.parking.ParkingAreaService.AreaNode;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiResponse;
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
import java.util.List;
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

/** Reads and writes parking areas. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/parking-areas")
class ParkingAreaController {

	// The form of a stored area code.
	private static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9_-]{0,31}";

	private static final String CODE_MESSAGE = "The code must be a letter or digit followed by up to 31 letters, digits, underscores or hyphens.";

	// The database text types hold neither NUL nor an unpaired surrogate.
	private static final String CHARACTER = "[^\\x00\\p{Cs}]";

	private static final String NAME_FORMAT = CHARACTER + "{1,120}";

	private static final String NAME_MESSAGE = "The name must be 1 to 120 characters.";

	private static final String PARENT_REQUIRED_MESSAGE = "The parent area is required; send null when there is none.";

	private static final String NOTES_REQUIRED_MESSAGE = "The notes are required; send null when there are none.";

	private static final String NOTES_FORMAT = CHARACTER + "+";

	private static final String NOTES_MESSAGE = "The notes must not be blank; send null when there are none.";

	// The service does not bound a reason, and the audit log fails on a longer one.
	private static final String REASON_FORMAT = CHARACTER + "{1,500}";

	private static final String REASON_MESSAGE = "The reason must be 1 to 500 characters.";

	private final ParkingAreaService areas;
	private final Clock clock;

	ParkingAreaController(ParkingAreaService areas, Clock clock) {
		this.areas = areas;
		this.clock = clock;
	}

	@GetMapping
	ApiResponse<List<AreaResponse>> areas(ActorContext actor, HttpServletResponse response) {
		return envelope(this.areas.areas(actor).stream().map(AreaResponse::of).toList(), this.clock, response);
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<AreaResponse>> createArea(@Valid @RequestBody CreateAreaRequest request,
			ActorContext actor, HttpServletResponse response) {
		AreaNode created = this.areas.createArea(new ParkingArea(request.code(), request.parentAreaCode().orElse(null),
				request.name(), request.notes().orElse(null), true, null), actor);
		// A stored area code needs no encoding.
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/parking-areas/" + created.area().areaCode()))
				.body(envelope(AreaResponse.of(created), this.clock, response));
	}

	@GetMapping("/{areaCode}")
	ApiResponse<AreaResponse> area(@PathVariable String areaCode, ActorContext actor, HttpServletResponse response) {
		return envelope(AreaResponse.of(this.areas.area(areaCode(areaCode), actor)), this.clock, response);
	}

	@PutMapping(path = "/{areaCode}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AreaResponse> updateArea(@PathVariable String areaCode, @Valid @RequestBody UpdateAreaRequest request,
			ActorContext actor, HttpServletResponse response) {
		// The service keeps the stored active state, whatever is passed here.
		ParkingArea replacement = new ParkingArea(areaCode(areaCode), request.parentAreaCode().orElse(null),
				request.name(), request.notes().orElse(null), true, null);
		return envelope(AreaResponse.of(this.areas.updateArea(replacement, actor)), this.clock, response);
	}

	@PostMapping(path = "/{areaCode}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AreaResponse> deactivateArea(@PathVariable String areaCode,
			@Valid @RequestBody(required = false) DeactivateAreaRequest request, ActorContext actor,
			HttpServletResponse response) {
		String reason = request == null ? null : request.reason();
		return envelope(AreaResponse.of(this.areas.deactivateArea(areaCode(areaCode), reason, actor)), this.clock,
				response);
	}

	@PostMapping(path = "/{areaCode}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AreaResponse> activateArea(@PathVariable String areaCode, ActorContext actor,
			HttpServletResponse response) {
		return envelope(AreaResponse.of(this.areas.activateArea(areaCode(areaCode), actor)), this.clock, response);
	}

	private static String areaCode(String path) {
		return pathCode(path, CODE_FORMAT, "PARKING_AREA_NOT_FOUND", "The parking area was not found.");
	}

	/** A new area, trimmed, with its codes uppercased. */
	record CreateAreaRequest(@NotNull @Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String code,
			@NotNull(message = PARENT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> parentAreaCode,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static CreateAreaRequest fromJson(@JsonProperty("code") JsonNode code,
				@JsonProperty("parentAreaCode") JsonNode parentAreaCode, @JsonProperty("name") JsonNode name,
				@JsonProperty("notes") JsonNode notes) {
			return new CreateAreaRequest(RequestText.code(code), nullableCode(parentAreaCode), text(name),
					nullableText(notes));
		}
	}

	/** A replacement of everything but the code and the active state. */
	record UpdateAreaRequest(
			@NotNull(message = PARENT_REQUIRED_MESSAGE) Optional<@Pattern(regexp = CODE_FORMAT, message = CODE_MESSAGE) String> parentAreaCode,
			@NotNull @Pattern(regexp = NAME_FORMAT, message = NAME_MESSAGE) String name,
			@NotNull(message = NOTES_REQUIRED_MESSAGE) Optional<@Pattern(regexp = NOTES_FORMAT, message = NOTES_MESSAGE) String> notes) {

		@JsonCreator
		static UpdateAreaRequest fromJson(@JsonProperty("parentAreaCode") JsonNode parentAreaCode,
				@JsonProperty("name") JsonNode name, @JsonProperty("notes") JsonNode notes) {
			return new UpdateAreaRequest(nullableCode(parentAreaCode), text(name), nullableText(notes));
		}
	}

	/** Why an area closes, trimmed. The body and the reason may both be absent. */
	record DeactivateAreaRequest(@Pattern(regexp = REASON_FORMAT, message = REASON_MESSAGE) String reason) {

		@JsonCreator
		static DeactivateAreaRequest fromJson(@JsonProperty("reason") JsonNode reason) {
			return new DeactivateAreaRequest(text(reason));
		}
	}

	record AreaResponse(String code, @JsonInclude(JsonInclude.Include.ALWAYS) String parentAreaCode, String name,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes, boolean active, boolean open,
			List<AreaResponse> children, Instant createdAt, Instant updatedAt) {

		static AreaResponse of(AreaNode node) {
			ParkingArea area = node.area();
			return new AreaResponse(area.areaCode(), area.parentAreaCode(), area.name(), area.notes(), area.active(),
					node.open(), node.children().stream().map(AreaResponse::of).toList(), area.audit().createdAt(),
					area.audit().updatedAt());
		}
	}
}
