package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.identity.internal.SessionService.ActiveSession;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Makes the worker behind the session cookie the {@link ActorContext} of the
 * request. A request without a live session goes on unauthenticated, for the
 * authorization rules to refuse.
 */
final class SessionAuthenticationFilter extends OncePerRequestFilter {

	private static final Logger LOG = LoggerFactory.getLogger(SessionAuthenticationFilter.class);

	private static final String WORKER_ID_MDC_KEY = "workerId";

	private final SessionService sessions;
	private final HandlerExceptionResolver exceptionResolver;
	private final RequestMatcher health;
	// Lets an asynchronous dispatch of the same request see the worker too.
	private final RequestAttributeSecurityContextRepository contexts = new RequestAttributeSecurityContextRepository();

	SessionAuthenticationFilter(SessionService sessions, HandlerExceptionResolver exceptionResolver,
			RequestMatcher health) {
		this.sessions = sessions;
		this.exceptionResolver = exceptionResolver;
		this.health = health;
	}

	// A health probe must not depend on the database, whatever cookie it carries.
	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return this.health.matches(request);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String value = BrowserCookies.read(request, BrowserCookies.SESSION);
		if (value == null) {
			chain.doFilter(request, response);
			return;
		}
		Optional<ActiveSession> session;
		try {
			session = this.sessions.check(value, NetworkClass.of(request));
		} catch (RuntimeException failure) {
			LOG.atError().addKeyValue("exceptionType", failure.getClass().getSimpleName())
					.log("A session could not be checked");
			this.exceptionResolver.resolveException(request, response, null,
					new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AUTHENTICATION_UNAVAILABLE",
							"Authentication is temporarily unavailable.", true, Map.of(), null));
			return;
		}
		if (session.isEmpty()) {
			// The cookie stays: a parallel request may just have replaced it.
			chain.doFilter(request, response);
			return;
		}
		if (session.get().newValue() != null) {
			BrowserCookies.setSession(response, session.get().newValue());
		}
		authenticate(session.get(), value, request, response);
		String workerId = Long.toString(session.get().workerId());
		request.setAttribute(ApiConstants.WORKER_ID_ATTRIBUTE, workerId);
		MDC.put(WORKER_ID_MDC_KEY, workerId);
		try {
			chain.doFilter(request, response);
		} finally {
			MDC.remove(WORKER_ID_MDC_KEY);
		}
	}

	/** Answers a request that needs a session and has none. */
	void refuse(HttpServletRequest request, HttpServletResponse response, AuthenticationException ignored) {
		this.exceptionResolver.resolveException(request, response, null,
				new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication is required."));
	}

	private void authenticate(ActiveSession session, String presentedValue, HttpServletRequest request,
			HttpServletResponse response) {
		ActorContext actor = new ActorContext("worker:" + session.workerId(), capabilities(session.roleName()),
				session.workerId());
		String value = session.newValue() == null ? presentedValue : session.newValue();
		var authentication = new PreAuthenticatedAuthenticationToken(actor, null, List.of());
		authentication.setDetails(
				new SignedInSession(session.sessionId(), session.roleName(), this.sessions.csrfToken(value)));
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(authentication);
		SecurityContextHolder.setContext(context);
		this.contexts.saveContext(context, request, response);
	}

	// Every other role gets its capabilities with issue #85.
	private static Set<Capability> capabilities(String roleName) {
		return AdministratorBootstrapService.ROLE.equals(roleName) ? EnumSet.allOf(Capability.class) : Set.of();
	}
}
