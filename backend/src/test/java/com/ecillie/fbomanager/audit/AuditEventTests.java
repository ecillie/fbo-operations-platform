package com.ecillie.fbomanager.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class AuditEventTests {

	private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

	@Test
	void offersEveryCategoryActionAndOutcome() {
		assertThat(Arrays.stream(AuditAction.values()).collect(Collectors.groupingBy(AuditAction::category)))
				.containsOnly(
						Map.entry(AuditCategory.AUTHENTICATION, List.of(AuditAction.SIGN_IN, AuditAction.SIGN_OUT)),
						Map.entry(AuditCategory.SESSION,
								List.of(AuditAction.SESSION_CREATE, AuditAction.SESSION_ROTATE,
										AuditAction.SESSION_REVOKE)),
						Map.entry(AuditCategory.CONFIGURATION, List.of(AuditAction.CONFIGURATION_CHANGE)),
						Map.entry(AuditCategory.MIGRATION, List.of(AuditAction.MIGRATION_APPLY)),
						Map.entry(AuditCategory.SECURITY,
								List.of(AuditAction.IDENTITY_LINK, AuditAction.IDENTITY_DISABLE,
										AuditAction.ADMINISTRATOR_BOOTSTRAP, AuditAction.WORKER_CREATE,
										AuditAction.WORKER_ROLE_CHANGE, AuditAction.WORKER_ACTIVATE,
										AuditAction.WORKER_DEACTIVATE, AuditAction.ROLE_CREATE, AuditAction.ROLE_CHANGE,
										AuditAction.CAPABILITY_CHECK)),
						Map.entry(AuditCategory.CATALOG, List.of(AuditAction.CUSTOMER_CREATE,
								AuditAction.CUSTOMER_UPDATE, AuditAction.CUSTOMER_DEACTIVATE,
								AuditAction.CUSTOMER_ACTIVATE, AuditAction.AIRCRAFT_CATEGORY_CREATE,
								AuditAction.AIRCRAFT_CATEGORY_UPDATE, AuditAction.OPERATION_TYPE_CREATE,
								AuditAction.OPERATION_TYPE_UPDATE, AuditAction.OPERATION_TYPE_DEACTIVATE,
								AuditAction.OPERATION_TYPE_ACTIVATE, AuditAction.MANUFACTURER_CREATE,
								AuditAction.AIRCRAFT_MODEL_CREATE, AuditAction.AIRCRAFT_MODEL_UPDATE,
								AuditAction.AIRCRAFT_MODEL_DEACTIVATE, AuditAction.AIRCRAFT_MODEL_ACTIVATE,
								AuditAction.AIRCRAFT_CREATE, AuditAction.AIRCRAFT_UPDATE,
								AuditAction.AIRCRAFT_DEACTIVATE, AuditAction.AIRCRAFT_ACTIVATE,
								AuditAction.PARKING_AREA_CREATE, AuditAction.PARKING_AREA_UPDATE,
								AuditAction.PARKING_AREA_DEACTIVATE, AuditAction.PARKING_AREA_ACTIVATE,
								AuditAction.PARKING_SPOT_CREATE, AuditAction.PARKING_SPOT_UPDATE,
								AuditAction.PARKING_SPOT_TAKE_OUT_OF_SERVICE,
								AuditAction.PARKING_SPOT_RETURN_TO_SERVICE, AuditAction.PARKING_AREA_PREFERENCE_SAVE,
								AuditAction.PARKING_AREA_PREFERENCE_REMOVE, AuditAction.PARKING_SPOT_PREFERENCE_SAVE,
								AuditAction.PARKING_SPOT_PREFERENCE_REMOVE, AuditAction.SERVICE_TYPE_CREATE,
								AuditAction.SERVICE_TYPE_UPDATE, AuditAction.SERVICE_TYPE_DEACTIVATE,
								AuditAction.SERVICE_TYPE_ACTIVATE)),
						Map.entry(AuditCategory.OPERATIONS, List.of(AuditAction.VISIT_CREATE, AuditAction.VISIT_UPDATE,
								AuditAction.VISIT_MARK_INBOUND, AuditAction.VISIT_ARRIVE,
								AuditAction.VISIT_ASSIGN_PARKING, AuditAction.VISIT_DEPART, AuditAction.VISIT_CANCEL,
								AuditAction.PARKING_OVERRIDE, AuditAction.SERVICE_REQUEST_CREATE,
								AuditAction.SERVICE_REQUEST_UPDATE, AuditAction.SERVICE_REQUEST_START,
								AuditAction.SERVICE_REQUEST_COMPLETE, AuditAction.SERVICE_REQUEST_CANCEL)));
		assertThat(AuditOutcome.values()).extracting(AuditOutcome::code).containsExactly("success", "failure",
				"denied");
	}

	@Test
	void buildsAnEventWithOnlyTheRequiredValues() {
		AuditEvent event = new Fields().build();

		assertThat(event.category()).isEqualTo(AuditCategory.CONFIGURATION);
		assertThat(event.changedFields()).isEmpty();
		assertThat(event.beforeValues()).isEmpty();
		assertThat(event.afterValues()).isEmpty();
	}

	@Test
	void refusesAnEventWithoutAnAction() {
		assertMissing(fields -> fields.action = null, "action");
	}

	@Test
	void refusesAnEventWithoutAnOutcome() {
		assertMissing(fields -> fields.outcome = null, "outcome");
	}

	@Test
	void refusesAnEventWithoutATime() {
		assertMissing(fields -> fields.occurredAt = null, "occurredAt");
	}

	@Test
	void refusesMissingCollections() {
		assertMissing(fields -> fields.changedFields = null, "changedFields");
		assertMissing(fields -> fields.beforeValues = null, "beforeValues");
		assertMissing(fields -> fields.afterValues = null, "afterValues");
	}

	@Test
	void acceptsTextAtItsLengthLimit() {
		Fields fields = new Fields();
		fields.actorWorkerId = 1L;
		fields.providerIssuer = "i".repeat(2048);
		fields.providerSubjectHash = "h".repeat(128);
		fields.targetType = "T".repeat(64);
		fields.targetId = "t".repeat(200);
		fields.sourceNetworkClass = "N".repeat(32);
		fields.reason = "\uD83D\uDEEB".repeat(500);
		fields.errorCode = "E".repeat(64);

		assertThat(fields.build().reason()).isEqualTo(fields.reason);
	}

	@Test
	void refusesBlankPaddedOverLongOrUnstorableText() {
		for (String bad : List.of("", "   ", " padded ", "nul\0")) {
			assertInvalid(fields -> fields.providerIssuer = bad, "providerIssuer");
			assertInvalid(fields -> fields.providerSubjectHash = bad, "providerSubjectHash");
			assertInvalid(fields -> {
				fields.targetType = "AIRPORT";
				fields.targetId = bad;
			}, "targetId");
			assertInvalid(fields -> fields.reason = bad, "reason");
		}
		assertInvalid(fields -> fields.providerIssuer = "i".repeat(2049), "providerIssuer");
		assertInvalid(fields -> fields.providerSubjectHash = "h".repeat(129), "providerSubjectHash");
		assertInvalid(fields -> {
			fields.targetType = "AIRPORT";
			fields.targetId = "t".repeat(201);
		}, "targetId");
		assertInvalid(fields -> fields.reason = "r".repeat(501), "reason");
	}

	@Test
	void refusesMalformedCodes() {
		for (String bad : List.of("", " ", "lower", "HAS SPACE")) {
			assertInvalid(fields -> fields.targetType = bad, "targetType");
			assertInvalid(fields -> fields.sourceNetworkClass = bad, "sourceNetworkClass");
			assertInvalid(fields -> fields.errorCode = bad, "errorCode");
		}
		assertInvalid(fields -> fields.targetType = "1TYPE", "targetType");
		assertInvalid(fields -> fields.targetType = "T".repeat(65), "targetType");
		assertInvalid(fields -> fields.sourceNetworkClass = "N".repeat(33), "sourceNetworkClass");
		assertInvalid(fields -> fields.errorCode = "E".repeat(65), "errorCode");
	}

	@Test
	void refusesATargetIdWithoutATargetType() {
		assertInvalid(fields -> fields.targetId = "KXYZ", "targetId requires a targetType");
	}

	@Test
	void refusesANonPositiveWorkerId() {
		assertInvalid(fields -> fields.actorWorkerId = 0L, "actorWorkerId");
	}

	@Test
	void refusesUnstorableFieldNamesAndValues() {
		assertInvalid(fields -> fields.changedFields = List.of("na\0me"), "changedFields");
		assertInvalid(fields -> fields.beforeValues = Map.of("na\0me", "value"), "beforeValues");
		assertInvalid(fields -> fields.afterValues = Map.of("name", "va\0lue"), "afterValues");
		assertThatThrownBy(() -> {
			Fields fields = new Fields();
			fields.changedFields = Arrays.asList("name", null);
			fields.build();
		}).isInstanceOf(NullPointerException.class);
	}

	@Test
	void copiesItsCollectionsAndKeepsUnsetValues() {
		Fields fields = new Fields();
		fields.changedFields = new ArrayList<>(List.of("iataCode"));
		fields.beforeValues = new HashMap<>();
		fields.beforeValues.put("iataCode", null);
		fields.afterValues = new LinkedHashMap<>(Map.of("iataCode", "XYZ"));

		AuditEvent event = fields.build();
		fields.changedFields.clear();
		fields.beforeValues.clear();
		fields.afterValues.clear();

		assertThat(event.changedFields()).containsExactly("iataCode");
		assertThat(event.beforeValues()).containsEntry("iataCode", null);
		assertThat(event.afterValues()).containsEntry("iataCode", "XYZ");
		assertThatThrownBy(() -> event.afterValues().clear()).isInstanceOf(UnsupportedOperationException.class);
	}

	@Test
	void aChangeStoresOnlyChangedValuesAndNamesUnstoredFields() {
		Map<String, String> previous = values("name", "Old", "parent", "NORTH", "notes", "private", "active", "true");
		Map<String, String> current = values("name", "New", "parent", null, "notes", "secret", "active", "true");

		AuditEvent event = AuditEvent.change(AuditAction.PARKING_AREA_UPDATE, NOW, "PARKING_AREA", "RAMP", previous,
				current, Set.of("notes"), "renamed");

		assertThat(event).isEqualTo(new AuditEvent(AuditAction.PARKING_AREA_UPDATE, AuditOutcome.SUCCESS, NOW, null,
				null, null, "PARKING_AREA", "RAMP", null, List.of("name", "parent", "notes"),
				values("name", "Old", "parent", "NORTH"), values("name", "New", "parent", null), "renamed", null));
	}

	@Test
	void aChangeFromNothingStoresNoValuesBeforeIt() {
		AuditEvent event = AuditEvent.change(AuditAction.PARKING_AREA_CREATE, NOW, "PARKING_AREA", "RAMP", Map.of(),
				values("name", "New", "parent", null, "notes", "secret"), Set.of("notes"), null);

		assertThat(event.changedFields()).containsExactly("name", "notes");
		assertThat(event.beforeValues()).isEmpty();
		assertThat(event.afterValues()).isEqualTo(Map.of("name", "New"));
	}

	@Test
	void aChangeWithAllValuesAlsoStoresTheUnchangedOnes() {
		Map<String, String> previous = values("roleName", "Fueler", "description", null);
		Map<String, String> current = values("roleName", "Fueler", "description", "Fuels");

		AuditEvent event = AuditEvent.changeWithAllValues(AuditAction.ROLE_CHANGE, NOW, "ROLE", "Fueler", previous,
				current, "reword");

		assertThat(event).isEqualTo(new AuditEvent(AuditAction.ROLE_CHANGE, AuditOutcome.SUCCESS, NOW, null, null, null,
				"ROLE", "Fueler", null, List.of("description"), previous, current, "reword", null));
	}

	@Test
	void aChangeWithAllValuesKeepsAnUnchangedValueAndARemovedOne() {
		AuditEvent unchanged = AuditEvent.changeWithAllValues(AuditAction.PARKING_AREA_PREFERENCE_SAVE, NOW,
				"PARKING_AREA_PREFERENCE", "RAMP/JET", values("rank", "1"), values("rank", "1"), null);
		AuditEvent removed = AuditEvent.changeWithAllValues(AuditAction.PARKING_AREA_PREFERENCE_REMOVE, NOW,
				"PARKING_AREA_PREFERENCE", "RAMP/JET", values("rank", "1"), values("rank", null), null);

		assertThat(unchanged.changedFields()).isEmpty();
		assertThat(unchanged.beforeValues()).isEqualTo(values("rank", "1"));
		assertThat(unchanged.afterValues()).isEqualTo(values("rank", "1"));
		assertThat(removed.changedFields()).containsExactly("rank");
		assertThat(removed.beforeValues()).isEqualTo(values("rank", "1"));
		assertThat(removed.afterValues()).isEqualTo(values("rank", null));
	}

	// Ordered, and unlike Map.of it keeps an unset value.
	private static Map<String, String> values(String... pairs) {
		Map<String, String> values = new LinkedHashMap<>();
		for (int index = 0; index < pairs.length; index += 2) {
			values.put(pairs[index], pairs[index + 1]);
		}
		return values;
	}

	private static void assertMissing(Consumer<Fields> change, String name) {
		Fields fields = new Fields();
		change.accept(fields);

		assertThatThrownBy(fields::build).isInstanceOf(NullPointerException.class).hasMessage(name);
	}

	private static void assertInvalid(Consumer<Fields> change, String message) {
		Fields fields = new Fields();
		change.accept(fields);

		assertThatThrownBy(fields::build).isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith(message);
	}

	private static final class Fields {

		private AuditAction action = AuditAction.CONFIGURATION_CHANGE;
		private AuditOutcome outcome = AuditOutcome.SUCCESS;
		private Instant occurredAt = NOW;
		private Long actorWorkerId;
		private String providerIssuer;
		private String providerSubjectHash;
		private String targetType;
		private String targetId;
		private String sourceNetworkClass;
		private List<String> changedFields = List.of();
		private Map<String, String> beforeValues = Map.of();
		private Map<String, String> afterValues = Map.of();
		private String reason;
		private String errorCode;

		private AuditEvent build() {
			return new AuditEvent(this.action, this.outcome, this.occurredAt, this.actorWorkerId, this.providerIssuer,
					this.providerSubjectHash, this.targetType, this.targetId, this.sourceNetworkClass,
					this.changedFields, this.beforeValues, this.afterValues, this.reason, this.errorCode);
		}
	}
}
