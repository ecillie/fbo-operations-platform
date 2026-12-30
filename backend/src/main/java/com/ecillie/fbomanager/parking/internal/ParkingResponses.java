package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;

/** The answers that the parking controllers build alike. */
final class ParkingResponses {

	private ParkingResponses() {
	}

	static <T> ApiResponse<T> envelope(T data, Clock clock, HttpServletResponse response) {
		return new ApiResponse<>(data, ApiMeta.of(clock, response));
	}
}
