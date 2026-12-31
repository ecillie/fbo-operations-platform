package com.ecillie.fbomanager.audit.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import java.time.Clock;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

class CapabilityRefusalInterceptorTests {

	private final AuditLog auditLog = mock(AuditLog.class);
	private final ActorContext actor = new ActorContext("synthetic", Set.of());

	@Test
	void aRefusalPassingThroughNestedCallsIsRecordedOnce() {
		Consumer<ActorContext> inner = audited(caller -> caller.require(Capability.FUEL_READ));
		Consumer<ActorContext> outer = audited(inner::accept);

		assertThatThrownBy(() -> outer.accept(this.actor)).isInstanceOf(DomainAuthorizationException.class);

		verify(this.auditLog, times(1)).recordDenial(any(), any());
	}

	// The pointcut selects by parameter type, which a generic interface erases, so
	// the interceptor is applied directly.
	@SuppressWarnings("unchecked")
	private Consumer<ActorContext> audited(Consumer<ActorContext> target) {
		var proxy = new ProxyFactory();
		proxy.setInterfaces(Consumer.class);
		proxy.setTarget(target);
		proxy.addAdvice(new CapabilityRefusalInterceptor(() -> this.auditLog, Clock::systemUTC));
		return (Consumer<ActorContext>) proxy.getProxy();
	}
}
