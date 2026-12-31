package com.ecillie.fbomanager.persistence.internal;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Runs persistence housekeeping, such as
 * {@link ExpiredIdempotencyRecordCleanup}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class PersistenceSchedulingConfiguration {
}
