package com.ecillie.fbomanager.web.internal;

final class RequestBodyTooLargeException extends RuntimeException {

	RequestBodyTooLargeException() {
		super("Request body exceeds the configured limit");
	}
}
