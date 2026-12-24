package com.ecillie.fbomanager.audit.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;

/**
 * Records each capability refusal that leaves a method taking an
 * {@link ActorContext}, once however many such methods it passes through. The
 * refusal itself propagates unchanged.
 */
class CapabilityRefusalInterceptor implements MethodInterceptor {

	private final Supplier<AuditLog> auditLog;
	private final Supplier<Clock> clock;

	CapabilityRefusalInterceptor(Supplier<AuditLog> auditLog, Supplier<Clock> clock) {
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		try {
			return invocation.proceed();
		} catch (DomainAuthorizationException refusal) {
			if ("CAPABILITY_REQUIRED".equals(refusal.code())
					&& Arrays.stream(refusal.getSuppressed()).noneMatch(Recorded.class::isInstance)) {
				record(invocation, refusal);
				refusal.addSuppressed(new Recorded());
			}
			throw refusal;
		}
	}

	private void record(MethodInvocation invocation, DomainAuthorizationException refusal) {
		ActorContext actor = Arrays.stream(invocation.getArguments()).filter(ActorContext.class::isInstance)
				.map(ActorContext.class::cast).findFirst().orElse(null);
		if (actor == null) {
			return;
		}
		RefusalAuditedAs named = AopUtils
				.getMostSpecificMethod(invocation.getMethod(), AopUtils.getTargetClass(invocation.getThis()))
				.getAnnotation(RefusalAuditedAs.class);
		this.auditLog.get().recordDenial(actor,
				new AuditEvent(named == null ? AuditAction.CAPABILITY_CHECK : named.action(), AuditOutcome.DENIED,
						this.clock.get().instant(), null, null, null, named == null ? null : named.targetType(), null,
						null, List.of(), Map.of(), Map.of(),
						"Missing capability " + refusal.details().get("capability"), refusal.code()));
	}

	/** Marks a refusal that an inner method has already recorded. */
	private static final class Recorded extends RuntimeException {

		Recorded() {
			super("The refusal is in the audit log", null, false, false);
		}
	}
}
