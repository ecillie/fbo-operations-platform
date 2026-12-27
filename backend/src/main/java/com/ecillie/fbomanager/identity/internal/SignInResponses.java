package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.internal.SessionService.CreatedSession;
import com.ecillie.fbomanager.web.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Answers the browser at each end of a sign-in, and records the failures. */
final class SignInResponses {

	private static final Logger LOG = LoggerFactory.getLogger(SignInResponses.class);

	// The audit code tells the two refusals apart. The browser is not told.
	private static final String REJECTED = "SIGN_IN_REJECTED";
	private static final String NOT_LINKED = "IDENTITY_NOT_ACCEPTED";
	private static final String UNAVAILABLE = "SIGN_IN_UNAVAILABLE";

	private final SignInService signIns;
	private final HandlerExceptionResolver exceptionResolver;
	private final RequestMatcher callback;

	SignInResponses(SignInService signIns, HandlerExceptionResolver exceptionResolver, RequestMatcher callback) {
		this.signIns = signIns;
		this.exceptionResolver = exceptionResolver;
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
			unavailable(request, response);
			return;
		}
		if (session.isEmpty()) {
			this.signIns.recordFailure(subject, network, NOT_LINKED);
			refuse(request, response);
			return;
		}
		BrowserCookies.setSession(response, session.get().value());
		// Not sendRedirect, which builds an absolute URL from the Host header.
		response.setStatus(HttpServletResponse.SC_FOUND);
		response.setHeader(HttpHeaders.LOCATION, PendingSignIns.returnTo(request));
	}

	/** The callback was refused before a subject was known. */
	void rejected(HttpServletRequest request, HttpServletResponse response, AuthenticationException ignored) {
		reject(request, response);
	}

	/** The redirect to the provider could not be built. */
	void notStarted(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure) {
		logFailure(failure.getCause());
		unavailable(request, response);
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
			reject(request, response);
		}
	}

	private void reject(HttpServletRequest request, HttpServletResponse response) {
		this.signIns.recordFailure(null, NetworkClass.of(request), REJECTED);
		refuse(request, response);
	}

	private void refuse(HttpServletRequest request, HttpServletResponse response) {
		this.exceptionResolver.resolveException(request, response, null,
				new ApiException(HttpStatus.UNAUTHORIZED, "SIGN_IN_FAILED", "Sign-in failed."));
	}

	private void unavailable(HttpServletRequest request, HttpServletResponse response) {
		this.exceptionResolver.resolveException(request, response, null,
				new ApiException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE, "Sign-in is temporarily unavailable.",
						true, Map.of(), null));
	}

	private static void logFailure(Throwable failure) {
		LOG.atError().addKeyValue("exceptionType", failure.getClass().getSimpleName())
				.log("A sign-in failed unexpectedly");
	}
}
