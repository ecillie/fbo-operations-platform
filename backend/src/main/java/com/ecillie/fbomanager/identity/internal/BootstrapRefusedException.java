package com.ecillie.fbomanager.identity.internal;

import org.springframework.boot.ExitCodeGenerator;

/**
 * The bootstrap changed nothing. It carries no cause and its text comes only
 * from this code, so that no input value reaches the console.
 */
public class BootstrapRefusedException extends RuntimeException implements ExitCodeGenerator {

	private final String code;

	BootstrapRefusedException(String code, String reason) {
		super(reason);
		this.code = code;
	}

	String code() {
		return this.code;
	}

	@Override
	public int getExitCode() {
		return 1;
	}
}
