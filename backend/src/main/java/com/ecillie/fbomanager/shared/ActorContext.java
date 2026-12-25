package com.ecillie.fbomanager.shared;

import java.util.Objects;
import java.util.Set;

/**
 * Authenticated identity and capabilities resolved before a workflow begins.
 *
 * @param workerId
 *            the signed-in worker, or null when the actor is not a worker
 */
public record ActorContext(String subject, Set<Capability> capabilities, Long workerId) {

	public ActorContext {
		Objects.requireNonNull(subject, "subject");
		if (subject.isBlank() || subject.length() > 200) {
			throw new IllegalArgumentException("subject must be a bounded nonblank value");
		}
		capabilities = Set.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
		if (workerId != null && workerId <= 0) {
			throw new IllegalArgumentException("workerId must be positive");
		}
	}

	/** An actor that is not a worker. */
	public ActorContext(String subject, Set<Capability> capabilities) {
		this(subject, capabilities, null);
	}

	public void require(Capability capability) {
		if (!this.capabilities.contains(Objects.requireNonNull(capability, "capability"))) {
			throw new DomainAuthorizationException("CAPABILITY_REQUIRED", "The requested operation is not permitted.",
					java.util.Map.of("capability", capability.name()));
		}
	}
}
