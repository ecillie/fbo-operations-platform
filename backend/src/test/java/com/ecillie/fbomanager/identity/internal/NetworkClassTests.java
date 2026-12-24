package com.ecillie.fbomanager.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

class NetworkClassTests {

	@ParameterizedTest
	@CsvSource({"127.0.0.1, LOOPBACK", "127.8.9.10, LOOPBACK", "::1, LOOPBACK", "0:0:0:0:0:0:0:1, LOOPBACK",
			"::ffff:127.0.0.1, LOOPBACK", "10.1.2.3, PRIVATE", "172.16.0.1, PRIVATE", "172.31.255.255, PRIVATE",
			"192.168.1.1, PRIVATE", "169.254.1.1, PRIVATE", "fd00::1, PRIVATE", "fe80::1%en0, PRIVATE",
			"172.32.0.1, PUBLIC", "203.0.113.7, PUBLIC", "2001:db8::1, PUBLIC"})
	void classifiesAnAddress(String address, NetworkClass expected) {
		assertThat(NetworkClass.of(address)).isEqualTo(expected);
	}

	@Test
	void usesTheDirectPeerAndIgnoresForwardingHeaders() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setRemoteAddr("203.0.113.7");
		request.addHeader("X-Forwarded-For", "127.0.0.1");
		request.addHeader("Forwarded", "for=127.0.0.1");

		assertThat(NetworkClass.of(request)).isEqualTo("PUBLIC");
	}

	@Test
	void aClosedConnectionHasNoClass() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setRemoteAddr(null);

		assertThat(NetworkClass.of(request)).isNull();
	}
}
