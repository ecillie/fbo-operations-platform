package com.ecillie.fbomanager.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.AdministrationModels.Customer;
import com.ecillie.fbomanager.administration.AdministrationModels.CustomerFilter;
import com.ecillie.fbomanager.administration.internal.AdministrationRepository;
import com.ecillie.fbomanager.administration.internal.DefaultAdministrationService;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainAuthorizationException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Clock;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AdministrationServiceTests {

	private static final ActorContext READER = new ActorContext("administration-unit-reader",
			Set.of(Capability.ADMINISTRATION_READ));

	private final AdministrationRepository repository = mock(AdministrationRepository.class);
	private final AdministrationService service = new DefaultAdministrationService(this.repository,
			mock(AuditLog.class), Clock.systemUTC());

	@Test
	void airportSettingsThatWereNeverSavedAreNotFound() {
		when(this.repository.findAirportSettings()).thenReturn(Optional.empty());

		assertThatThrownBy(() -> this.service.airportSettings(READER)).isInstanceOfSatisfying(
				DomainNotFoundException.class,
				failure -> assertThat(failure.code()).isEqualTo("AIRPORT_SETTINGS_NOT_FOUND"));
	}

	@Test
	void aCustomerThatDoesNotExistIsNotFound() {
		when(this.repository.findCustomer(42L)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> this.service.customer(42L, READER)).isInstanceOfSatisfying(
				DomainNotFoundException.class, failure -> assertThat(failure.code()).isEqualTo("CUSTOMER_NOT_FOUND"));
	}

	@Test
	void customerSummariesNeedTheAircraftReadCapability() {
		assertRefused((service, actor) -> service.customerSummaries(Set.of(42L), actor),
				allBut(Capability.AIRCRAFT_READ), Capability.AIRCRAFT_READ);
	}

	@ParameterizedTest
	@MethodSource("reads")
	void aReadWithoutTheReadCapabilityIsRefused(BiConsumer<AdministrationService, ActorContext> read) {
		assertRefused(read, allBut(Capability.ADMINISTRATION_READ), Capability.ADMINISTRATION_READ);
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheWriteCapabilityIsRefused(BiConsumer<AdministrationService, ActorContext> write) {
		assertRefused(write, allBut(Capability.ADMINISTRATION_WRITE), Capability.ADMINISTRATION_WRITE);
	}

	@ParameterizedTest
	@MethodSource("writes")
	void theReadCapabilityAloneDoesNotPermitAWrite(BiConsumer<AdministrationService, ActorContext> write) {
		assertRefused(write, READER, Capability.ADMINISTRATION_WRITE);
	}

	private void assertRefused(BiConsumer<AdministrationService, ActorContext> operation, ActorContext actor,
			Capability needed) {
		assertThatThrownBy(() -> operation.accept(this.service, actor))
				.isInstanceOfSatisfying(DomainAuthorizationException.class, failure -> {
					assertThat(failure.code()).isEqualTo("CAPABILITY_REQUIRED");
					assertThat(failure.details()).isEqualTo(Map.of("capability", needed.name()));
				});
		verifyNoInteractions(this.repository);
	}

	private static ActorContext allBut(Capability capability) {
		return new ActorContext("administration-unit-outsider", EnumSet.complementOf(EnumSet.of(capability)));
	}

	private static Stream<Arguments> reads() {
		return Stream.of(operation("airportSettings", (service, actor) -> service.airportSettings(actor)),
				operation("customer", (service, actor) -> service.customer(42L, actor)),
				operation("customers", (service, actor) -> service.customers(new CustomerFilter(null, null),
						new RepositoryPageRequest(0, 10, "name", RepositoryPageRequest.Direction.ASC), actor)));
	}

	private static Stream<Arguments> writes() {
		AirportSettings settings = new AirportSettings("KSYN", "Synthetic Field", "SYN", ZoneId.of("UTC"), null);
		Customer customer = new Customer(null, "Synthetic Customer", null, null, null, true, null);
		return Stream.of(
				operation("saveAirportSettings",
						(service, actor) -> service.saveAirportSettings(settings, "unit test", actor)),
				operation("createCustomer", (service, actor) -> service.createCustomer(customer, actor)),
				operation("updateCustomer", (service, actor) -> service.updateCustomer(customer, actor)),
				operation("deactivateCustomer", (service, actor) -> service.deactivateCustomer(42L, actor)),
				operation("activateCustomer", (service, actor) -> service.activateCustomer(42L, actor)));
	}

	private static Arguments operation(String name, BiConsumer<AdministrationService, ActorContext> call) {
		return Arguments.of(Named.of(name, call));
	}
}
