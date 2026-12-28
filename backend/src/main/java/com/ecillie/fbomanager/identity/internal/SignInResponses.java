package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Answers the browser at each end of a sign-in, and records the failures. The
 * browser is on a full-page navigation, so every answer is a redirect.
 */
final class SignInResponses {

	private static final Logger LOG = LoggerFactory.getLogger(SignInResponses.class);

	// The audit code tells the two refusals apart. The browser is not told.
	private static final String REJECTED = "SIGN_IN_REJECTED";
	private static final String NOT_LINKED = "IDENTITY_NOT_ACCEPTED";
	private static final String UNAVAILABLE = "SIGN_IN_UNAVAILABLE";

	// All that the browser is told about a failure.
	private static final String FAILED_LOCATION = "/sign-in-required?reason=failed";
	private static final String UNAVAILABLE_LOCATION = "/sign-in-required?reason=unavailable";

	private final SignInService signIns;
	private final RequestMatcher callback;

	SignInResponses(SignInService signIns, RequestMatcher callback) {
		this.signIns = signIns;
		this.callback = callback;
	}

	/**
	 * The provider authenticated a subject, whose name is the {@code sub} claim.
	 */
	void authenticated(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
		String subject = authentication.getName();
		String network = NetworkClass.of(request);
		Optional<CreatedSession> session;
		try {
			session = this.signIns.signIn(subject, network);
		} catch (RuntimeException failure) {
			logFailure(failure);
			this.signIns.recordFailure(subject, network, UNAVAILABLE);
			redirect(response, UNAVAILABLE_LOCATION);
			return;
		}
		if (session.isEmpty()) {
			this.signIns.recordFailure(subject, network, NOT_LINKED);
			redirect(response, FAILED_LOCATION);
			return;
		}
		BrowserCookies.setSession(response, session.get().value());
		redirect(response, PendingSignIns.returnTo(request));
	}

	/** The callback was refused before a subject was known. */
	void rejected(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
		if (providerUnreachable(failure)) {
			logFailure(failure);
			reject(request, response, UNAVAILABLE_LOCATION);
			return;
		}
		reject(request, response, FAILED_LOCATION);
	}

	/** The redirect to the provider could not be built. */
	void notStarted(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
		logFailure(failure.getCause());
		redirect(response, UNAVAILABLE_LOCATION);
	}

	/**
	 * Refuses a callback when validating it throws something other than an
	 * authentication failure, as Spring Security does for some malformed tokens.
	 */
	void rejectOnError(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest request = (HttpServletRequest) servletRequest;
		HttpServletResponse response = (HttpServletResponse) servletResponse;
		if (!this.callback.matches(request)) {
			chain.doFilter(request, response);
			return;
		}
		try {
			chain.doFilter(request, response);
		} catch (RuntimeException failure) {
			logFailure(failure);
			reject(request, response, FAILED_LOCATION);
		}
	}

	private void reject(HttpServletRequest request, HttpServletResponse response, String location) {
		this.signIns.recordFailure(null, NetworkClass.of(request), REJECTED);
		redirect(response, location);
	}

	private static void redirect(HttpServletResponse response, String location) {
		// Not sendRedirect, which builds an absolute URL from the Host header.
		response.setStatus(HttpServletResponse.SC_FOUND);
		response.setHeader(HttpHeaders.LOCATION, location);
	}

	// No answer, or a 5xx one: trying again may work.
	private static boolean providerUnreachable(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof ResourceAccessException || cause instanceof HttpServerErrorException) {
				return true;
			}
		}
		return false;
	}

	private static void logFailure(Throwable failure) {
		LOG.atError().addKeyValue("exceptionType", failure.getClass().getSimpleName())
				.log("A sign-in failed unexpectedly");
	}
}
