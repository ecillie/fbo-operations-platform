package com.ecillie.fbomanager.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiMeta(String requestId, Instant timestamp, Instant asOf) {

	public ApiMeta(String requestId, Instant timestamp) {
		this(requestId, timestamp, null);
	}

	/** The details of a response that a controller answers with now. */
	public static ApiMeta of(Clock clock, HttpServletResponse response) {
		// The correlation filter has already put the request ID on the response.
		return new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				clock.instant().truncatedTo(ChronoUnit.MICROS));
	}
}
