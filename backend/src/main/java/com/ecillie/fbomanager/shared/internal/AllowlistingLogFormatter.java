package com.ecillie.fbomanager.shared.internal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.JsonWriterStructuredLogFormatter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * The console log format: one JSON object per event, holding only approved
 * fields.
 *
 * <p>
 * A key-value or logging-context entry is written only when its name is in
 * {@link #ALLOWED_FIELDS} and its value is text, a number or a boolean. Markers
 * and throwables are not written. {@code logging.structured.json.add} supplies
 * the fields that are the same on every line.
 *
 * <p>
 * Named by {@code logging.structured.format.console}, so it is created by the
 * logging system and is not a bean.
 */
final class AllowlistingLogFormatter extends JsonWriterStructuredLogFormatter<ILoggingEvent> {

	/** Add a name here only when its values are safe to keep in logs. */
	static final Set<String> ALLOWED_FIELDS = Set.of("requestId", "event", "httpMethod", "route", "status",
			"durationMs", "outcome", "code", "exceptionType", "airportTimezone", "apiPort", "managementPort",
			"timeoutMs", "dependency", "operation", "deleted");

	AllowlistingLogFormatter(StructuredLoggingJsonMembersCustomizer.Builder<?> customizer) {
		super(AllowlistingLogFormatter::members, customizer.build());
	}

	// The field names are those of Spring Boot's logstash format.
	private static void members(JsonWriter.Members<ILoggingEvent> members) {
		members.add("@timestamp", AllowlistingLogFormatter::timestamp);
		members.add("@version", "1");
		members.add("message", ILoggingEvent::getFormattedMessage);
		members.add("logger_name", ILoggingEvent::getLoggerName);
		members.add("thread_name", ILoggingEvent::getThreadName);
		members.add("level", ILoggingEvent::getLevel);
		members.add("level_value", (event) -> event.getLevel().toInt());
		members.add().usingPairs(AllowlistingLogFormatter::allowedFields);
	}

	private static String timestamp(ILoggingEvent event) {
		return DateTimeFormatter.ISO_OFFSET_DATE_TIME
				.format(OffsetDateTime.ofInstant(event.getInstant(), ZoneId.systemDefault()));
	}

	// The logging context goes in last: its request ID is the authoritative one,
	// and a name may be written only once.
	private static void allowedFields(ILoggingEvent event, BiConsumer<String, Object> fields) {
		Map<String, Object> allowed = new LinkedHashMap<>();
		if (event.getKeyValuePairs() != null) {
			for (KeyValuePair pair : event.getKeyValuePairs()) {
				allow(allowed, pair.key, pair.value);
			}
		}
		event.getMDCPropertyMap().forEach((name, value) -> allow(allowed, name, value));
		allowed.forEach(fields);
	}

	// Anything but a scalar could carry fields of its own past the allowlist.
	private static void allow(Map<String, Object> allowed, String name, Object value) {
		if (ALLOWED_FIELDS.contains(name)
				&& (value instanceof String || value instanceof Number || value instanceof Boolean)) {
			allowed.put(name, value);
		}
	}
}
