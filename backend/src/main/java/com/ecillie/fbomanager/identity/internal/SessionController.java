package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.AirportTime;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells the browser who is signed in, and the token its unsafe requests need.
 */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/session")
class SessionController {

	// The v1 contract closes its capability list, so these stay server-side.
	private static final Set<Capability> UNPUBLISHED = EnumSet.of(Capability.SECURITY_WRITE, Capability.FUEL_ADJUST,
			Capability.TASKS_EXECUTE, Capability.DISPATCH_OVERRIDE);

	private final Clock clock;
	private final AirportTime airportTime;

	SessionController(Clock clock, AirportTime airportTime) {
		this.clock = clock;
		this.airportTime = airportTime;
	}

	@GetMapping
	ApiResponse<SessionResponse> session(ActorContext actor, HttpServletResponse response) {
		SignedInSession session = SignedInSession.current();
		return ApiResponse.of(
				new SessionResponse(Long.toString(actor.workerId()), session.roleName(),
						actor.capabilities().stream().filter(capability -> !UNPUBLISHED.contains(capability)).sorted()
								.toList(),
						session.csrfToken(), this.airportTime.zoneId().getId()),
				this.clock, response);
	}

	record SessionResponse(String workerId, String role, List<Capability> capabilities, String csrfToken,
			String airportTimezone) {
	}
}
