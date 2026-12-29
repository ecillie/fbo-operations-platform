package com.ecillie.fbomanager.administration.internal;

import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import com.ecillie.fbomanager.shared.RepositoryPageRequest.Direction;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.ApiSort;
import com.ecillie.fbomanager.web.BoundedPage;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reads and writes customers. */
@RestController
@RequestMapping(ApiConstants.V1_PATH + "/customers")
class CustomerController {

	// The repository breaks ties by ascending ID only.
	private static final ApiSort TIE_BREAKER = new ApiSort("customerId", ApiSort.Direction.ASC);

	private final AdministrationService administration;
	private final Clock clock;

	CustomerController(AdministrationService administration, Clock clock) {
		this.administration = administration;
		this.clock = clock;
	}

	@GetMapping
	ApiCollectionResponse<CustomerResponse> customers(
			@BoundedPage(allowedFilters = {"active", "q"}, allowedSorts = {"name", "customerId", "createdAt",
					"updatedAt"}, defaultSort = "name,asc", tieBreaker = "customerId") ApiPageRequest page,
			ActorContext actor, HttpServletResponse response) {
		CustomerFilter filter = new CustomerFilter(activeFilter(page), nameFilter(page));
		RepositoryPage<Customer> found = this.administration.customers(filter, repositoryPage(page), actor);
		return new ApiCollectionResponse<>(found.items().stream().map(CustomerResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), meta(response));
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<CustomerResponse>> createCustomer(@Valid @RequestBody CustomerRequest request,
			ActorContext actor, HttpServletResponse response) {
		Customer customer = this.administration.createCustomer(customer(null, request), actor);
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/customers/" + customer.customerId()))
				.body(envelope(customer, response));
	}

	@GetMapping("/{customerId}")
	ApiResponse<CustomerResponse> customer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		return envelope(this.administration.customer(id(customerId), actor), response);
	}

	@PutMapping(path = "/{customerId}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> updateCustomer(@PathVariable String customerId,
			@Valid @RequestBody CustomerRequest request, ActorContext actor, HttpServletResponse response) {
		return envelope(this.administration.updateCustomer(customer(id(customerId), request), actor), response);
	}

	@PostMapping(path = "/{customerId}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> deactivateCustomer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		return envelope(this.administration.deactivateCustomer(id(customerId), actor), response);
	}

	@PostMapping(path = "/{customerId}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> activateCustomer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		return envelope(this.administration.activateCustomer(id(customerId), actor), response);
	}

	// A new customer is active, and an update keeps the stored active state.
	private static Customer customer(Long customerId, CustomerRequest request) {
		return new Customer(customerId, request.name(), request.phone().orElse(null), request.email().orElse(null),
				request.notes().orElse(null), true, null);
	}

	private ApiResponse<CustomerResponse> envelope(Customer customer, HttpServletResponse response) {
		return new ApiResponse<>(CustomerResponse.of(customer), meta(response));
	}

	// The correlation filter has already put the request ID on the response.
	private ApiMeta meta(HttpServletResponse response) {
		return new ApiMeta(response.getHeader(ApiConstants.REQUEST_ID_HEADER),
				this.clock.instant().truncatedTo(ChronoUnit.MICROS));
	}

	// No customer has an ID of another form.
	private static long id(String path) {
		try {
			return Long.parseLong(new GeneratedId(path).value());
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "The customer was not found.");
		}
	}

	private static RepositoryPageRequest repositoryPage(ApiPageRequest page) {
		ApiSort first = page.sort().getFirst();
		List<ApiSort> rest = page.sort().subList(1, page.sort().size());
		if (!rest.isEmpty() && !rest.equals(List.of(TIE_BREAKER))) {
			throw invalid("Only one sort field is supported, optionally followed by customerId,asc.");
		}
		long offset = (long) page.page() * page.size();
		if (offset > Integer.MAX_VALUE) {
			throw invalid("page is outside the allowed range.");
		}
		return new RepositoryPageRequest((int) offset, page.size(), first.field(),
				Direction.valueOf(first.direction().name()));
	}

	private static Boolean activeFilter(ApiPageRequest page) {
		String value = single(page, "active");
		if (value == null) {
			return null;
		}
		if (!value.equals("true") && !value.equals("false")) {
			throw invalid("active must be true or false, supplied once.");
		}
		return Boolean.valueOf(value);
	}

	private static String nameFilter(ApiPageRequest page) {
		String value = single(page, "q");
		// PostgreSQL text cannot hold the NUL character.
		if (value != null && value.indexOf('\0') >= 0) {
			throw invalid("q must not contain the NUL character.");
		}
		return value;
	}

	private static String single(ApiPageRequest page, String filter) {
		List<String> values = page.filters().get(filter);
		if (values == null) {
			return null;
		}
		if (values.size() != 1) {
			throw invalid(filter + " may be supplied only once.");
		}
		return values.getFirst();
	}

	private static ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
	}

	record CustomerResponse(GeneratedId customerId, String name, @JsonInclude(JsonInclude.Include.ALWAYS) String phone,
			@JsonInclude(JsonInclude.Include.ALWAYS) String email,
			@JsonInclude(JsonInclude.Include.ALWAYS) String notes, boolean active, Instant createdAt,
			Instant updatedAt) {

		static CustomerResponse of(Customer customer) {
			return new CustomerResponse(GeneratedId.from(customer.customerId()), customer.name(), customer.phone(),
					customer.email(), customer.notes(), customer.active(), customer.audit().createdAt(),
					customer.audit().updatedAt());
		}
	}
}
