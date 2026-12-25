package com.ecillie.fbomanager.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;

/**
 * Sign-ins that were sent to the provider and have not come back, with their
 * state, nonce and PKCE verifier. They live in this server's memory only, so a
 * restart ends them. A cookie ties each one to the browser that started it; a
 * browser that starts another abandons the first.
 */
final class PendingSignIns implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

	static final Duration LIFETIME = Duration.ofMinutes(10);
	static final int CAPACITY = 10_000;

	private static final int KEY_BYTES = 32;

	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	// By cookie value, oldest first. All live equally long, so the oldest is also
	// the next to expire.
	private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();

	PendingSignIns(Clock clock) {
		this.clock = clock;
	}

	/** When full, gives up the oldest sign-in for the new one. */
	@Override
	public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorizationRequest, HttpServletRequest request,
			HttpServletResponse response) {
		String key = newKey();
		Instant now = this.clock.instant();
		synchronized (this.pending) {
			while (!this.pending.isEmpty() && (this.pending.size() >= CAPACITY
					|| !now.isBefore(this.pending.firstEntry().getValue().expiresAt()))) {
				this.pending.pollFirstEntry();
			}
			this.pending.put(key, new Pending(authorizationRequest, now.plus(LIFETIME)));
		}
		BrowserCookies.setSignIn(response, key, LIFETIME);
	}

	@Override
	public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
		synchronized (this.pending) {
			return find(request);
		}
	}

	/**
	 * Takes the browser's sign-in, so that its state works once. A request with
	 * another state leaves it in place: a forged callback must not end it.
	 */
	@Override
	public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request,
			HttpServletResponse response) {
		OAuth2AuthorizationRequest found;
		synchronized (this.pending) {
			found = find(request);
			if (found == null) {
				return null;
			}
			this.pending.remove(BrowserCookies.read(request, BrowserCookies.SIGN_IN));
		}
		BrowserCookies.clear(response, BrowserCookies.SIGN_IN);
		return found;
	}

	private OAuth2AuthorizationRequest find(HttpServletRequest request) {
		Pending entry = this.pending.get(BrowserCookies.read(request, BrowserCookies.SIGN_IN));
		if (entry == null || !this.clock.instant().isBefore(entry.expiresAt())
				|| !entry.request().getState().equals(request.getParameter(OAuth2ParameterNames.STATE))) {
			return null;
		}
		return entry.request();
	}

	private String newKey() {
		byte[] bytes = new byte[KEY_BYTES];
		this.random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private record Pending(OAuth2AuthorizationRequest request, Instant expiresAt) {
	}
}
