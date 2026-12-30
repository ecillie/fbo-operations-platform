package com.ecillie.fbomanager.administration.internal;

import static com.ecillie.fbomanager.web.RequestText.normalizedCode;
import static com.ecillie.fbomanager.web.RequestText.nullableText;
import static com.ecillie.fbomanager.web.RequestText.text;

import com.ecillie.fbomanager.web.RequestText;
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
		icaoCode = icaoCode == null ? null : normalizedCode(icaoCode);
		name = strip(name);
		iataCode = iataCode == null ? null : iataCode.map(RequestText::normalizedCode);
		timezone = strip(timezone);
		reason = strip(reason);
	}

	// JsonNode keeps a value's JSON type, which a String parameter would lose, and
	// tells a missing iataCode from a null one.
	@JsonCreator
	static AirportSettingsRequest fromJson(@JsonProperty("icaoCode") JsonNode icaoCode,
			@JsonProperty("name") JsonNode name, @JsonProperty("iataCode") JsonNode iataCode,
			@JsonProperty("timezone") JsonNode timezone, @JsonProperty("reason") JsonNode reason) {
		return new AirportSettingsRequest(text(icaoCode), text(name), nullableText(iataCode), text(timezone),
				text(reason));
	}

	private static String strip(String value) {
		return value == null ? null : value.strip();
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
