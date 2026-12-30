package com.ecillie.fbomanager.shared;

/** The rule for a reason that a person may leave out. */
public final class StatedReason {

	private StatedReason() {
	}

	/**
	 * Returns the reason without surrounding whitespace, or null when it is null or
	 * blank, because an audit reason cannot be blank or padded.
	 */
	public static String optional(String reason) {
		return reason == null || reason.isBlank() ? null : reason.strip();
	}
}
