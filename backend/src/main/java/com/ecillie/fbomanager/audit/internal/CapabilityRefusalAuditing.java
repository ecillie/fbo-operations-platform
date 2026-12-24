package com.ecillie.fbomanager.audit.internal;

import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.shared.ActorContext;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;

/**
 * Applies {@link CapabilityRefusalInterceptor} to every application method that
 * takes an {@link ActorContext}, so no service has to record its own refusals.
 */
@Configuration(proxyBeanMethods = false)
class CapabilityRefusalAuditing {

	private static final String APPLICATION_PACKAGE = "com.ecillie.fbomanager.";

	// Writing an audit event must not itself be intercepted.
	private static final String AUDIT_PACKAGE = APPLICATION_PACKAGE + "audit.";

	// Its command executor runs inside a service method and would record that
	// method's refusal before the method's own name for it applies.
	private static final String PERSISTENCE_PACKAGE = APPLICATION_PACKAGE + "persistence.";

	// The providers keep the audit log from being created before the bean
	// post-processors that apply to it.
	@Bean
	@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
	static Advisor capabilityRefusalAdvisor(ObjectProvider<AuditLog> auditLog, ObjectProvider<Clock> clock) {
		var pointcut = new StaticMethodMatcherPointcut() {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				String name = targetClass.getName();
				return name.startsWith(APPLICATION_PACKAGE) && !name.startsWith(AUDIT_PACKAGE)
						&& !name.startsWith(PERSISTENCE_PACKAGE)
						&& Arrays.asList(method.getParameterTypes()).contains(ActorContext.class);
			}
		};
		var advisor = new DefaultPointcutAdvisor(pointcut,
				new CapabilityRefusalInterceptor(auditLog::getObject, clock::getObject));
		// Outside the transaction, so the refused command has rolled back.
		advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return advisor;
	}
}
