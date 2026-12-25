package com.ecillie.fbomanager.persistence;

import java.util.function.Supplier;

/**
 * Maps vendor/framework failures into the safe application persistence
 * vocabulary.
 */
public interface PersistenceExceptionMapper {

	PersistenceFailure map(RuntimeException failure);

	/**
	 * Runs a database operation and rethrows any failure in the safe vocabulary.
	 */
	default <T> T translate(Supplier<T> operation) {
		try {
			return operation.get();
		} catch (RuntimeException failure) {
			throw map(failure);
		}
	}
}
