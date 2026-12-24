package com.ecillie.fbomanager.shared.internal;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.JsonWriterStructuredLogFormatter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * The console log format: one JSON object per event, holding only approved
 * fields.
 *
 * <p>
 * A platform event, from a logger in a module package under
 * {@code com.ecillie.fbomanager}, keeps its message as written in the code,
 * with the placeholders unfilled. A key-value or logging-context entry is
 * written only when its name is in {@link #ALLOWED_FIELDS} and its value is
 * text, a number or a boolean.
 *
 * <p>
 * The text of any other event is not ours to vouch for, so it has no message
 * and no key-values, only the request ID, the signed-in worker's ID and, for a
 * throwable, class names, stack frames and the SQLSTATE of a database failure.
 *
 * <p>
 * Markers, message arguments and exception messages are never written.
 * {@code logging.structured.json.add} supplies the fields that are the same on
 * every line.
 *
 * <p>
 * Named by {@code logging.structured.format.console}, so it is created by the
 * logging system and is not a bean.
 */
final class AllowlistingLogFormatter extends JsonWriterStructuredLogFormatter<ILoggingEvent> {

	/** Add a name here only when its values are safe to keep in logs. */
	static final Set<String> ALLOWED_FIELDS = Set.of("requestId", "event", "httpMethod", "route", "status",
			"durationMs", "outcome", "code", "exceptionType", "airportTimezone", "apiPort", "managementPort",
			"timeoutMs", "dependency", "operation", "deleted", "migration", "sqlState", "workerId");

	private static final String ROOT_PACKAGE = "com.ecillie.fbomanager.";

	private static final String REQUEST_ID = "requestId";
	private static final String WORKER_ID = "workerId";

	private static final Pattern SQL_STATE = Pattern.compile("[0-9A-Z]{5}");

	AllowlistingLogFormatter(StructuredLoggingJsonMembersCustomizer.Builder<?> customizer) {
		super(AllowlistingLogFormatter::members, customizer.build());
	}

	// The field names are those of Spring Boot's logstash format.
	private static void members(JsonWriter.Members<ILoggingEvent> members) {
		members.add("@timestamp", AllowlistingLogFormatter::timestamp);
		members.add("@version", "1");
		members.add("message", AllowlistingLogFormatter::message).whenNotNull();
		members.add("logger_name", ILoggingEvent::getLoggerName);
		members.add("thread_name", ILoggingEvent::getThreadName);
		members.add("level", ILoggingEvent::getLevel);
		members.add("level_value", (event) -> event.getLevel().toInt());
		members.add("stack_trace", AllowlistingLogFormatter::stackTrace).whenNotNull();
		members.add().usingPairs(AllowlistingLogFormatter::allowedFields);
	}

	// Spring Boot writes its startup lines, with values in the text, to the logger
	// of the application class, which is in the root package itself.
	private static boolean isPlatform(ILoggingEvent event) {
		String logger = event.getLoggerName();
		return logger.startsWith(ROOT_PACKAGE) && logger.indexOf('.', ROOT_PACKAGE.length()) >= 0;
	}

	// The unformatted message, so that no argument reaches the output.
	private static String message(ILoggingEvent event) {
		return isPlatform(event) ? event.getMessage() : null;
	}

	private static String stackTrace(ILoggingEvent event) {
		if (isPlatform(event) || event.getThrowableProxy() == null) {
			return null;
		}
		StringBuilder trace = new StringBuilder();
		append(trace, "", "", event.getThrowableProxy());
		return trace.toString();
	}

	// Logback's own rendering would include the messages. It already cuts a cycle
	// of causes short, leaving that entry without frames.
	private static void append(StringBuilder trace, String indent, String caption, IThrowableProxy thrown) {
		trace.append(indent).append(caption).append(thrown.getClassName()).append('\n');
		StackTraceElementProxy[] frames = thrown.getStackTraceElementProxyArray();
		int common = thrown.getCommonFrames();
		for (int index = 0; index < frames.length - common; index++) {
			trace.append(indent).append('\t').append(frames[index]).append('\n');
		}
		if (common > 0) {
			trace.append(indent).append("\t... ").append(common).append(" common frames omitted\n");
		}
		for (IThrowableProxy suppressed : thrown.getSuppressed()) {
			append(trace, indent + '\t', "Suppressed: ", suppressed);
		}
		if (thrown.getCause() != null) {
			append(trace, indent, "Caused by: ", thrown.getCause());
		}
	}

	private static String timestamp(ILoggingEvent event) {
		return DateTimeFormatter.ISO_OFFSET_DATE_TIME
				.format(OffsetDateTime.ofInstant(event.getInstant(), ZoneId.systemDefault()));
	}

	// The logging context goes in last: its request ID is the authoritative one,
	// and a name may be written only once.
	private static void allowedFields(ILoggingEvent event, BiConsumer<String, Object> fields) {
		Map<String, Object> allowed = new LinkedHashMap<>();
		if (!isPlatform(event)) {
			allow(allowed, REQUEST_ID, event.getMDCPropertyMap().get(REQUEST_ID));
			allow(allowed, WORKER_ID, event.getMDCPropertyMap().get(WORKER_ID));
			allow(allowed, "sqlState", sqlState(event.getThrowableProxy()));
			allowed.forEach(fields);
			return;
		}
		if (event.getKeyValuePairs() != null) {
			for (KeyValuePair pair : event.getKeyValuePairs()) {
				allow(allowed, pair.key, pair.value);
			}
		}
		event.getMDCPropertyMap().forEach((name, value) -> allow(allowed, name, value));
		allowed.forEach(fields);
	}

	// The state is checked for shape because a driver or library sets it, and it
	// could hold any text.
	private static String sqlState(IThrowableProxy thrown) {
		if (!(thrown instanceof ThrowableProxy proxy)) {
			return null;
		}
		Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Throwable cause = proxy.getThrowable(); cause != null && seen.add(cause); cause = cause.getCause()) {
			if (cause instanceof SQLException failure && failure.getSQLState() != null
					&& SQL_STATE.matcher(failure.getSQLState()).matches()) {
				return failure.getSQLState();
			}
		}
		return null;
	}

	// Anything but a scalar could carry fields of its own past the allowlist.
	private static void allow(Map<String, Object> allowed, String name, Object value) {
		if (ALLOWED_FIELDS.contains(name)
				&& (value instanceof String || value instanceof Number || value instanceof Boolean)) {
			allowed.put(name, value);
		}
	}
}
