package com.ecillie.fbomanager.shared.internal;

import com.ecillie.fbomanager.shared.AuthenticationProperties;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

// The migration run has no web server and must start without these settings.
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
@EnableConfigurationProperties(AuthenticationProperties.class)
class AuthenticationConfiguration {
}
