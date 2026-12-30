package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.ParkingPreferenceService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiResponse;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Reads and writes the aircraft categories preferred by areas and spots. */
@RestController
@RequestMapping(ApiConstants.V1_PATH)
class ParkingPreferenceController {

	private static final String AREA_PREFERENCES = "/parking-areas/{areaCode}/preferences";

	private static final String SPOT_PREFERENCES = "/parking-spots/{spotCode}/preferences";

	// The forms of stored area, spot and category codes.
	private static final String PARKING_CODE_FORMAT = "[A-Z0-9][A-Z0-9_-]{0,31}";

	private static final String CATEGORY_CODE_FORMAT = "[A-Z][A-Z0-9_]{0,31}";

	private static final String RANK_MESSAGE = "The rank must be a whole number from 1 to 32767.";

	private final ParkingPreferenceService preferences;
	private final Clock clock;

	ParkingPreferenceController(ParkingPreferenceService preferences, Clock clock) {
		this.preferences = preferences;
		this.clock = clock;
	}

	@GetMapping(AREA_PREFERENCES)
	ApiResponse<List<AreaPreferenceResponse>> areaPreferences(@PathVariable String areaCode, ActorContext actor,
			HttpServletResponse response) {
		return envelope(this.preferences.areaPreferences(areaCode(areaCode), actor).stream()
				.map(AreaPreferenceResponse::of).toList(), response);
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PutMapping(path = AREA_PREFERENCES + "/{categoryCode}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<AreaPreferenceResponse> saveAreaPreference(@PathVariable String areaCode,
			@PathVariable String categoryCode, @Valid @RequestBody SavePreferenceRequest request, ActorContext actor,
			HttpServletResponse response) {
		ParkingAreaPreference preference = new ParkingAreaPreference(areaCode(areaCode), categoryCode(categoryCode),
				request.rank().shortValueExact(), null);
		return envelope(AreaPreferenceResponse.of(this.preferences.saveAreaPreference(preference, actor)), response);
	}

	@DeleteMapping(AREA_PREFERENCES + "/{categoryCode}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeAreaPreference(@PathVariable String areaCode, @PathVariable String categoryCode, ActorContext actor) {
		this.preferences.removeAreaPreference(removalCode(areaCode, PARKING_CODE_FORMAT),
				removalCode(categoryCode, CATEGORY_CODE_FORMAT), actor);
	}

	@GetMapping(SPOT_PREFERENCES)
	ApiResponse<List<SpotPreferenceResponse>> spotPreferences(@PathVariable String spotCode, ActorContext actor,
			HttpServletResponse response) {
		return envelope(this.preferences.spotPreferences(spotCode(spotCode), actor).stream()
				.map(SpotPreferenceResponse::of).toList(), response);
	}

	@PutMapping(path = SPOT_PREFERENCES + "/{categoryCode}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<SpotPreferenceResponse> saveSpotPreference(@PathVariable String spotCode,
			@PathVariable String categoryCode, @Valid @RequestBody SavePreferenceRequest request, ActorContext actor,
			HttpServletResponse response) {
		ParkingSpotPreference preference = new ParkingSpotPreference(spotCode(spotCode), categoryCode(categoryCode),
				request.rank().shortValueExact(), null);
		return envelope(SpotPreferenceResponse.of(this.preferences.saveSpotPreference(preference, actor)), response);
	}

	@DeleteMapping(SPOT_PREFERENCES + "/{categoryCode}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeSpotPreference(@PathVariable String spotCode, @PathVariable String categoryCode, ActorContext actor) {
		this.preferences.removeSpotPreference(removalCode(spotCode, PARKING_CODE_FORMAT),
				removalCode(categoryCode, CATEGORY_CODE_FORMAT), actor);
	}

	private <T> ApiResponse<T> envelope(T data, HttpServletResponse response) {
		// The correlation filter has already put the request ID on the response.
		return new ApiResponse<>(data, new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS)));
	}

	private static String areaCode(String path) {
		return pathCode(path, PARKING_CODE_FORMAT, "PARKING_AREA_NOT_FOUND", "The parking area was not found.");
	}

	private static String spotCode(String path) {
		return pathCode(path, PARKING_CODE_FORMAT, "PARKING_SPOT_NOT_FOUND", "The parking spot was not found.");
	}

	private static String categoryCode(String path) {
		return pathCode(path, CATEGORY_CODE_FORMAT, "AIRCRAFT_CATEGORY_NOT_FOUND",
				"The aircraft category was not found.");
	}

	// A code of another form names no preference.
	private static String removalCode(String path, String format) {
		return pathCode(path, format, "PARKING_PREFERENCE_NOT_FOUND", "The parking preference was not found.");
	}

	// Nothing stored has a code of another form, and the service fails on a blank
	// one.
	private static String pathCode(String path, String format, String error, String message) {
		String code = ParkingAreaController.normalizedCode(path);
		if (!code.matches(format)) {
			throw new ApiException(HttpStatus.NOT_FOUND, error, message);
		}
		return code;
	}

	/** The rank of one category, where a lower number is stronger. */
	record SavePreferenceRequest(
			@NotNull(message = RANK_MESSAGE) @Min(value = 1, message = RANK_MESSAGE) @Max(value = Short.MAX_VALUE, message = RANK_MESSAGE) BigInteger rank) {

		// The exception makes the body unreadable, so a fraction or a string is not
		// turned into a number.
		@JsonCreator
		static SavePreferenceRequest fromJson(@JsonProperty("rank") JsonNode rank) {
			if (rank == null || rank.isNull()) {
				return new SavePreferenceRequest(null);
			}
			if (!rank.isIntegralNumber()) {
				throw new IllegalArgumentException("The rank must be a whole number.");
			}
			return new SavePreferenceRequest(rank.bigIntegerValue());
		}
	}

	record AreaPreferenceResponse(String areaCode, String categoryCode, short rank, Instant createdAt,
			Instant updatedAt) {

		static AreaPreferenceResponse of(ParkingAreaPreference preference) {
			return new AreaPreferenceResponse(preference.parkingAreaCode(), preference.aircraftCategoryCode(),
					preference.preferenceRank(), preference.audit().createdAt(), preference.audit().updatedAt());
		}
	}

	record SpotPreferenceResponse(String spotCode, String categoryCode, short rank, Instant createdAt,
			Instant updatedAt) {

		static SpotPreferenceResponse of(ParkingSpotPreference preference) {
			return new SpotPreferenceResponse(preference.parkingSpotCode(), preference.aircraftCategoryCode(),
					preference.preferenceRank(), preference.audit().createdAt(), preference.audit().updatedAt());
		}
	}
}
