package com.ecillie.fbomanager.web;

import com.ecillie.fbomanager.shared.GeneratedId;
import org.springframework.http.HttpStatus;

/** Reads the generated IDs in the path of a route. */
public final class ApiPath {

	private ApiPath() {
	}

	/**
	 * The ID as a number. Nothing has an ID of another form, so one is refused as
	 * not found, with the caller's error code and message.
	 */
	public static long id(String path, String errorCode, String message) {
		try {
			return Long.parseLong(new GeneratedId(path).value());
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.NOT_FOUND, errorCode, message);
		}
	}
}
