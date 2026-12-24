package com.ecillie.fbomanager.audit;

/**
 * What was attempted. The constant name is the stored action; the
 * {@link AuditOutcome} says how it ended.
 */
public enum AuditAction {
	SIGN_IN(AuditCategory.AUTHENTICATION), SIGN_OUT(AuditCategory.AUTHENTICATION), SESSION_CREATE(
			AuditCategory.SESSION), SESSION_ROTATE(AuditCategory.SESSION), SESSION_REVOKE(
					AuditCategory.SESSION), CONFIGURATION_CHANGE(AuditCategory.CONFIGURATION), MIGRATION_APPLY(
							AuditCategory.MIGRATION), IDENTITY_LINK(AuditCategory.SECURITY), IDENTITY_DISABLE(
									AuditCategory.SECURITY), ADMINISTRATOR_BOOTSTRAP(
											AuditCategory.SECURITY), WORKER_CREATE(
													AuditCategory.SECURITY), WORKER_ROLE_CHANGE(
															AuditCategory.SECURITY), WORKER_ACTIVATE(
																	AuditCategory.SECURITY), WORKER_DEACTIVATE(
																			AuditCategory.SECURITY), ROLE_CREATE(
																					AuditCategory.SECURITY), ROLE_CHANGE(
																							AuditCategory.SECURITY), CAPABILITY_CHECK(
																									AuditCategory.SECURITY);

	private final AuditCategory category;

	AuditAction(AuditCategory category) {
		this.category = category;
	}

	public AuditCategory category() {
		return this.category;
	}
}
