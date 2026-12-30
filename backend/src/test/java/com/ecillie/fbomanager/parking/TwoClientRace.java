package com.ecillie.fbomanager.parking;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs two operations against each other, as two clients would. It sees every
 * lock wait on the database server, so nothing else may wait there meanwhile.
 */
public class TwoClientRace {

	private final PlatformTransactionManager transactions;
	private final JdbcClient jdbc;

	public TwoClientRace(PlatformTransactionManager transactions, JdbcClient jdbc) {
		this.transactions = transactions;
		this.jdbc = jdbc;
	}

	/**
	 * Holds the first operation uncommitted until the second is waiting on it, then
	 * commits the first and returns the second, which may still be running. Its
	 * failure shows only when the caller gets it.
	 */
	public Future<?> race(Runnable first, Runnable second) throws Exception {
		CountDownLatch firstDone = new CountDownLatch(1);
		CountDownLatch commitFirst = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> holder = executor
					.submit(() -> new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
						first.run();
						firstDone.countDown();
						await(commitFirst);
					}));
			await(firstDone);
			Future<?> waiter = executor.submit(second);
			awaitBlockedSession(waiter);
			commitFirst.countDown();
			holder.get(10, TimeUnit.SECONDS);
			return waiter;
		} finally {
			commitFirst.countDown();
			executor.shutdown();
		}
	}

	// PostgreSQL offers no callback for a lock wait, so ask until it reports one.
	private void awaitBlockedSession(Future<?> operation) {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (this.jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'").query(Long.class)
				.single() == 0) {
			assertThat(operation.isDone()).as("second operation finished without waiting").isFalse();
			assertThat(Instant.now()).as("second operation never waited on a lock").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(interrupted);
		}
	}
}
