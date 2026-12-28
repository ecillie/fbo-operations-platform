package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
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

	@ParameterizedTest
	@ValueSource(strings = {"/", "/customers", "/customers/42?tab=open&next=https://example.test#notes",
			"/a%20b/%2F%2Fexample.test"})
	void aLocalRouteComesBackWithItsSignIn(String route) {
		assertThat(returnedTo(route)).isEqualTo(route);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"customers", "https://example.test/", "javascript:alert(1)", "//example.test",
			"///example.test", "/\\example.test", "\\\\example.test", "/customers\\42", " /customers", "/a b",
			"/\t/example.test", "/customers\r\nSet-Cookie: a=b", "/customers\u0000", "/customers\u007f",
			"/customers\u0085", "/caf\u00e9"})
	void anyOtherRouteBecomesTheHomePage(String route) {
		assertThat(returnedTo(route)).isEqualTo("/");
	}

	@Test
	void aRouteMayBe512CharactersLong() {
		String longest = "/" + "a".repeat(511);

		assertThat(returnedTo(longest)).isEqualTo(longest);
		assertThat(returnedTo(longest + "a")).isEqualTo("/");
	}

	private String returnedTo(String route) {
		MockHttpServletRequest login = new MockHttpServletRequest();
		if (route != null) {
			login.setParameter("returnTo", route);
		}
		MockHttpServletRequest callback = callback("state-1", save("state-1", login));
		this.pending.removeAuthorizationRequest(callback, new MockHttpServletResponse());
		return PendingSignIns.returnTo(callback);
	}

	private Cookie save(String state) {
		return save(state, new MockHttpServletRequest());
	}

	private Cookie save(String state, MockHttpServletRequest login) {
		MockHttpServletResponse response = new MockHttpServletResponse();
		this.pending.saveAuthorizationRequest(request(state), login, response);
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
