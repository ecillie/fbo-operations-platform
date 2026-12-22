package com.ecillie.fbomanager.conventionfixture;

import com.ecillie.fbomanager.shared.FixedPrecisionQuantity;
import com.ecillie.fbomanager.shared.GeneratedId;
import java.time.Instant;

record ConventionReferenceResponse(GeneratedId referenceId, String referenceCode, ReferenceStatus status,
		FixedPrecisionQuantity requestedQuantity, QuantityUnit quantityUnit, Instant occurredAt) {
}
