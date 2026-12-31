package com.ecillie.fbomanager.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Future;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Waits until a running command is blocked by a lock. It counts every lock wait
 * on the database server, so nothing else may wait there meanwhile.
 */
public final class LockWaits {

	private static final Duration LIMIT = Duration.ofSeconds(10);
	private static final Duration PAUSE = Duration.ofMillis(20);

	private LockWaits() {
	}

	/**
	 * Returns once a lock wait shows, and fails if the command ends without one.
	 */
	public static void awaitBlocked(JdbcClient jdbc, Future<?> command) {
		awaitBlocked(jdbc, command, 1);
	}

	/**
	 * Returns once the given number of lock waits shows, the command's own
	 * included, and fails if the command ends before that.
	 */
	public static void awaitBlocked(JdbcClient jdbc, Future<?> command, int waits) {
		Instant deadline = Instant.now().plus(LIMIT);
		// PostgreSQL offers no callback for a lock wait, so ask until it reports one. A
		// transaction keeps its first view of the activity statistics until cleared.
		while (jdbc.sql("""
				SELECT count(*) FROM pg_stat_clear_snapshot(), pg_stat_activity WHERE wait_event_type = 'Lock'
				""").query(Long.class).single() < waits) {
			assertThat(command.isDone()).as("command finished without waiting").isFalse();
			assertThat(Instant.now()).as("command never waited on a lock").isBefore(deadline);
			pause();
		}
	}

	/**
	 * Pauses between two looks at the locks, and fails the wait if interrupted.
	 */
	public static void pause() {
		try {
			Thread.sleep(PAUSE);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new AssertionError("interrupted while waiting for a lock", interrupted);
		}
	}
}
