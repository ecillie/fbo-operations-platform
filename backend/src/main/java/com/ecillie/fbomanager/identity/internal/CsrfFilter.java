package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.web.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses an unsafe request that does not come from the allowed origin with the
 * CSRF token of its own session.
 */
final class CsrfFilter extends OncePerRequestFilter {

	static final String TOKEN_HEADER = "X-CSRF-Token";

	private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

	private final SessionService sessions;
	private final String allowedOrigin;
	private final HandlerExceptionResolver exceptionResolver;

	CsrfFilter(SessionService sessions, URI allowedOrigin, HandlerExceptionResolver exceptionResolver) {
		this.sessions = sessions;
		this.allowedOrigin = allowedOrigin.toString();
		this.exceptionResolver = exceptionResolver;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return SAFE_METHODS.contains(request.getMethod());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (!this.allowedOrigin.equals(request.getHeader(HttpHeaders.ORIGIN))) {
			refuse(request, response, "CSRF_ORIGIN_DENIED", "The request origin is missing or not allowed.");
			return;
		}
		// The value the browser sent, which this request may just have rotated away.
		String value = BrowserCookies.read(request, BrowserCookies.SESSION);
		if (!this.sessions.acceptsCsrfToken(value, request.getHeader(TOKEN_HEADER))) {
			refuse(request, response, "CSRF_TOKEN_INVALID", "The CSRF token is missing or not valid for this session.");
			return;
		}
		chain.doFilter(request, response);
	}

	private void refuse(HttpServletRequest request, HttpServletResponse response, String code, String message) {
		this.exceptionResolver.resolveException(request, response, null,
				new ApiException(HttpStatus.FORBIDDEN, code, message));
	}
}
