package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.shared.AuthenticationProperties;
import com.ecillie.fbomanager.shared.FboManagerProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistration.ClientSettings;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.util.function.SingletonSupplier;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Requires a session for every request, signs workers out, and signs them in at
 * the OIDC provider with the authorization code flow and PKCE. Spring Security
 * runs the protocol; the session is this module's own, so nothing here uses an
 * HTTP session or keeps a provider token.
 *
 * <p>
 * Its collaborators are not beans: Spring Boot would register the filters for
 * every request, and a client registration bean brings a store for tokens.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication // AuthenticationProperties exists only there.
class SignInConfiguration {

	private static final String LOGIN_PATH = "/auth/login";
	private static final String LOGOUT_PATH = "/auth/logout";
	private static final String HEALTH_PATHS = "/actuator/health/**";
	private static final String REGISTRATION_ID = "fbo";

	private static final Duration PROVIDER_CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration PROVIDER_READ_TIMEOUT = Duration.ofSeconds(10);

	@Bean
	SecurityFilterChain signInFilterChain(HttpSecurity http, AuthenticationProperties authentication,
			FboManagerProperties properties, SignInService signIns, SessionService sessions, Clock clock,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		String callbackPath = authentication.oidc().redirectUri().getPath();
		RequestMatcher login = matcher(HttpMethod.GET, LOGIN_PATH);
		RequestMatcher callback = matcher(HttpMethod.GET, callbackPath);
		RequestMatcher logout = matcher(HttpMethod.POST, LOGOUT_PATH);
		// The chain also serves the management port, the only one that has these paths.
		RequestMatcher health = PathPatternRequestMatcher.withDefaults().matcher(HEALTH_PATHS);
		ClientRegistrationRepository registrations = registrations(authentication.oidc());
		SignInResponses responses = new SignInResponses(signIns, exceptionResolver, callback);
		Filter rejectOnError = responses::rejectOnError;
		SessionAuthenticationFilter sessionAuthentication = new SessionAuthenticationFilter(sessions, exceptionResolver,
				health);
		return http
				// The login and callback paths are answered before these rules apply.
				.authorizeHttpRequests(requests -> requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
						.requestMatchers(health).permitAll().anyRequest().authenticated())
				.exceptionHandling(failures -> failures.authenticationEntryPoint(sessionAuthentication::refuse))
				// CsrfFilter and LogoutFilter of this module take their place.
				.csrf(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
				// ApiSecurityHeadersFilter sets them on every response.
				.headers(AbstractHttpConfigurer::disable)
				.sessionManagement(
						management -> management.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.oauth2Login(oauth -> oauth.clientRegistrationRepository(registrations)
						.authorizedClientRepository(new DiscardedTokens())
						// Turns off the generated login page.
						.loginPage(LOGIN_PATH).loginProcessingUrl(callbackPath)
						.authorizationEndpoint(
								endpoint -> endpoint.authorizationRequestRepository(new PendingSignIns(clock))
										.authorizationRequestResolver(new LoginResolver(login, registrations)))
						.tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(tokenClient()))
						// The ID token names the subject; the user info endpoint is not needed.
						.userInfoEndpoint(endpoint -> endpoint
								.oidcUserService(user -> new DefaultOidcUser(List.of(), user.getIdToken())))
						.successHandler(responses::authenticated).failureHandler(responses::rejected)
						.withObjectPostProcessor(new ObjectPostProcessor<OAuth2AuthorizationRequestRedirectFilter>() {
							@Override
							public <O extends OAuth2AuthorizationRequestRedirectFilter> O postProcess(O filter) {
								filter.setAuthenticationFailureHandler(responses::notStarted);
								return filter;
							}
						}))
				.addFilterBefore(rejectOnError, OAuth2LoginAuthenticationFilter.class)
				// After the sign-in filters, so that a sign-in ignores an earlier session.
				.addFilterBefore(sessionAuthentication, AnonymousAuthenticationFilter.class)
				// After authorization, so that a request without a session gets 401.
				.addFilterAfter(new CsrfFilter(sessions, properties.web().allowedOrigin(), exceptionResolver),
						AuthorizationFilter.class)
				.addFilterAfter(new LogoutFilter(sessions, logout, exceptionResolver), CsrfFilter.class).build();
	}

	private static RequestMatcher matcher(HttpMethod method, String path) {
		return PathPatternRequestMatcher.withDefaults().matcher(method, path);
	}

	// Discovers the provider on the first sign-in and again after a failure, so
	// that startup does not depend on it.
	private static ClientRegistrationRepository registrations(AuthenticationProperties.Oidc oidc) {
		Supplier<ClientRegistration> registration = SingletonSupplier
				.of(() -> ClientRegistrations.fromOidcIssuerLocation(oidc.issuer().toString())
						.registrationId(REGISTRATION_ID).clientId(oidc.clientId()).clientSecret(oidc.clientSecret())
						.redirectUri(oidc.redirectUri().toString()).scope(OidcScopes.OPENID)
						.clientSettings(ClientSettings.builder().requireProofKey(true).build()).build());
		return id -> REGISTRATION_ID.equals(id) ? registration.get() : null;
	}

	// Spring Security's client, with the timeouts it does not set.
	private static RestClientAuthorizationCodeTokenResponseClient tokenClient() {
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().connectTimeout(PROVIDER_CONNECT_TIMEOUT).build());
		requests.setReadTimeout(PROVIDER_READ_TIMEOUT);
		var client = new RestClientAuthorizationCodeTokenResponseClient();
		client.setRestClient(RestClient.builder().requestFactory(requests)
				.configureMessageConverters(converters -> converters.addCustomConverter(new FormHttpMessageConverter())
						.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
				.defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build());
		return client;
	}

	/** Starts a sign-in at the login path, for the only provider there is. */
	private record LoginResolver(RequestMatcher login,
			DefaultOAuth2AuthorizationRequestResolver delegate) implements OAuth2AuthorizationRequestResolver {

		LoginResolver(RequestMatcher login, ClientRegistrationRepository registrations) {
			this(login, new DefaultOAuth2AuthorizationRequestResolver(registrations));
		}

		@Override
		public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
			return this.login.matches(request) ? resolve(request, REGISTRATION_ID) : null;
		}

		@Override
		public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
			return this.delegate.resolve(request, registrationId);
		}
	}

	/** Keeps no provider token: the application calls no provider API. */
	private static final class DiscardedTokens implements OAuth2AuthorizedClientRepository {

		@Override
		public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String registrationId,
				Authentication principal, HttpServletRequest request) {
			return null;
		}

		@Override
		public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal,
				HttpServletRequest request, HttpServletResponse response) {
			// Discarded.
		}

		@Override
		public void removeAuthorizedClient(String registrationId, Authentication principal, HttpServletRequest request,
				HttpServletResponse response) {
			// Nothing is kept.
		}
	}
}
