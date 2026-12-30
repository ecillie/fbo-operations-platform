package com.ecillie.fbomanager.web;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;

public record ApiResponse<T>(T data, ApiMeta meta) {

	/** The data as a controller answers with it now. */
	public static <T> ApiResponse<T> of(T data, Clock clock, HttpServletResponse response) {
		return new ApiResponse<>(data, ApiMeta.of(clock, response));
	}
}
