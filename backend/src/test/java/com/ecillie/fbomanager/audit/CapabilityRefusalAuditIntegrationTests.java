package com.ecillie.fbomanager.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ecillie.fbomanager.identity.internal.SignInFixture;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.workforce.WorkforceService;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
class CapabilityRefusalAuditIntegrationTests {

	private static final String APPLICATION_PACKAGE = "com.ecillie.fbomanager.";

	@Container
	static final PostgreSQLContainer POSTGRES = SignInFixture.postgres();

	@Autowired
	private ApplicationContext context;

	@Autowired
	private WorkforceService workforce;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private PlatformTransactionManager transactions;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		SignInFixture.register(registry, POSTGRES);
	}

	@Test
	void everyServiceMethodRecordsItsRefusalExactlyOnce() throws Exception {
		Set<String> modules = new LinkedHashSet<>();
		for (String name : this.context.getBeanDefinitionNames()) {
			Class<?> type = this.context.getType(name);
			if (type == null || !type.getName().startsWith(APPLICATION_PACKAGE)
					|| type.getName().startsWith(APPLICATION_PACKAGE + "audit.")) {
				continue;
			}
			Object bean = this.context.getBean(name);
			for (Class<?> service : AopUtils.getTargetClass(bean).getInterfaces()) {
				// Persistence is infrastructure and checks no capability.
				if (!service.getName().startsWith(APPLICATION_PACKAGE)
						|| service.getName().startsWith(APPLICATION_PACKAGE + "persistence.")) {
					continue;
				}
				for (Method method : service.getMethods()) {
					if (Arrays.asList(method.getParameterTypes()).contains(ActorContext.class)) {
						assertRecordedOnce(bean, method);
						modules.add(service.getPackageName());
					}
				}
			}
		}

		assertThat(modules).hasSizeGreaterThanOrEqualTo(11);
	}

	@Test
	void aRefusalInsideATransactionStaysRecordedAfterTheRollback() {
		ActorContext actor = powerless("rolled-back-" + UUID.randomUUID());

		assertThatThrownBy(() -> new TransactionTemplate(this.transactions)
				.executeWithoutResult(status -> this.workforce.worker(1, actor)))
				.isInstanceOf(DomainAuthorizationException.class);

		assertThat(events(actor.subject())).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("category", "SECURITY")
						.containsEntry("action", "CAPABILITY_CHECK").containsEntry("outcome", "denied")
						.containsEntry("reason", "Missing capability WORKFORCE_READ")
						.containsEntry("error_code", "CAPABILITY_REQUIRED"));
	}

	@Test
	void aRefusalThatCannotBeRecordedReachesTheCallerUnchanged() {
		// ActorContext accepts surrounding space; the audit_events table does not.
		ActorContext padded = powerless(" padded-" + UUID.randomUUID() + " ");

		assertThatThrownBy(() -> this.workforce.worker(1, padded)).isInstanceOfSatisfying(
				DomainAuthorizationException.class,
				refusal -> assertThat(refusal.code()).isEqualTo("CAPABILITY_REQUIRED"));

		assertThat(events(padded.subject())).isEmpty();
	}

	private void assertRecordedOnce(Object bean, Method method) {
		ActorContext actor = powerless("sweep-" + UUID.randomUUID());
		List<Object> arguments = new ArrayList<>();
		for (Class<?> type : method.getParameterTypes()) {
			if (type == ActorContext.class) {
				arguments.add(actor);
			} else {
				arguments.add(type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null);
			}
		}

		// Some methods only run inside the transaction of their caller.
		Throwable thrown = new TransactionTemplate(this.transactions).execute(status -> {
			status.setRollbackOnly();
			return catchThrowable(() -> method.invoke(bean, arguments.toArray()));
		});

		assertThat(thrown).as(method.toString()).isInstanceOf(InvocationTargetException.class).cause()
				.isInstanceOf(DomainAuthorizationException.class);
		assertThat(events(actor.subject())).as(method.toString()).singleElement()
				.satisfies(event -> assertThat(event).containsEntry("outcome", "denied")
						.containsEntry("error_code", "CAPABILITY_REQUIRED").extractingByKey("reason").asString()
						.startsWith("Missing capability "));
	}

	private static ActorContext powerless(String subject) {
		return new ActorContext(subject, Set.of());
	}

	private List<Map<String, Object>> events(String subject) {
		return this.jdbc.sql("""
				SELECT category, action, outcome, reason, error_code FROM audit_events
				WHERE actor_subject = :subject
				""").param("subject", subject).query().listOfRows();
	}
}
