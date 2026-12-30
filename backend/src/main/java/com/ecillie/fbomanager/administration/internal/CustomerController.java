package com.ecillie.fbomanager.administration.internal;

import static com.ecillie.fbomanager.web.ApiQuery.invalid;
import static com.ecillie.fbomanager.web.ApiQuery.repositoryPage;
import static com.ecillie.fbomanager.web.ApiQuery.single;

import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.AdministrationService;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.GeneratedId;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.web.ApiCollectionResponse;
import com.ecillie.fbomanager.web.ApiConstants;
import com.ecillie.fbomanager.web.ApiException;
import com.ecillie.fbomanager.web.ApiMeta;
import com.ecillie.fbomanager.web.ApiPageMetadata;
import com.ecillie.fbomanager.web.ApiPageRequest;
import com.ecillie.fbomanager.web.ApiResponse;
import com.ecillie.fbomanager.web.BoundedPage;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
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
		this.administration.requireAdministrationRead(actor);
		CustomerFilter filter = new CustomerFilter(activeFilter(page), nameFilter(page));
		RepositoryPage<Customer> found = this.administration.customers(filter, repositoryPage(page, "customerId"),
				actor);
		return new ApiCollectionResponse<>(found.items().stream().map(CustomerResponse::of).toList(),
				ApiPageMetadata.of(page, found.total()), ApiMeta.of(this.clock, response));
	}

	// produces refuses an unacceptable Accept header before anything is saved.
	@PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<ApiResponse<CustomerResponse>> createCustomer(@Valid @RequestBody CustomerRequest request,
			ActorContext actor, HttpServletResponse response) {
		Customer customer = this.administration.createCustomer(customer(null, request), actor);
		return ResponseEntity.created(URI.create(ApiConstants.V1_PATH + "/customers/" + customer.customerId()))
				.body(ApiResponse.of(CustomerResponse.of(customer), this.clock, response));
	}

	@GetMapping("/{customerId}")
	ApiResponse<CustomerResponse> customer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		this.administration.requireAdministrationRead(actor);
		return ApiResponse.of(CustomerResponse.of(this.administration.customer(id(customerId), actor)), this.clock,
				response);
	}

	@PutMapping(path = "/{customerId}", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> updateCustomer(@PathVariable String customerId,
			@Valid @RequestBody CustomerRequest request, ActorContext actor, HttpServletResponse response) {
		return ApiResponse.of(
				CustomerResponse.of(this.administration.updateCustomer(customer(id(customerId), request), actor)),
				this.clock, response);
	}

	@PostMapping(path = "/{customerId}/deactivate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> deactivateCustomer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		return ApiResponse.of(CustomerResponse.of(this.administration.deactivateCustomer(id(customerId), actor)),
				this.clock, response);
	}

	@PostMapping(path = "/{customerId}/activate", produces = MediaType.APPLICATION_JSON_VALUE)
	ApiResponse<CustomerResponse> activateCustomer(@PathVariable String customerId, ActorContext actor,
			HttpServletResponse response) {
		return ApiResponse.of(CustomerResponse.of(this.administration.activateCustomer(id(customerId), actor)),
				this.clock, response);
	}

	// A new customer is active, and an update keeps the stored active state.
	private static Customer customer(Long customerId, CustomerRequest request) {
		return new Customer(customerId, request.name(), request.phone().orElse(null), request.email().orElse(null),
				request.notes().orElse(null), true, null);
	}

	// No customer has an ID of another form.
	private static long id(String path) {
		try {
			return Long.parseLong(new GeneratedId(path).value());
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "The customer was not found.");
		}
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
