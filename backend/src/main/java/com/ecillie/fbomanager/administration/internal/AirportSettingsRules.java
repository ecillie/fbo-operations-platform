package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.time.ZoneId;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What airport settings may hold, applied to values that are already trimmed
 * and uppercased. Saving applies them; reading a stored row does not.
 */
final class AirportSettingsRules {

	static final String ICAO_CODE_FORMAT = "[A-Z0-9]{4}";

	static final String IATA_CODE_FORMAT = "[A-Z0-9]{3}";

	static final int MAXIMUM_NAME_LENGTH = 160;

	private static final Pattern ICAO_CODE = Pattern.compile(ICAO_CODE_FORMAT);

	private static final Pattern IATA_CODE = Pattern.compile(IATA_CODE_FORMAT);

	private AirportSettingsRules() {
	}

	static void requireValid(AirportSettings settings) {
		if (!ICAO_CODE.matcher(settings.icaoCode()).matches()) {
			throw invalid("icaoCode", "The ICAO code must be 4 letters or digits.");
		}
		if (!isStorableName(settings.name())) {
			throw invalid("name", "The airport name must be at most 160 characters.");
		}
		if (settings.iataCode() != null && !IATA_CODE.matcher(settings.iataCode()).matches()) {
			throw invalid("iataCode", "The IATA code must be 3 letters or digits.");
		}
		if (!isTimezoneName(settings.timezone().getId())) {
			throw invalid("timezone", "The timezone must be a tz database name such as America/New_York.");
		}
	}

	static boolean isStorableName(String name) {
		// PostgreSQL text cannot hold the NUL character.
		return name.codePointCount(0, name.length()) <= MAXIMUM_NAME_LENGTH && name.indexOf('\0') < 0;
	}

	static boolean isTimezoneName(String timezone) {
		return ZoneId.getAvailableZoneIds().contains(timezone);
	}

	private static DomainValidationException invalid(String field, String message) {
		return new DomainValidationException("AIRPORT_SETTINGS_INVALID", message, Map.of("field", field));
	}

}
