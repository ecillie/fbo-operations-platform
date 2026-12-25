package com.ecillie.fbomanager.conventionfixture;

import com.ecillie.fbomanager.web.ClosedEnum;
import com.ecillie.fbomanager.web.DecimalQuantity;
import com.ecillie.fbomanager.web.GeneratedIdentifier;
import com.ecillie.fbomanager.web.UtcTimestamp;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

record ConventionReferenceRequest(
		@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{2,31}", message = "Must be an upper-snake-case code.") String referenceCode,
		@NotBlank @GeneratedIdentifier String sourceId, @NotBlank @ClosedEnum(ReferenceStatus.class) String status,
		@NotBlank @DecimalQuantity String requestedQuantity,
		@NotBlank @ClosedEnum(QuantityUnit.class) String quantityUnit, @NotBlank @UtcTimestamp String occurredAt) {
}
