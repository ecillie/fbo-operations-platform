package com.ecillie.fbomanager.conventionfixture;

import java.math.BigDecimal;
import java.time.Instant;

public record ConventionReferenceResult(long referenceId, String referenceCode, ReferenceStatus status,
		BigDecimal requestedQuantity, QuantityUnit quantityUnit, Instant occurredAt) {
}
