package com.ecillie.fbomanager.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecillie.fbomanager.shared.DomainException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/** Checks the code with which a command of a service request is refused. */
final class ServiceRefusals {

	private ServiceRefusals() {
	}

	static void assertRefused(String code, ThrowingCallable command) {
		assertRefused(DomainException.class, code, command);
	}

	static <T extends DomainException> void assertRefused(Class<T> type, String code, ThrowingCallable command) {
		assertThatThrownBy(command).isInstanceOfSatisfying(type, failure -> assertThat(failure.code()).isEqualTo(code));
	}
}
