package com.ecillie.fbomanager.shared;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Base64;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * OIDC sign-in and session-key settings, required only by the web application.
 */
@Validated
@ConfigurationProperties("fbo.auth")
public record AuthenticationProperties(@Valid @NotNull Oidc oidc, @Valid @NotNull Session session) {

	public record Oidc(@NotNull(message = "issuer (FBO_OIDC_ISSUER) is required") URI issuer,
			@NotBlank(message = "client-id (FBO_OIDC_CLIENT_ID) is required") String clientId,
			@NotBlank(message = "client-secret (FBO_OIDC_CLIENT_SECRET) is required") String clientSecret,
			@NotNull(message = "redirect-uri (FBO_OIDC_REDIRECT_URI) is required") URI redirectUri) {

		private static final Pattern LOOPBACK_HOST = Pattern.compile("(?i)localhost|\\[::1]|127(\\.\\d{1,3}){3}");

		@AssertTrue(message = "issuer (FBO_OIDC_ISSUER) must be an https URL, or http on a loopback host, without credentials, query, or fragment")
		public boolean isIssuerUsable() {
			return this.issuer == null || (isSecureUrl(this.issuer) && this.issuer.getRawQuery() == null);
		}

		@AssertTrue(message = "redirect-uri (FBO_OIDC_REDIRECT_URI) must be an https URL, or http on a loopback host, without credentials or fragment")
		public boolean isRedirectUriUsable() {
			return this.redirectUri == null || isSecureUrl(this.redirectUri);
		}

		private static boolean isSecureUrl(URI url) {
			String host = url.getHost();
			if (host == null || url.getRawUserInfo() != null || url.getRawFragment() != null) {
				return false;
			}
			return "https".equalsIgnoreCase(url.getScheme())
					|| ("http".equalsIgnoreCase(url.getScheme()) && LOOPBACK_HOST.matcher(host).matches());
		}

		@Override
		public String toString() {
			return "Oidc[issuer=" + this.issuer + ", clientId=" + this.clientId
					+ ", clientSecret=<redacted>, redirectUri=" + this.redirectUri + "]";
		}
	}

	/** Base64 keys for the session hashes. The previous key is null when unset. */
	public record Session(@NotBlank(message = "current-key (FBO_SESSION_KEY) is required") String currentKey,
			String previousKey) {

		private static final int MINIMUM_KEY_BYTES = 32;

		public Session {
			if (previousKey != null && previousKey.isBlank()) {
				previousKey = null;
			}
		}

		@AssertTrue(message = "current-key (FBO_SESSION_KEY) must be base64 of at least 32 bytes")
		public boolean isCurrentKeyUsable() {
			return this.currentKey == null || this.currentKey.isBlank() || isStrongKey(this.currentKey);
		}

		@AssertTrue(message = "previous-key (FBO_SESSION_PREVIOUS_KEY) must be empty or base64 of at least 32 bytes")
		public boolean isPreviousKeyUsable() {
			return this.previousKey == null || isStrongKey(this.previousKey);
		}

		private static boolean isStrongKey(String key) {
			try {
				return Base64.getDecoder().decode(key).length >= MINIMUM_KEY_BYTES;
			} catch (IllegalArgumentException exception) {
				return false;
			}
		}

		@Override
		public String toString() {
			return "Session[currentKey=<redacted>, previousKey=<redacted>]";
		}
	}
}
