package com.ecillie.fbomanager.web.internal;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OpenApiContractController {

	private final byte[] contract;

	// Read at startup, so a build that did not package the file fails there.
	OpenApiContractController() throws IOException {
		try (InputStream stream = new ClassPathResource("openapi/v1.yaml").getInputStream()) {
			this.contract = stream.readAllBytes();
		}
	}

	@GetMapping(path = "/api/v1/openapi.yaml", produces = MediaType.APPLICATION_YAML_VALUE)
	byte[] contract() {
		return this.contract;
	}
}
