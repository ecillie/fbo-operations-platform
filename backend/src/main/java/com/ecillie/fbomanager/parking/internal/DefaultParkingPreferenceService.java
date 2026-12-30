package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingAreaPreference;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpotPreference;
import com.ecillie.fbomanager.parking.ParkingPreferenceService;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.persistence.PersistenceFailure;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.NaturalKey;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultParkingPreferenceService implements ParkingPreferenceService {

	private static final String AREA_TARGET = "PARKING_AREA_PREFERENCE";

	private static final String SPOT_TARGET = "PARKING_SPOT_PREFERENCE";

	private static final String CONFLICT = "PARKING_CONFLICT";

	private static final String RANK = "preferenceRank";

	private final ParkingPreferenceRepository preferences;
	private final ParkingAreaRepository areas;
	private final ParkingRepository spots;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultParkingPreferenceService(ParkingPreferenceRepository preferences, ParkingAreaRepository areas,
			ParkingRepository spots, AuditLog auditLog, Clock clock) {
		this.preferences = preferences;
		this.areas = areas;
		this.spots = spots;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public List<ParkingAreaPreference> areaPreferences(String areaCode, ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		requireArea(areaCode);
		return this.preferences.findAreaPreferences(areaCode);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_PREFERENCE_SAVE, targetType = AREA_TARGET)
	@Transactional
	public ParkingAreaPreference saveAreaPreference(ParkingAreaPreference preference, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		String areaCode = preference.parkingAreaCode();
		String categoryCode = preference.aircraftCategoryCode();
		return translateSave("parking_area_preferences_category_fk", categoryCode, () -> {
			// A new preference has no row to lock. With the area locked, the second of
			// two first saves waits, then reads the rank that the first one saved.
			lockArea(areaCode);
			Short previous = this.preferences.lockAreaPreference(areaCode, categoryCode)
					.map(ParkingAreaPreference::preferenceRank).orElse(null);
			ParkingAreaPreference saved = this.preferences.saveAreaPreference(preference);
			record(actor, AuditAction.PARKING_AREA_PREFERENCE_SAVE, AREA_TARGET, areaCode, categoryCode, previous,
					saved.preferenceRank());
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_PREFERENCE_REMOVE, targetType = AREA_TARGET)
	@Transactional
	public void removeAreaPreference(String areaCode, String categoryCode, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		String area = NaturalKey.code(areaCode);
		String category = NaturalKey.code(categoryCode);
		DomainFailures.translate(CONFLICT, () -> {
			ParkingAreaPreference previous = this.preferences.lockAreaPreference(area, category)
					.orElseThrow(() -> preferenceNotFound("parkingAreaCode", area, category));
			this.preferences.removeAreaPreference(area, category);
			record(actor, AuditAction.PARKING_AREA_PREFERENCE_REMOVE, AREA_TARGET, area, category,
					previous.preferenceRank(), null);
			return previous;
		});
	}

	@Override
	@Transactional(readOnly = true)
	public List<ParkingSpotPreference> spotPreferences(String spotCode, ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		requireSpot(spotCode);
		return this.preferences.findSpotPreferences(spotCode);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_PREFERENCE_SAVE, targetType = SPOT_TARGET)
	@Transactional
	public ParkingSpotPreference saveSpotPreference(ParkingSpotPreference preference, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		String spotCode = preference.parkingSpotCode();
		String categoryCode = preference.aircraftCategoryCode();
		return translateSave("parking_spot_preferences_category_fk", categoryCode, () -> {
			// Locked first for the same reason as the area of an area preference.
			this.spots.lockSpot(spotCode).orElseThrow(() -> spotNotFound(spotCode));
			Short previous = this.preferences.lockSpotPreference(spotCode, categoryCode)
					.map(ParkingSpotPreference::preferenceRank).orElse(null);
			ParkingSpotPreference saved = this.preferences.saveSpotPreference(preference);
			record(actor, AuditAction.PARKING_SPOT_PREFERENCE_SAVE, SPOT_TARGET, spotCode, categoryCode, previous,
					saved.preferenceRank());
			return saved;
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_PREFERENCE_REMOVE, targetType = SPOT_TARGET)
	@Transactional
	public void removeSpotPreference(String spotCode, String categoryCode, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		String spot = NaturalKey.code(spotCode);
		String category = NaturalKey.code(categoryCode);
		DomainFailures.translate(CONFLICT, () -> {
			ParkingSpotPreference previous = this.preferences.lockSpotPreference(spot, category)
					.orElseThrow(() -> preferenceNotFound("parkingSpotCode", spot, category));
			this.preferences.removeSpotPreference(spot, category);
			record(actor, AuditAction.PARKING_SPOT_PREFERENCE_REMOVE, SPOT_TARGET, spot, category,
					previous.preferenceRank(), null);
			return previous;
		});
	}

	private void requireArea(String areaCode) {
		if (this.areas.findAreaWithDescendants(areaCode).isEmpty()) {
			throw areaNotFound(areaCode);
		}
	}

	private void lockArea(String areaCode) {
		if (this.areas.lockAreas().stream().noneMatch(area -> area.areaCode().equals(areaCode))) {
			throw areaNotFound(areaCode);
		}
	}

	private void requireSpot(String spotCode) {
		if (this.spots.findSpot(spotCode).isEmpty()) {
			throw spotNotFound(spotCode);
		}
	}

	private static DomainNotFoundException areaNotFound(String areaCode) {
		return new DomainNotFoundException("PARKING_AREA_NOT_FOUND", "The parking area was not found.",
				Map.of("parkingAreaCode", NaturalKey.code(areaCode)));
	}

	private static DomainNotFoundException spotNotFound(String spotCode) {
		return new DomainNotFoundException("PARKING_SPOT_NOT_FOUND", "The parking spot was not found.",
				Map.of("parkingSpotCode", NaturalKey.code(spotCode)));
	}

	// The parking module may not depend on the aircraft module, so an unknown
	// category is told from the foreign key that the save violates.
	private static <T> T translateSave(String categoryConstraint, String categoryCode, Supplier<T> operation) {
		try {
			return operation.get();
		} catch (PersistenceFailure failure) {
			if (categoryConstraint.equals(failure.constraint())) {
				throw new DomainNotFoundException("AIRCRAFT_CATEGORY_NOT_FOUND", "The aircraft category was not found.",
						Map.of("code", categoryCode));
			}
			throw DomainFailures.from(failure, CONFLICT);
		}
	}

	private static DomainNotFoundException preferenceNotFound(String ownerField, String ownerCode,
			String categoryCode) {
		return new DomainNotFoundException("PARKING_PREFERENCE_NOT_FOUND", "The parking preference was not found.",
				Map.of(ownerField, ownerCode, "aircraftCategoryCode", categoryCode));
	}

	// A null previous rank is a new preference; a null current rank is a removal.
	private void record(ActorContext actor, AuditAction action, String targetType, String ownerCode,
			String categoryCode, Short previous, Short current) {
		Map<String, String> before = previous == null ? Map.of() : Map.of(RANK, previous.toString());
		Map<String, String> after = Collections.singletonMap(RANK, Objects.toString(current, null));
		this.auditLog.record(actor, AuditEvent.changeWithAllValues(action, this.clock.instant(), targetType,
				ownerCode + "/" + categoryCode, before, after, null));
	}
}
