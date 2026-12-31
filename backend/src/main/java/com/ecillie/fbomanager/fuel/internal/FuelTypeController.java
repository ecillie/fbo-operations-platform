package com.ecillie.fbomanager.fuel.internal;

import static com.ecillie.fbomanager.web.ApiQuery.activeFilter;
import static com.ecillie.fbomanager.web.ApiQuery.firstSortPage;

import com.ecillie.fbomanager.fuel.FuelInventoryService;
import com.ecillie.fbomanager.fuel.FuelModels.FuelType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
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
		// The resolver always adds code, so a sort by name has it too.
		ApiSort code = page.sort().stream().filter(sort -> sort.field().equals("code")).findFirst().orElseThrow();
		RepositoryPage<FuelType> types = this.fuel.fuelTypes(activeFilter(page), firstSortPage(page),
				Direction.valueOf(code.direction().name()), actor);
		return new ApiCollectionResponse<>(types.items().stream()
				.map(type -> new FuelTypeResponse(type.code(), type.name(), type.defaultUnit(), type.active()))
				.toList(), ApiPageMetadata.of(page, types.total()), ApiMeta.of(this.clock, response));
	}

	record FuelTypeResponse(String code, String name, String defaultUnit, boolean active) {
	}
}
