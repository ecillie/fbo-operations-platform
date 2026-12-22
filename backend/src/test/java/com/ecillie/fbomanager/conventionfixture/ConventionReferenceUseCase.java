package com.ecillie.fbomanager.conventionfixture;

/**
 * Application boundary used by the HTTP convention-reference fixture.
 */
public interface ConventionReferenceUseCase {

	ConventionReferenceResult handle(ConventionReferenceCommand command);
}
