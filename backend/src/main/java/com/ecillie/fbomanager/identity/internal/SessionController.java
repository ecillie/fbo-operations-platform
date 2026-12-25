package com.ecillie.fbomanager.identity.internal;

import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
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
			Capability.TASKS_EXECUTE);

	private final Clock clock;

	SessionController(Clock clock) {
		this.clock = clock;
	}

	@GetMapping
	ApiResponse<SessionResponse> session(ActorContext actor, HttpServletResponse response) {
		SignedInSession session = SignedInSession.current();
		// The correlation filter has already put the request ID on the response.
		ApiMeta meta = new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		return new ApiResponse<>(new SessionResponse(Long.toString(actor.workerId()), session.roleName(),
				actor.capabilities().stream().filter(capability -> !UNPUBLISHED.contains(capability)).sorted().toList(),
				session.csrfToken()), meta);
	}

	record SessionResponse(String workerId, String role, List<Capability> capabilities, String csrfToken) {
	}
}
