package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.shared.ActorContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Ends the session at the logout path. The provider is not told, so its own
 * session goes on.
 */
final class LogoutFilter extends OncePerRequestFilter {

	private final SessionService sessions;
	private final RequestMatcher logout;
	private final HandlerExceptionResolver exceptionResolver;

	LogoutFilter(SessionService sessions, RequestMatcher logout, HandlerExceptionResolver exceptionResolver) {
		this.sessions = sessions;
		this.logout = logout;
		this.exceptionResolver = exceptionResolver;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !this.logout.matches(request);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		ActorContext actor = (ActorContext) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
		try {
			this.sessions.signOut(SignedInSession.current().sessionId(), actor.workerId(), NetworkClass.of(request));
		} catch (RuntimeException failure) {
			// The cookie stays, because the session does.
			this.exceptionResolver.resolveException(request, response, null, failure);
			return;
		}
		BrowserCookies.clear(response, BrowserCookies.SESSION);
		response.setStatus(HttpServletResponse.SC_NO_CONTENT);
	}
}
