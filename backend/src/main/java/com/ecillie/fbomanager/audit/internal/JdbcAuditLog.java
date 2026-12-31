package com.ecillie.fbomanager.audit.internal;

import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.ActorContext;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class JdbcAuditLog implements AuditLog, AutoCloseable {

	/** The logging context key that the web request filter sets. */
	private static final String REQUEST_ID_KEY = "requestId";

	private static final Duration DENIAL_TIMEOUT = Duration.ofSeconds(3);

	private static final int DENIAL_CONNECTIONS = 2;

	// Outlasts the caller's wait, so that a writer left on a dead connection
	// eventually gives its place in the small pool back.
	private static final Duration DENIAL_SOCKET_TIMEOUT = DENIAL_TIMEOUT.plusSeconds(2);

	private static final Logger LOG = LoggerFactory.getLogger(JdbcAuditLog.class);

	// Not the application's mapper: that one drops nulls, and a null value here
	// records that a field was unset.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	// Denials have their own connections: a refused command still holds one of
	// the application's, so that pool can be full exactly when they are written.
	// Neither the pool nor its transaction manager is a bean, because a second
	// DataSource bean would replace the application's auto-configured one.
	private final HikariDataSource denialPool;
	private final JdbcClient denialJdbc;
	private final PlatformTransactionManager denialTransactions;
	private final DefaultTransactionDefinition denialTransaction = new DefaultTransactionDefinition(
			TransactionDefinition.PROPAGATION_REQUIRES_NEW);

	// A denial is written on its own thread because the wait for a pooled
	// connection cannot be limited per call: the caller stops waiting and
	// interrupts instead.
	private final ExecutorService denialWriters = Executors.newVirtualThreadPerTaskExecutor();

	public JdbcAuditLog(JdbcClient jdbc, PersistenceExceptionMapper failures, DataSourceProperties database) {
		this.jdbc = jdbc;
		this.failures = failures;
		this.denialPool = denialPool(database);
		this.denialJdbc = JdbcClient.create(this.denialPool);
		this.denialTransactions = new JdbcTransactionManager(this.denialPool);
		this.denialTransaction.setTimeout(Math.toIntExact(DENIAL_TIMEOUT.toSeconds()));
	}

	// Connects on the first denial, so startup does not depend on it.
	private static HikariDataSource denialPool(DataSourceProperties database) {
		HikariDataSource pool = database.initializeDataSourceBuilder().type(HikariDataSource.class).build();
		pool.setPoolName("fbo-audit-denials");
		pool.setMaximumPoolSize(DENIAL_CONNECTIONS);
		pool.setMinimumIdle(0);
		pool.setConnectionTimeout(DENIAL_TIMEOUT.toMillis());
		pool.setInitializationFailTimeout(-1);
		pool.addDataSourceProperty("socketTimeout", Long.toString(DENIAL_SOCKET_TIMEOUT.toSeconds()));
		return pool;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(ActorContext actor, AuditEvent event) {
		insert(this.jdbc, actor, event, MDC.get(REQUEST_ID_KEY));
	}

	@Override
	public void recordDenial(ActorContext actor, AuditEvent event) {
		// The logging context does not follow the write to its thread.
		String requestId = MDC.get(REQUEST_ID_KEY);
		Future<?> write = this.denialWriters.submit(() -> insertInNewTransaction(actor, event, requestId));
		try {
			write.get(DENIAL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
		} catch (ExecutionException failure) {
			logUnstoredDenial(failure.getCause());
		} catch (TimeoutException timeout) {
			write.cancel(true);
			logUnstoredDenial(timeout);
		} catch (InterruptedException interrupted) {
			write.cancel(true);
			Thread.currentThread().interrupt();
			logUnstoredDenial(interrupted);
		}
	}

	// Not TransactionTemplate: when the rollback of an abandoned write fails
	// too, it logs the insert's exception, which carries the SQL.
	private void insertInNewTransaction(ActorContext actor, AuditEvent event, String requestId) {
		TransactionStatus transaction = this.denialTransactions.getTransaction(this.denialTransaction);
		try {
			insert(this.denialJdbc, actor, event, requestId);
		} catch (RuntimeException failure) {
			this.denialTransactions.rollback(transaction);
			throw failure;
		}
		this.denialTransactions.commit(transaction);
	}

	@Override
	public void close() {
		this.denialWriters.shutdownNow();
		this.denialPool.close();
	}

	// The exception itself is left out: its message can carry SQL and event values.
	private static void logUnstoredDenial(Throwable cause) {
		LOG.atError().addKeyValue("exceptionType", cause.getClass().getSimpleName())
				.log("A denial audit event was not confirmed as stored");
	}

	private void insert(JdbcClient client, ActorContext actor, AuditEvent event, String requestId) {
		Long actorWorkerId = actor.workerId() != null ? actor.workerId() : event.actorWorkerId();
		this.failures.translate(() -> client.sql("""
				INSERT INTO audit_events (occurred_at, category, action, outcome, request_id, actor_subject,
				    actor_worker_id, provider_issuer, provider_subject_hash, target_type, target_id,
				    source_network_class, changed_fields, before_values, after_values, reason, error_code)
				VALUES (:occurredAt, :category, :action, :outcome, :requestId, :actorSubject,
				    :actorWorkerId, :providerIssuer, :providerSubjectHash, :targetType, :targetId,
				    :sourceNetworkClass, :changedFields, CAST(:beforeValues AS jsonb), CAST(:afterValues AS jsonb),
				    :reason, :errorCode)
				""").param("occurredAt", event.occurredAt().atOffset(ZoneOffset.UTC))
				.param("category", event.category().name()).param("action", event.action().name())
				.param("outcome", event.outcome().code()).param("requestId", requestId)
				.param("actorSubject", actor.subject()).param("actorWorkerId", actorWorkerId)
				.param("providerIssuer", event.providerIssuer())
				.param("providerSubjectHash", event.providerSubjectHash()).param("targetType", event.targetType())
				.param("targetId", event.targetId()).param("sourceNetworkClass", event.sourceNetworkClass())
				.param("changedFields", event.changedFields().toArray(String[]::new))
				.param("beforeValues", json(event.beforeValues())).param("afterValues", json(event.afterValues()))
				.param("reason", event.reason()).param("errorCode", event.errorCode()).update());
	}

	private static String json(Map<String, String> values) {
		return values.isEmpty() ? null : JSON.writeValueAsString(values);
	}
}
