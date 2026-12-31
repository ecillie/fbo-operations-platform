package com.ecillie.fbomanager.identity.internal;

import org.springframework.security.core.context.SecurityContextHolder;

/**
 * What the current request knows of its session beyond the actor. The CSRF
 * token belongs to the value the browser holds after this response.
 */
record SignedInSession(long sessionId, String roleName, String csrfToken) {

	/** Only for a request that authorization has let through. */
	static SignedInSession current() {
		return (SignedInSession) SecurityContextHolder.getContext().getAuthentication().getDetails();
	}

	@Override
	public String toString() {
		return "SignedInSession[<redacted>]";
	}
}
