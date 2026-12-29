package com.ecillie.fbomanager.administration.internal;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Locale;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * A new customer, or a replacement of one: every value trimmed, the email
 * address lowercased.
 */
record CustomerRequest(
		@NotNull @Pattern(regexp = CustomerRequest.CHARACTER
				+ "{1,200}", message = "The name must be 1 to 200 characters.") String name,
		@NotNull(message = "The phone number is required; send null when there is none.") Optional<@Pattern(regexp = CustomerRequest.CHARACTER
				+ "{1,32}", message = "The phone number must be 1 to 32 characters; send null when there is none.") String> phone,
		@NotNull(message = "The email address is required; send null when there is none.") Optional<@Pattern(regexp = CustomerRequest.CHARACTER
				+ "{1,320}", message = "The email address must be 1 to 320 characters; send null when there is none.") String> email,
		@NotNull(message = "The notes are required; send null when there are none.") Optional<@Pattern(regexp = CustomerRequest.CHARACTER
				+ "+", message = "The notes must not be blank; send null when there are none.") String> notes) {

	// The database text types hold neither NUL nor an unpaired surrogate.
	static final String CHARACTER = "[^\\x00\\p{Cs}]";

	@JsonCreator
	static CustomerRequest fromJson(@JsonProperty("name") JsonNode name, @JsonProperty("phone") JsonNode phone,
			@JsonProperty("email") JsonNode email, @JsonProperty("notes") JsonNode notes) {
		// Lowercasing can lengthen a value, so the stored form is what gets validated.
		Optional<String> address = nullableText(email);
		return new CustomerRequest(text(name), nullableText(phone),
				address == null ? null : address.map(value -> value.toLowerCase(Locale.ROOT)), nullableText(notes));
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
}
