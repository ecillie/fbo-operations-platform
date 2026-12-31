package com.ecillie.fbomanager.web.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.parser.OpenAPIV3Parser;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Holds the text patterns of the service schemas in contracts/openapi/v1.yaml
 * to sample texts.
 */
class ServiceTextPatternTests {

	@SuppressWarnings("rawtypes")
	private static final Map<String, Schema> SCHEMAS = new OpenAPIV3Parser()
			.read(Path.of("../contracts/openapi/v1.yaml").toString()).getComponents().getSchemas();

	private static final Pattern SURROGATE_ESCAPE = Pattern.compile("\\\\u([dD][89a-fA-F][0-9a-fA-F]{2})");

	private static final String EMOJI = "\uD83D\uDEEB";
	private static final String HIGH = "\uD83D";
	private static final String LOW = "\uDEEB";
	private static final String NUL = "\0";

	@ParameterizedTest
	@CsvSource({"ServiceTypeCreateRequest, name", "ServiceTypeUpdateRequest, name",
			"ServiceTypeDeactivateRequest, reason", "ServiceRequestCreateRequest, notes",
			"ServiceRequestUpdateRequest, notes", "ServiceRequestCancellationRequest, reason"})
	void refusesUnpairedSurrogatesAndNulButNotAnEmoji(String schema, String property) {
		for (String unusable : List.of(HIGH, LOW, LOW + HIGH, NUL)) {
			for (String text : List.of(unusable, unusable + "b", "a" + unusable, "a" + unusable + "b")) {
				assertAccepted(schema, property, text, false);
			}
		}
		for (String text : List.of(EMOJI, EMOJI + "b", "a" + EMOJI, "a" + EMOJI + "b")) {
			assertAccepted(schema, property, text, true);
		}
	}

	@ParameterizedTest
	@CsvSource({"ServiceTypeCreateRequest, name, false", "ServiceTypeUpdateRequest, name, false",
			"ServiceTypeDeactivateRequest, reason, false", "ServiceRequestCreateRequest, notes, false",
			"ServiceRequestUpdateRequest, notes, false", "ServiceRequestCancellationRequest, reason, true"})
	void onlyTheCancellationReasonMayBeBlank(String schema, String property, boolean accepted) {
		for (String blank : List.of("  ", "\t", "\n")) {
			assertAccepted(schema, property, blank, accepted);
		}
	}

	@ParameterizedTest
	@CsvSource({"ServiceTypeCreateRequest, name, 120", "ServiceTypeUpdateRequest, name, 120",
			"ServiceTypeDeactivateRequest, reason, 500", "ServiceRequestCancellationRequest, reason, 500"})
	void countsAnEmojiAsOneCharacterOfTheLimit(String schema, String property, int limit) {
		assertAccepted(schema, property, textWithAnEmoji(limit), true);
		assertAccepted(schema, property, textWithAnEmoji(limit + 1), false);
	}

	@ParameterizedTest
	@CsvSource({"ServiceRequestCreateRequest, notes", "ServiceRequestUpdateRequest, notes"})
	void theNotesHaveNoLimit(String schema, String property) {
		assertAccepted(schema, property, textWithAnEmoji(501), true);
	}

	private static String textWithAnEmoji(int characters) {
		return "a" + EMOJI + "b".repeat(characters - 2);
	}

	// JavaScript reads a pattern by code point with the u flag and by UTF-16 unit
	// without it, and the answer must be the same. Java only reads by code point,
	// where an emoji passes even without the surrogate pair in the pattern.
	private static void assertAccepted(String schema, String property, String text, boolean accepted) {
		String pattern = ((Schema<?>) SCHEMAS.get(schema).getProperties().get(property)).getPattern();
		List<String> start = text.codePoints().limit(3).mapToObj(Character::getName).toList();

		assertThat(Pattern.compile(pattern).matcher(text).find())
				.as("%s.%s by code point, text starting %s", schema, property, start).isEqualTo(accepted);
		assertThat(Pattern.compile(separateSurrogatesInPattern(pattern)).matcher(separateSurrogates(text)).find())
				.as("%s.%s by UTF-16 unit, text starting %s", schema, property, start).isEqualTo(accepted);
	}

	private static String separateSurrogatesInPattern(String pattern) {
		return SURROGATE_ESCAPE.matcher(pattern)
				.replaceAll(escape -> separateSurrogates(Character.toString(Integer.parseInt(escape.group(1), 16))));
	}

	// Moves each surrogate to a private use character, which Java never joins to a
	// pair.
	private static String separateSurrogates(String text) {
		StringBuilder separated = new StringBuilder();
		for (char unit : text.toCharArray()) {
			separated.append(Character.isSurrogate(unit) ? (char) (unit + 0x800) : unit);
		}
		return separated.toString();
	}
}
