package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.shared.NaturalKey;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * The full settings and the reason for saving them, trimmed, with the codes
 * uppercased. A null component was not sent; an empty iataCode was sent as
 * null.
 */
record AirportSettingsRequest(
		@NotNull @Pattern(regexp = AirportSettingsRules.ICAO_CODE_FORMAT, message = "The ICAO code must be 4 letters or digits.") String icaoCode,
		@NotNull @Pattern(regexp = "[^\\x00]{1," + AirportSettingsRules.MAXIMUM_NAME_LENGTH
				+ "}", message = "The airport name must be 1 to 160 characters.") String name,
		@NotNull(message = "The IATA code is required; send null when there is none.") Optional<@Pattern(regexp = AirportSettingsRules.IATA_CODE_FORMAT, message = "The IATA code must be 3 letters or digits.") String> iataCode,
		@NotNull @TimezoneName String timezone,
		@NotNull @Pattern(regexp = "[^\\x00]{1,500}", message = "The reason must be 1 to 500 characters.") String reason) {

	AirportSettingsRequest {
		icaoCode = code(icaoCode);
		name = strip(name);
		iataCode = iataCode == null ? null : iataCode.map(AirportSettingsRequest::code);
		timezone = strip(timezone);
		reason = strip(reason);
	}

	// An Optional component would read a missing iataCode and a null one alike.
	@JsonCreator
	static AirportSettingsRequest fromJson(@JsonProperty("icaoCode") String icaoCode, @JsonProperty("name") String name,
			@JsonProperty("iataCode") JsonNode iataCode, @JsonProperty("timezone") String timezone,
			@JsonProperty("reason") String reason) {
		return new AirportSettingsRequest(icaoCode, name, optionalText(iataCode), timezone, reason);
	}

	private static Optional<String> optionalText(JsonNode value) {
		if (value == null) {
			return null;
		}
		if (value.isNull()) {
			return Optional.empty();
		}
		// Anything but a string keeps its JSON text, for the format to judge.
		return Optional.of(value.isString() ? value.stringValue() : value.toString());
	}

	private static String strip(String value) {
		return value == null ? null : value.strip();
	}

	// Not NaturalKey.code alone: it throws on a blank value, which has to reach
	// validation.
	private static String code(String value) {
		return value == null || value.isBlank() ? strip(value) : NaturalKey.code(value);
	}

	@Constraint(validatedBy = TimezoneNameValidator.class)
	@Target(ElementType.FIELD)
	@Retention(RetentionPolicy.RUNTIME)
	@interface TimezoneName {

		String message() default "The timezone must be a tz database name such as America/New_York.";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};
	}

	static final class TimezoneNameValidator implements ConstraintValidator<TimezoneName, String> {

		@Override
		public boolean isValid(String value, ConstraintValidatorContext context) {
			return value == null || AirportSettingsRules.isTimezoneName(value);
		}
	}
}
