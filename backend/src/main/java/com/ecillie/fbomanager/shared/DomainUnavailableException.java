package com.ecillie.fbomanager.shared;

import java.time.Duration;
import java.util.Map;

/**
 * A required dependency, such as the database, is temporarily unavailable; the
 * caller may retry.
 */
public final class DomainUnavailableException extends DomainException {

	public DomainUnavailableException(String code, String safeMessage, Duration retryAfter, Throwable cause) {
		super(Category.UNAVAILABLE, code, safeMessage, Map.of(), true, retryAfter, cause);
	}
}
