package com.ecillie.fbomanager.identity.internal;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.util.WebUtils;

/**
 * The cookies this module gives a browser. The {@code __Host-} prefix makes the
 * browser refuse them unless they are Secure, host-only and on the root path.
 */
final class BrowserCookies {

	static final String SESSION = "__Host-fbo_session";
	static final String SIGN_IN = "__Host-fbo_sign_in";

	// Until the browser closes.
	private static final Duration BROWSER_SESSION = Duration.ofSeconds(-1);

	private BrowserCookies() {
	}

	static String read(HttpServletRequest request, String name) {
		Cookie cookie = WebUtils.getCookie(request, name);
		return cookie == null ? null : cookie.getValue();
	}

	/** The server enforces the session's expiry, so the cookie states none. */
	static void setSession(HttpServletResponse response, String value) {
		set(response, SESSION, value, BROWSER_SESSION);
	}

	static void setSignIn(HttpServletResponse response, String value, Duration lifetime) {
		set(response, SIGN_IN, value, lifetime);
	}

	static void clear(HttpServletResponse response, String name) {
		set(response, name, "", Duration.ZERO);
	}

	private static void set(HttpServletResponse response, String name, String value, Duration maxAge) {
		response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value).secure(true).httpOnly(true)
				.sameSite("Lax").path("/").maxAge(maxAge).build().toString());
	}
}
