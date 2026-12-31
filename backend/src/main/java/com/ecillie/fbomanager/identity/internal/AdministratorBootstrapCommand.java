package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.shared.DomainException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The non-HTTP {@code admin-bootstrap} command. The process exits with status 0
 * when it created the administrator, and otherwise logs why it changed nothing
 * and exits with status 1.
 *
 * <p>
 * The input file is a JSON object holding exactly the text fields
 * {@code issuer}, {@code subject}, {@code firstName}, {@code lastName},
 * {@code email} and {@code phone}. Group and others must have no access to read
 * it.
 */
@Component
@Profile("admin-bootstrap")
@EnableConfigurationProperties(AdministratorBootstrapProperties.class)
class AdministratorBootstrapCommand implements ApplicationRunner {

	private static final Logger LOG = LoggerFactory.getLogger(AdministratorBootstrapCommand.class);

	private static final Set<String> FIELDS = Set.of("issuer", "subject", "firstName", "lastName", "email", "phone");

	private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

	private final AdministratorBootstrapProperties properties;
	private final AdministratorBootstrapService service;

	AdministratorBootstrapCommand(AdministratorBootstrapProperties properties, AdministratorBootstrapService service) {
		this.properties = properties;
		this.service = service;
	}

	@Override
	public void run(ApplicationArguments arguments) {
		try {
			bootstrap();
		} catch (BootstrapRefusedException refusal) {
			LOG.atError().addKeyValue("code", refusal.code()).log(refusal.getMessage());
			throw refusal;
		} catch (RuntimeException failure) {
			// The exception is left out: its message can carry input values.
			String code = failure instanceof DomainException domain ? domain.code() : "BOOTSTRAP_FAILED";
			String reason = "Administrator bootstrap failed and changed nothing";
			LOG.atError().addKeyValue("code", code).addKeyValue("exceptionType", failure.getClass().getSimpleName())
					.log(reason);
			throw new BootstrapRefusedException(code, reason);
		}
		LOG.info("Administrator bootstrap created the first administrator");
	}

	// The scheduler's threads would keep the process running. Spring Boot publishes
	// this state last, so nothing uses the context after it is closed.
	@EventListener
	void exit(AvailabilityChangeEvent<ReadinessState> event) {
		if (event.getState() == ReadinessState.ACCEPTING_TRAFFIC
				&& event.getSource() instanceof ConfigurableApplicationContext context) {
			context.close();
		}
	}

	private void bootstrap() {
		if (!this.properties.enabled()) {
			throw new BootstrapRefusedException("BOOTSTRAP_DISABLED",
					"Administrator bootstrap is not enabled (FBO_ADMIN_BOOTSTRAP_ENABLED)");
		}
		if (this.properties.issuer() == null || this.properties.issuer().isBlank()) {
			throw new BootstrapRefusedException("BOOTSTRAP_ISSUER_NOT_CONFIGURED",
					"The OIDC issuer is not configured (FBO_OIDC_ISSUER)");
		}
		JsonNode input = read();
		if (!this.properties.issuer().equals(text(input, "issuer"))) {
			throw new BootstrapRefusedException("BOOTSTRAP_ISSUER_MISMATCH",
					"The issuer in the input file is not the configured OIDC issuer");
		}
		this.service.bootstrap(text(input, "issuer"), text(input, "subject"), text(input, "firstName"),
				text(input, "lastName"), text(input, "email"), text(input, "phone"));
	}

	private JsonNode read() {
		if (this.properties.file() == null || this.properties.file().isBlank()) {
			throw new BootstrapRefusedException("BOOTSTRAP_FILE_NOT_SET",
					"No input file is named (FBO_ADMIN_BOOTSTRAP_FILE)");
		}
		byte[] content;
		try {
			Path file = Path.of(this.properties.file());
			Set<PosixFilePermission> exposed = new HashSet<>(Files.getPosixFilePermissions(file));
			exposed.retainAll(List.of(PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ));
			if (!exposed.isEmpty()) {
				throw new BootstrapRefusedException("BOOTSTRAP_FILE_EXPOSED",
						"The input file is readable by group or others");
			}
			content = Files.readAllBytes(file);
		} catch (IOException | UnsupportedOperationException failure) {
			throw new BootstrapRefusedException("BOOTSTRAP_FILE_UNREADABLE",
					"The input file or its permissions cannot be read");
		}
		JsonNode input;
		try {
			input = JSON.readTree(content);
		} catch (JacksonException failure) {
			throw invalidFile();
		}
		if (!input.isObject() || !Set.copyOf(input.propertyNames()).equals(FIELDS)
				|| !FIELDS.stream().allMatch(field -> input.get(field).isString() && !text(input, field).isBlank())) {
			throw invalidFile();
		}
		return input;
	}

	private static String text(JsonNode input, String field) {
		return input.get(field).stringValue();
	}

	private static BootstrapRefusedException invalidFile() {
		return new BootstrapRefusedException("BOOTSTRAP_FILE_INVALID",
				"The input file must be a JSON object with exactly the text fields issuer, subject, firstName, lastName, email and phone, none blank");
	}
}
