package com.ecillie.fbomanager.audit;

/** How the audited action ended. */
public enum AuditOutcome {
	SUCCESS("success"), FAILURE("failure"), DENIED("denied");

	private final String code;

	AuditOutcome(String code) {
		this.code = code;
	}

	/** The stored outcome. */
	public String code() {
		return this.code;
	}
}
