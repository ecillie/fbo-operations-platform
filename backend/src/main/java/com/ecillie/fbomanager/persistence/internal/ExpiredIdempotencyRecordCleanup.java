package com.ecillie.fbomanager.persistence.internal;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes ordinary idempotency records past their expiry. Records kept as fuel
 * ledger evidence have no expiry and are never deleted.
 */
@Component
public class ExpiredIdempotencyRecordCleanup {

	static final int BATCH_SIZE = 1_000;
	static final int MAX_BATCHES_PER_RUN = 100;

	private static final Logger LOGGER = LoggerFactory.getLogger(ExpiredIdempotencyRecordCleanup.class);

	private final JdbcClient jdbc;
	private final Clock clock;

	ExpiredIdempotencyRecordCleanup(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Scheduled(initialDelayString = "PT10M", fixedDelayString = "PT1H")
	void scheduledRun() {
		try {
			int deleted = deleteExpired();
			if (deleted > 0) {
				LOGGER.atInfo().addKeyValue("event", "idempotency.cleanup.completed").addKeyValue("deleted", deleted)
						.log("Deleted expired idempotency records");
			}
		} catch (RuntimeException failure) {
			LOGGER.atWarn().addKeyValue("event", "idempotency.cleanup.failed")
					.addKeyValue("exceptionType", failure.getClass().getSimpleName())
					.log("Expired idempotency cleanup failed; it will run again");
		}
	}

	/**
	 * Deletes expired records in batches of {@value #BATCH_SIZE}, each in its own
	 * statement, so no run holds locks on many rows at once. Rows another
	 * transaction holds are skipped.
	 *
	 * @return the number of records deleted
	 */
	public int deleteExpired() {
		var now = Instant.now(this.clock).atOffset(ZoneOffset.UTC);
		int total = 0;
		for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
			int deleted = this.jdbc.sql("""
					DELETE FROM idempotency_records record
					USING (
					    SELECT api_version, operation_id, idempotency_key
					    FROM idempotency_records
					    WHERE fuel_transaction_id IS NULL AND expires_at < :now
					    ORDER BY expires_at
					    LIMIT :batchSize
					    FOR UPDATE SKIP LOCKED
					) expired
					WHERE record.api_version = expired.api_version
					  AND record.operation_id = expired.operation_id
					  AND record.idempotency_key = expired.idempotency_key
					""").param("now", now).param("batchSize", BATCH_SIZE).update();
			total += deleted;
			if (deleted < BATCH_SIZE) {
				break;
			}
		}
		return total;
	}
}
