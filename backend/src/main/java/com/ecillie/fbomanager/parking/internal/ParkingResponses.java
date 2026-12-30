package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.RequestText;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import org.springframework.http.HttpStatus;

/** The answers that the parking controllers build alike. */
final class ParkingResponses {

	private ParkingResponses() {
	}

	static <T> ApiResponse<T> envelope(T data, Clock clock, HttpServletResponse response) {
		return new ApiResponse<>(data, meta(clock, response));
	}

	// The correlation filter has already put the request ID on the response.
	static ApiMeta meta(Clock clock, HttpServletResponse response) {
		return new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				clock.instant().truncatedTo(ChronoUnit.MICROS));
	}

	/**
	 * The normalized code, or a 404 with this error and message: nothing stored has
	 * a code of another form, and the services fail on a blank one.
	 */
	static String pathCode(String path, String format, String error, String message) {
		String code = RequestText.normalizedCode(path);
		if (!code.matches(format)) {
			throw new ApiException(HttpStatus.NOT_FOUND, error, message);
		}
		return code;
	}
}
