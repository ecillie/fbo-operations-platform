package com.ecillie.fbomanager.audit;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One security or operational event, limited to what the {@code audit_events}
 * table accepts. The event ID, request ID and actor subject are absent on
 * purpose: they are assigned when the event is written, so a caller cannot
 * supply them.
 *
 * <p>
 * Only {@code action}, {@code outcome}, {@code occurredAt} and the three
 * collections are required. {@code beforeValues} and {@code afterValues} hold
 * allowlisted values only, and a null value records that the field was unset.
 *
 * @param actorWorkerId
 *            used only when the actor the event is written for names no worker
 */
public record AuditEvent(AuditAction action, AuditOutcome outcome, Instant occurredAt, Long actorWorkerId,
		String providerIssuer, String providerSubjectHash, String targetType, String targetId,
		String sourceNetworkClass, List<String> changedFields, Map<String, String> beforeValues,
		Map<String, String> afterValues, String reason, String errorCode) {

	private static final Pattern TARGET_TYPE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
	private static final Pattern SOURCE_NETWORK_CLASS = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");
	private static final Pattern ERROR_CODE = Pattern.compile("[A-Z0-9_]{1,64}");

	public AuditEvent {
		Objects.requireNonNull(action, "action");
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(occurredAt, "occurredAt");
		if (actorWorkerId != null && actorWorkerId <= 0) {
			throw new IllegalArgumentException("actorWorkerId must be positive");
		}
		requireText(providerIssuer, 2048, "providerIssuer");
		requireText(providerSubjectHash, 128, "providerSubjectHash");
		requireCode(targetType, TARGET_TYPE, "targetType");
		requireText(targetId, 200, "targetId");
		if (targetId != null && targetType == null) {
			throw new IllegalArgumentException("targetId requires a targetType");
		}
		requireCode(sourceNetworkClass, SOURCE_NETWORK_CLASS, "sourceNetworkClass");
		changedFields = List.copyOf(Objects.requireNonNull(changedFields, "changedFields"));
		changedFields.forEach(field -> requireStorable(field, "changedFields"));
		beforeValues = copyValues(beforeValues, "beforeValues");
		afterValues = copyValues(afterValues, "afterValues");
		requireText(reason, 500, "reason");
		requireCode(errorCode, ERROR_CODE, "errorCode");
	}

	public AuditCategory category() {
		return this.action.category();
	}

	private static void requireText(String value, int maximumLength, String name) {
		if (value == null) {
			return;
		}
		if (value.isBlank() || !value.equals(value.strip())
				|| value.codePointCount(0, value.length()) > maximumLength) {
			throw new IllegalArgumentException(name + " must be a bounded nonblank value without surrounding space");
		}
		requireStorable(value, name);
	}

	private static void requireCode(String value, Pattern format, String name) {
		if (value != null && !format.matcher(value).matches()) {
			throw new IllegalArgumentException(name + " must be a bounded uppercase code");
		}
	}

	// PostgreSQL text and jsonb cannot hold the NUL character.
	private static void requireStorable(String value, String name) {
		if (value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException(name + " must not contain a NUL character");
		}
	}

	private static Map<String, String> copyValues(Map<String, String> values, String name) {
		Map<String, String> copy = new LinkedHashMap<>(Objects.requireNonNull(values, name));
		copy.forEach((field, value) -> {
			requireStorable(Objects.requireNonNull(field, name), name);
			if (value != null) {
				requireStorable(value, name);
			}
		});
		return Collections.unmodifiableMap(copy);
	}
}
