package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reads the settings of the airport this installation serves. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/airport-settings")
class AirportSettingsController {

	private final AdministrationService administration;
	private final Clock clock;

	AirportSettingsController(AdministrationService administration, Clock clock) {
		this.administration = administration;
		this.clock = clock;
	}

	@GetMapping
	ApiResponse<AirportSettingsResponse> airportSettings(ActorContext actor, HttpServletResponse response) {
		AirportSettings settings = this.administration.airportSettings(actor);
		// The correlation filter has already put the request ID on the response.
		ApiMeta meta = new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		return new ApiResponse<>(new AirportSettingsResponse(settings.icaoCode(), settings.name(), settings.iataCode(),
				settings.timezone().getId(), settings.audit().createdAt(), settings.audit().updatedAt()), meta);
	}

	record AirportSettingsResponse(String icaoCode, String name,
			@JsonInclude(JsonInclude.Include.ALWAYS) String iataCode, String timezone, Instant createdAt,
			Instant updatedAt) {
	}
}
