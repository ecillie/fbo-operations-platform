package com.ecillie.fbomanager.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names the action and target recorded when the annotated service method
 * refuses a capability. Every refusal is recorded without it, as
 * {@link AuditAction#CAPABILITY_CHECK}. It goes on the implementing method.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RefusalAuditedAs {

	AuditAction action();

	String targetType();
}
