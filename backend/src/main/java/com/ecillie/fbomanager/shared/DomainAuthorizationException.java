package com.ecillie.fbomanager.shared;

import java.util.Map;

public final class DomainAuthorizationException extends DomainException {

	public DomainAuthorizationException(String code, String safeMessage, Map<String, String> details) {
		super(Category.AUTHORIZATION, code, safeMessage, details, false, null, null);
	}
}
