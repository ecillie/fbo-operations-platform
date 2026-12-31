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
																									AuditCategory.SECURITY), CUSTOMER_CREATE(
																											AuditCategory.CATALOG), CUSTOMER_UPDATE(
																													AuditCategory.CATALOG), CUSTOMER_DEACTIVATE(
																															AuditCategory.CATALOG), CUSTOMER_ACTIVATE(
																																	AuditCategory.CATALOG), AIRCRAFT_CATEGORY_CREATE(
																																			AuditCategory.CATALOG), AIRCRAFT_CATEGORY_UPDATE(
																																					AuditCategory.CATALOG), OPERATION_TYPE_CREATE(
																																							AuditCategory.CATALOG), OPERATION_TYPE_UPDATE(
																																									AuditCategory.CATALOG), OPERATION_TYPE_DEACTIVATE(
																																											AuditCategory.CATALOG), OPERATION_TYPE_ACTIVATE(
																																													AuditCategory.CATALOG), MANUFACTURER_CREATE(
																																															AuditCategory.CATALOG), AIRCRAFT_MODEL_CREATE(
																																																	AuditCategory.CATALOG), AIRCRAFT_MODEL_UPDATE(
																																																			AuditCategory.CATALOG), AIRCRAFT_MODEL_DEACTIVATE(
																																																					AuditCategory.CATALOG), AIRCRAFT_MODEL_ACTIVATE(
																																																							AuditCategory.CATALOG), AIRCRAFT_CREATE(
																																																									AuditCategory.CATALOG), AIRCRAFT_UPDATE(
																																																											AuditCategory.CATALOG), AIRCRAFT_DEACTIVATE(
																																																													AuditCategory.CATALOG), AIRCRAFT_ACTIVATE(
																																																															AuditCategory.CATALOG), PARKING_AREA_CREATE(
																																																																	AuditCategory.CATALOG), PARKING_AREA_UPDATE(
																																																																			AuditCategory.CATALOG), PARKING_AREA_DEACTIVATE(
																																																																					AuditCategory.CATALOG), PARKING_AREA_ACTIVATE(
																																																																							AuditCategory.CATALOG), PARKING_SPOT_CREATE(
																																																																									AuditCategory.CATALOG), PARKING_SPOT_UPDATE(
																																																																											AuditCategory.CATALOG), PARKING_SPOT_TAKE_OUT_OF_SERVICE(
																																																																													AuditCategory.CATALOG), PARKING_SPOT_RETURN_TO_SERVICE(
																																																																															AuditCategory.CATALOG), PARKING_AREA_PREFERENCE_SAVE(
																																																																																	AuditCategory.CATALOG), PARKING_AREA_PREFERENCE_REMOVE(
																																																																																			AuditCategory.CATALOG), PARKING_SPOT_PREFERENCE_SAVE(
																																																																																					AuditCategory.CATALOG), PARKING_SPOT_PREFERENCE_REMOVE(
																																																																																							AuditCategory.CATALOG), SERVICE_TYPE_CREATE(
																																																																																									AuditCategory.CATALOG), SERVICE_TYPE_UPDATE(
																																																																																											AuditCategory.CATALOG), SERVICE_TYPE_DEACTIVATE(
																																																																																													AuditCategory.CATALOG), SERVICE_TYPE_ACTIVATE(
																																																																																															AuditCategory.CATALOG), VISIT_CREATE(
																																																																																																	AuditCategory.OPERATIONS), VISIT_UPDATE(
																																																																																																			AuditCategory.OPERATIONS), VISIT_MARK_INBOUND(
																																																																																																					AuditCategory.OPERATIONS), VISIT_ARRIVE(
																																																																																																							AuditCategory.OPERATIONS), VISIT_ASSIGN_PARKING(
																																																																																																									AuditCategory.OPERATIONS), VISIT_DEPART(
																																																																																																											AuditCategory.OPERATIONS), VISIT_CANCEL(
																																																																																																													AuditCategory.OPERATIONS), PARKING_OVERRIDE(
																																																																																																															AuditCategory.OPERATIONS), SERVICE_REQUEST_CREATE(
																																																																																																																	AuditCategory.OPERATIONS), SERVICE_REQUEST_UPDATE(
																																																																																																																			AuditCategory.OPERATIONS), SERVICE_REQUEST_START(
																																																																																																																					AuditCategory.OPERATIONS), SERVICE_REQUEST_COMPLETE(
																																																																																																																							AuditCategory.OPERATIONS), SERVICE_REQUEST_CANCEL(
																																																																																																																									AuditCategory.OPERATIONS);

	private final AuditCategory category;

	AuditAction(AuditCategory category) {
		this.category = category;
	}

	public AuditCategory category() {
		return this.category;
	}
}
