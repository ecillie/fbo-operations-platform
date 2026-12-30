package com.ecillie.fbomanager.web;

import com.ecillie.fbomanager.shared.NaturalKey;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * Reads text and codes that a request sent. A JsonNode keeps a value's JSON
 * type, which a String would lose, and tells a missing property from a null
 * one.
 */
public final class RequestText {

	private RequestText() {
	}

	/**
	 * The trimmed text, or null when it was not sent or was sent as JSON null. Any
	 * other JSON type throws, which makes the body unreadable, so the request is
	 * refused as a whole.
	 */
	public static String text(JsonNode value) {
		if (value == null || value.isNull()) {
			return null;
		}
		if (!value.isString()) {
			throw new IllegalArgumentException("The value must be a string.");
		}
		return value.stringValue().strip();
	}

	/** As {@link #text}, but null only when the property was not sent. */
	public static Optional<String> nullableText(JsonNode value) {
		return value == null ? null : Optional.ofNullable(text(value));
	}

	/** As {@link #text}, normalized as a code. */
	public static String code(JsonNode value) {
		String sent = text(value);
		return sent == null ? null : normalizedCode(sent);
	}

	/** As {@link #code}, but null only when the property was not sent. */
	public static Optional<String> nullableCode(JsonNode value) {
		return value == null ? null : Optional.ofNullable(code(value));
	}

	/**
	 * The code trimmed and, when it is ASCII, uppercased. Its form is for the
	 * caller to check.
	 */
	public static String normalizedCode(String value) {
		// Uppercasing turns some other letters into ASCII ones, so a value holding any
		// is left for the format to refuse. So is a blank one, on which NaturalKey
		// throws.
		String stripped = value.strip();
		return stripped.matches("\\p{ASCII}+") ? NaturalKey.code(stripped) : stripped;
	}

	/**
	 * The normalized code, or a 404 with this error and message: nothing stored has
	 * a code of another form, and the services fail on a blank one.
	 */
	public static String pathCode(String path, String format, String error, String message) {
		String code = normalizedCode(path);
		if (!code.matches(format)) {
			throw new ApiException(HttpStatus.NOT_FOUND, error, message);
		}
		return code;
	}
}
