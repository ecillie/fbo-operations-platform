package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

class PendingSignInsTests {

	private static final Instant START = Instant.parse("2026-03-01T08:00:00Z");

	private Instant now = START;
	private final Clock clock = ((InstantSource) () -> this.now).withZone(ZoneOffset.UTC);
	private final PendingSignIns pending = new PendingSignIns(this.clock);

	@Test
	void theCookieIsHostOnlyAndHoldsNoneOfTheProtocolValues() {
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.pending.saveAuthorizationRequest(request("state-1"), new MockHttpServletRequest(), response);

		assertThat(response.getHeader("Set-Cookie"))
				.matches("__Host-fbo_sign_in=[A-Za-z0-9_-]{43}; Path=/; Max-Age=600; Expires=[^;]+; "
						+ "Secure; HttpOnly; SameSite=Lax");
	}

	@Test
	void aSignInIsTakenOnceAndItsCookieCleared() {
		Cookie cookie = save("state-1");
		MockHttpServletResponse response = new MockHttpServletResponse();

		assertThat(this.pending.loadAuthorizationRequest(callback("state-1", cookie))).isNotNull();
		assertThat(this.pending.removeAuthorizationRequest(callback("state-1", cookie), response).getState())
				.isEqualTo("state-1");
		assertThat(response.getHeader("Set-Cookie")).startsWith("__Host-fbo_sign_in=; Path=/; Max-Age=0;")
				.contains("Secure", "HttpOnly", "SameSite=Lax");
		assertThat(take("state-1", cookie)).isNull();
	}

	@Test
	void anotherStateIsRefusedAndLeavesTheSignInInPlace() {
		Cookie cookie = save("state-1");

		assertThat(take("state-2", cookie)).isNull();
		assertThat(take(null, cookie)).isNull();
		assertThat(take("state-1", cookie)).isNotNull();
	}

	@Test
	void anotherBrowserIsRefused() {
		Cookie first = save("state-1");
		Cookie second = save("state-2");

		assertThat(take("state-1", second)).isNull();
		assertThat(take("state-1", null)).isNull();
		assertThat(take("state-1", first)).isNotNull();
	}

	@Test
	void aSignInExpiresAfterTenMinutes() {
		Cookie inTime = save("state-1");
		Cookie late = save("state-2");

		this.now = START.plus(Duration.ofMinutes(10)).minusMillis(1);
		assertThat(take("state-1", inTime)).isNotNull();
		this.now = START.plus(Duration.ofMinutes(10));
		assertThat(take("state-2", late)).isNull();
	}

	@Test
	void theOldestIsGivenUpWhenFull() {
		Cookie oldest = save("oldest");
		Cookie next = save("next");
		for (int count = 2; count < PendingSignIns.CAPACITY; count++) {
			save("filler");
		}
		assertThat(this.pending.loadAuthorizationRequest(callback("oldest", oldest))).isNotNull();

		Cookie newest = save("newest");

		assertThat(take("oldest", oldest)).isNull();
		assertThat(take("next", next)).isNotNull();
		assertThat(take("newest", newest)).isNotNull();
	}

	private Cookie save(String state) {
		MockHttpServletResponse response = new MockHttpServletResponse();
		this.pending.saveAuthorizationRequest(request(state), new MockHttpServletRequest(), response);
		return response.getCookie(BrowserCookies.SIGN_IN);
	}

	private OAuth2AuthorizationRequest take(String state, Cookie cookie) {
		return this.pending.removeAuthorizationRequest(callback(state, cookie), new MockHttpServletResponse());
	}

	private static MockHttpServletRequest callback(String state, Cookie cookie) {
		MockHttpServletRequest request = new MockHttpServletRequest();
		if (state != null) {
			request.setParameter("state", state);
		}
		if (cookie != null) {
			request.setCookies(cookie);
		}
		return request;
	}

	private static OAuth2AuthorizationRequest request(String state) {
		return OAuth2AuthorizationRequest.authorizationCode().authorizationUri("https://identity.invalid/authorize")
				.clientId("test-only-client").state(state).build();
	}
}
