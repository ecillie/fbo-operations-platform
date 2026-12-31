package com.ecillie.fbomanager.web;

import com.ecillie.fbomanager.persistence.IdempotentResult;
import org.springframework.http.ResponseEntity;

/** Answers the commands that a client may send again. */
public final class ApiCommands {

	private ApiCommands() {
	}

	/** The status a command first answered with, marked when this is a replay. */
	public static ResponseEntity.BodyBuilder commandStatus(IdempotentResult<?> result) {
		ResponseEntity.BodyBuilder answer = ResponseEntity.status(result.responseStatus());
		if (result.replayed()) {
			answer.header(ApiConstants.IDEMPOTENCY_REPLAYED_HEADER, "true");
		}
		return answer;
	}
}
