package com.ecillie.fbomanager.fuel.internal;

import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelModels.FuelType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lists the fuel types an aircraft can use. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/fuel-types")
class FuelTypeController {

	private final FuelInventoryService fuel;
	private final Clock clock;

	FuelTypeController(FuelInventoryService fuel, Clock clock) {
		this.fuel = fuel;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<FuelTypeResponse> fuelTypes(
			@BoundedPage(allowedFilters = "active", allowedSorts = {"code", "name"}, defaultSort = {
					"name,asc"}, tieBreaker = "code") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		ApiSort first = page.sort().getFirst();
		// The resolver always adds code, so a sort by name has it too.
		ApiSort code = page.sort().stream().filter(sort -> sort.field().equals("code")).findFirst().orElseThrow();
		RepositoryPage<FuelType> types = this.fuel.fuelTypes(activeFilter(page),
				new RepositoryPageRequest(offset(page), page.size(), first.field(), direction(first)), direction(code),
				actor);
		// The correlation filter has already put the request ID on the response.
		ApiMeta meta = new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		return new ApiCollectionResponse<>(types.items().stream()
				.map(type -> new FuelTypeResponse(type.code(), type.name(), type.defaultUnit(), type.active()))
				.toList(), ApiPageMetadata.of(page, types.total()), meta);
	}

	private static Boolean activeFilter(ApiPageRequest page) {
		List<String> values = page.filters().get("active");
		if (values == null) {
			return null;
		}
		if (values.size() != 1 || !(values.getFirst().equals("true") || values.getFirst().equals("false"))) {
			throw invalid("active must be true or false, supplied once.");
		}
		return Boolean.valueOf(values.getFirst());
	}

	private static int offset(ApiPageRequest page) {
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		return (int) offset;
	}

	private static Direction direction(ApiSort sort) {
		return Direction.valueOf(sort.direction().name());
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}

	record FuelTypeResponse(String code, String name, String defaultUnit, boolean active) {
	}
}
