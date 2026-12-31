package com.ecillie.fbomanager.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;

/** Where a request came from, as audit events record it. */
enum NetworkClass {

	LOOPBACK, PRIVATE, PUBLIC;

	/**
	 * The class of the direct peer, or null when its connection is already gone.
	 * Forwarding headers are ignored.
	 */
	static String of(HttpServletRequest request) {
		String address = request.getRemoteAddr();
		return address == null ? null : of(address).name();
	}

	static NetworkClass of(String address) {
		// The zone of a scoped IPv6 address names a local interface.
		InetAddress peer = InetAddress.ofLiteral(address.split("%", 2)[0]);
		if (peer.isLoopbackAddress()) {
			return LOOPBACK;
		}
		return peer.isSiteLocalAddress() || peer.isLinkLocalAddress() || isUniqueLocal(peer) ? PRIVATE : PUBLIC;
	}

	// fc00::/7, which InetAddress has no method for.
	private static boolean isUniqueLocal(InetAddress peer) {
		return peer instanceof Inet6Address && (peer.getAddress()[0] & 0xfe) == 0xfc;
	}
}
