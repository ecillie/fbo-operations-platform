package com.ecillie.fbomanager.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ecillie.fbomanager.administration.AdministrationModels.AirportSettings;
import com.ecillie.fbomanager.administration.internal.AdministrationRepository;
import com.ecillie.fbomanager.administration.internal.DefaultAdministrationService;
import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class AirportSettingsSaveRuleTests {

	private static final Instant NOW = Instant.parse("2026-08-13T18:00:00Z");
	private static final ActorContext ACTOR = new ActorContext("settings-unit-actor",
			Set.of(Capability.ADMINISTRATION_READ, Capability.ADMINISTRATION_WRITE));
	private static final AirportSettings STORED = settings("KSYN", "Synthetic Field", "SYN", "America/New_York");

	private final AdministrationRepository repository = mock(AdministrationRepository.class);
	private final AuditLog auditLog = mock(AuditLog.class);
	private final AdministrationService service = new DefaultAdministrationService(this.repository, this.auditLog,
			Clock.fixed(NOW, ZoneOffset.UTC));

	@BeforeEach
	void saveReturnsWhatItIsGiven() {
		when(this.repository.saveAirportSettings(any())).thenAnswer(invocation -> invocation.getArgument(0));
	}

	@Test
	void aSecondAirportIsRefusedAsAConflict() {
		stored(STORED);

		assertThatThrownBy(() -> save(settings("KOTH", "Other Field", "OTH", "UTC"))).isInstanceOfSatisfying(
				DomainConflictException.class,
				failure -> assertThat(failure.code()).isEqualTo("AIRPORT_ALREADY_CONFIGURED"));
		verify(this.repository, never()).saveAirportSettings(any());
		verifyNoInteractions(this.auditLog);
	}

	@Test
	void codesAreStoredTrimmedAndUppercased() {
		stored(STORED);

		AirportSettings saved = save(settings(" ksyn ", "Synthetic Field", " syn ", "America/New_York"));

		assertThat(saved.icaoCode()).isEqualTo("KSYN");
		assertThat(saved.iataCode()).isEqualTo("SYN");
		verify(this.repository).saveAirportSettings(saved);
	}

	@ParameterizedTest
	@CsvSource({"KSY, SYN, icaoCode", "KSYNA, SYN, icaoCode", "KS-N, SYN, icaoCode", "KSÉN, SYN, icaoCode",
			"KSYN, SY, iataCode", "KSYN, SYNA, iataCode", "KSYN, S-N, iataCode"})
	void aMalformedCodeIsRefused(String icaoCode, String iataCode, String field) {
		assertInvalid(settings(icaoCode, "Synthetic Field", iataCode, "UTC"), field);
	}

	@Test
	void aNameOverTheMaximumLengthIsRefused() {
		assertInvalid(settings("KSYN", "n".repeat(161), "SYN", "UTC"), "name");
	}

	@Test
	void aNameHoldingANulCharacterIsRefused() {
		assertInvalid(settings("KSYN", "Synthetic\0Field", "SYN", "UTC"), "name");
	}

	@Test
	void aNameIsMeasuredInCharactersNotUtf16Units() {
		String name = "\uD83D\uDEEB".repeat(160);

		assertThat(save(settings("KSYN", name, "SYN", "UTC")).name()).isEqualTo(name);
	}

	@ParameterizedTest
	@ValueSource(strings = {"+05:00", "Z", "GMT+5", "UTC+05:00"})
	void aTimezoneThatIsNotATzDatabaseNameIsRefused(String timezone) {
		assertInvalid(settings("KSYN", "Synthetic Field", "SYN", timezone), "timezone");
	}

	@ParameterizedTest
	@ValueSource(strings = {"America/New_York", "US/Eastern", "UTC"})
	void aTzDatabaseNameIsSaved(String timezone) {
		AirportSettings saved = save(settings("KSYN", "Synthetic Field", "SYN", timezone));

		assertThat(saved.timezone().getId()).isEqualTo(timezone);
		verify(this.repository).saveAirportSettings(saved);
	}

	@Test
	void anAlreadyStoredFixedOffsetCanStillBeRead() {
		stored(settings("KSYN", "Synthetic Field", "SYN", "+05:00"));

		assertThat(this.service.airportSettings(ACTOR).timezone()).isEqualTo(ZoneOffset.ofHours(5));
	}

	@Test
	void aFirstSaveRecordsOneEvent() {
		save(STORED);

		assertThat(recorded().changedFields()).containsExactly("icaoCode", "name", "iataCode", "timezone");
	}

	@Test
	void aChangeRecordsOneEvent() {
		stored(STORED);

		save(settings("KSYN", "Renamed Field", "SYN", "America/New_York"));

		AuditEvent event = recorded();
		assertThat(event.changedFields()).containsExactly("name");
		assertThat(event.beforeValues()).isEqualTo(Map.of("name", "Synthetic Field"));
		assertThat(event.afterValues()).isEqualTo(Map.of("name", "Renamed Field"));
	}

	@Test
	void aSaveThatChangesNothingRecordsOneEventWithNoChangedFields() {
		stored(STORED);

		save(STORED);

		assertThat(recorded().changedFields()).isEmpty();
	}

	private void assertInvalid(AirportSettings settings, String field) {
		assertThatThrownBy(() -> save(settings)).isInstanceOfSatisfying(DomainValidationException.class, failure -> {
			assertThat(failure.code()).isEqualTo("AIRPORT_SETTINGS_INVALID");
			assertThat(failure.details()).isEqualTo(Map.of("field", field));
		});
		verify(this.repository, never()).saveAirportSettings(any());
		verifyNoInteractions(this.auditLog);
	}

	private AirportSettings save(AirportSettings settings) {
		return this.service.saveAirportSettings(settings, "unit test", ACTOR);
	}

	private void stored(AirportSettings settings) {
		when(this.repository.findAirportSettings()).thenReturn(Optional.of(settings));
	}

	private AuditEvent recorded() {
		ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
		verify(this.auditLog).record(any(), event.capture());
		assertThat(event.getValue().outcome()).isEqualTo(AuditOutcome.SUCCESS);
		assertThat(event.getValue().action()).isEqualTo(AuditAction.CONFIGURATION_CHANGE);
		return event.getValue();
	}

	private static AirportSettings settings(String icaoCode, String name, String iataCode, String timezone) {
		return new AirportSettings(icaoCode, name, iataCode, ZoneId.of(timezone), null);
	}
}
