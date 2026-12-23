package com.ecillie.fbomanager.audit.internal;

import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.persistence.PersistenceExceptionMapper;
import com.ecillie.fbomanager.shared.ActorContext;
import java.time.ZoneOffset;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class JdbcAuditLog implements AuditLog {

	/** The logging context key that the web request filter sets. */
	private static final String REQUEST_ID_KEY = "requestId";

	// Not the application's mapper: that one drops nulls, and a null value here
	// records that a field was unset.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcClient jdbc;
	private final PersistenceExceptionMapper failures;

	public JdbcAuditLog(JdbcClient jdbc, PersistenceExceptionMapper failures) {
		this.jdbc = jdbc;
		this.failures = failures;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(ActorContext actor, AuditEvent event) {
		this.failures.translate(() -> this.jdbc.sql("""
				INSERT INTO audit_events (occurred_at, category, action, outcome, request_id, actor_subject,
				    actor_worker_id, provider_issuer, provider_subject_hash, target_type, target_id,
				    source_network_class, changed_fields, before_values, after_values, reason, error_code)
				VALUES (:occurredAt, :category, :action, :outcome, :requestId, :actorSubject,
				    :actorWorkerId, :providerIssuer, :providerSubjectHash, :targetType, :targetId,
				    :sourceNetworkClass, :changedFields, CAST(:beforeValues AS jsonb), CAST(:afterValues AS jsonb),
				    :reason, :errorCode)
				""").param("occurredAt", event.occurredAt().atOffset(ZoneOffset.UTC))
				.param("category", event.category().name()).param("action", event.action().name())
				.param("outcome", event.outcome().code()).param("requestId", MDC.get(REQUEST_ID_KEY))
				.param("actorSubject", actor.subject()).param("actorWorkerId", event.actorWorkerId())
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
