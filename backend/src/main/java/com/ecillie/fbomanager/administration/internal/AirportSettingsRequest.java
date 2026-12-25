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
 * The full settings and the reason for saving them, trimmed, with ASCII codes
 * uppercased. A component is null when it was not sent or was sent as JSON
 * null, except iataCode: it is null only when not sent, and an empty Optional
 * when sent as JSON null.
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

	// JsonNode keeps a value's JSON type, which a String parameter would lose, and
	// tells a missing iataCode from a null one.
	@JsonCreator
	static AirportSettingsRequest fromJson(@JsonProperty("icaoCode") JsonNode icaoCode,
			@JsonProperty("name") JsonNode name, @JsonProperty("iataCode") JsonNode iataCode,
			@JsonProperty("timezone") JsonNode timezone, @JsonProperty("reason") JsonNode reason) {
		return new AirportSettingsRequest(text(icaoCode), text(name),
				iataCode == null ? null : Optional.ofNullable(text(iataCode)), text(timezone), text(reason));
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
		return value.stringValue();
	}

	private static String strip(String value) {
		return value == null ? null : value.strip();
	}

	// Uppercasing turns some other letters into ASCII ones, so a value holding any
	// is left for the format to refuse. So is a blank one, on which NaturalKey
	// throws.
	private static String code(String value) {
		if (value == null) {
			return null;
		}
		String stripped = value.strip();
		return stripped.matches("\\p{ASCII}+") ? NaturalKey.code(stripped) : stripped;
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
