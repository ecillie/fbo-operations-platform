package com.ecillie.fbomanager.identity.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the bootstrap command. They are checked when it runs, so that
 * each refusal is logged with its reason.
 *
 * @param file
 *            path of the protected input file
 * @param issuer
 *            the configured OIDC issuer
 */
@ConfigurationProperties("fbo.admin-bootstrap")
public record AdministratorBootstrapProperties(boolean enabled, String file, String issuer) {
}
