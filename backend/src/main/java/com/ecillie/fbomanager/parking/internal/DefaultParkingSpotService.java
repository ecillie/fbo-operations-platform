package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.parking.ParkingSpotService;
import com.ecillie.fbomanager.parking.SpotOccupancyLookup;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository.AreaState;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.OperationalStatus;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultParkingSpotService implements ParkingSpotService {

	private static final String SPOT_TARGET = "PARKING_SPOT";

	// Named as changed in audit events, but their values are never stored.
	private static final Set<String> UNSTORED_AUDIT_VALUES = Set.of("notes");

	private final ParkingRepository repository;
	private final ParkingAreaRepository areas;
	private final SpotOccupancyLookup occupancy;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultParkingSpotService(ParkingRepository repository, ParkingAreaRepository areas,
			SpotOccupancyLookup occupancy, AuditLog auditLog, Clock clock) {
		this.repository = repository;
		this.areas = areas;
		this.occupancy = occupancy;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public SpotView spot(String spotCode, ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		return view(spotCode);
	}

	@Override
	@Transactional(readOnly = true)
	public RepositoryPage<SpotView> spots(SpotViewFilter filter, RepositoryPageRequest page, ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		if (filter.areaCode() != null) {
			requireArea(filter.areaCode());
		}
		return this.repository.findSpotViews(filter, this.occupancy.occupiedSpotCodes(), page);
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_CREATE, targetType = SPOT_TARGET)
	@Transactional
	public SpotView createSpot(ParkingSpot spot, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return DomainFailures.translate("PARKING_CONFLICT", () -> {
			requireArea(spot.parkingAreaCode());
			ParkingSpot saved = this.repository.insertSpot(withStatus(spot, OperationalStatus.AVAILABLE));
			record(actor, AuditAction.PARKING_SPOT_CREATE, saved.spotCode(), Map.of(), auditValues(saved), null);
			return view(saved.spotCode());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_UPDATE, targetType = SPOT_TARGET)
	@Transactional
	public SpotView updateSpot(ParkingSpot spot, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return DomainFailures.translate("PARKING_CONFLICT", () -> {
			// Locks go areas first, then the spot, then occupancy. An arrival locks the
			// spot too, so occupancy read by a later statement than the spot lock includes
			// any arrival that got there first, and a later one waits for this change.
			this.areas.lockAreas();
			ParkingSpot previous = lockedSpot(spot.spotCode());
			Map<String, Boolean> open = this.areas.findAreas().stream()
					.collect(Collectors.toMap(state -> state.area().areaCode(), AreaState::open));
			if (!open.containsKey(spot.parkingAreaCode())) {
				throw areaNotFound(spot.parkingAreaCode());
			}
			if (open.get(previous.parkingAreaCode()) && !open.get(spot.parkingAreaCode())) {
				requireUnoccupied(previous.spotCode());
			}
			ParkingSpot saved = this.repository.updateSpot(withStatus(spot, previous.status()));
			record(actor, AuditAction.PARKING_SPOT_UPDATE, saved.spotCode(), auditValues(previous), auditValues(saved),
					null);
			return view(saved.spotCode());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_TAKE_OUT_OF_SERVICE, targetType = SPOT_TARGET)
	@Transactional
	public SpotView takeOutOfService(String spotCode, String reason, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		// An audit reason cannot be blank or padded.
		String statedReason = reason == null || reason.isBlank() ? null : reason.strip();
		return changeStatus(spotCode, AuditAction.PARKING_SPOT_TAKE_OUT_OF_SERVICE, statedReason, actor, previous -> {
			// The spot is already locked, so this sees every arrival that beat the lock.
			requireUnoccupied(previous.spotCode());
			return withStatus(previous, OperationalStatus.OUT_OF_SERVICE);
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_SPOT_RETURN_TO_SERVICE, targetType = SPOT_TARGET)
	@Transactional
	public SpotView returnToService(String spotCode, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return changeStatus(spotCode, AuditAction.PARKING_SPOT_RETURN_TO_SERVICE, null, actor,
				previous -> withStatus(previous, OperationalStatus.AVAILABLE));
	}

	private SpotView changeStatus(String spotCode, AuditAction action, String reason, ActorContext actor,
			Function<ParkingSpot, ParkingSpot> change) {
		return DomainFailures.translate("PARKING_CONFLICT", () -> {
			ParkingSpot previous = lockedSpot(spotCode);
			ParkingSpot saved = this.repository.updateSpot(change.apply(previous));
			record(actor, action, saved.spotCode(), auditValues(previous), auditValues(saved), reason);
			return view(saved.spotCode());
		});
	}

	private SpotView view(String spotCode) {
		return this.repository.findSpotView(spotCode, this.occupancy.occupiedSpotCodes())
				.orElseThrow(() -> spotNotFound(spotCode));
	}

	private ParkingSpot lockedSpot(String spotCode) {
		return this.repository.lockSpot(spotCode).orElseThrow(() -> spotNotFound(spotCode));
	}

	private void requireArea(String areaCode) {
		if (this.areas.findAreaWithDescendants(areaCode).isEmpty()) {
			throw areaNotFound(areaCode);
		}
	}

	private void requireUnoccupied(String spotCode) {
		if (this.occupancy.occupiedSpotCodes().contains(spotCode)) {
			throw new DomainConflictException("PARKING_SPOT_OCCUPIED", "The parking spot is occupied.",
					Map.of("parkingSpotCode", spotCode));
		}
	}

	private static ParkingSpot withStatus(ParkingSpot spot, OperationalStatus status) {
		return new ParkingSpot(spot.spotCode(), spot.parkingAreaCode(), spot.name(), status, spot.notes(),
				spot.audit());
	}

	private static DomainNotFoundException spotNotFound(String spotCode) {
		return new DomainNotFoundException("PARKING_SPOT_NOT_FOUND", "The parking spot was not found.",
				Map.of("parkingSpotCode", NaturalKey.code(spotCode)));
	}

	private static DomainNotFoundException areaNotFound(String areaCode) {
		return new DomainNotFoundException("PARKING_AREA_NOT_FOUND", "The parking area was not found.",
				Map.of("parkingAreaCode", areaCode));
	}

	private void record(ActorContext actor, AuditAction action, String spotCode, Map<String, String> previous,
			Map<String, String> current, String reason) {
		List<String> changed = current.keySet().stream()
				.filter(field -> !Objects.equals(previous.get(field), current.get(field))).toList();
		Map<String, String> before = new LinkedHashMap<>();
		Map<String, String> after = new LinkedHashMap<>();
		changed.stream().filter(field -> !UNSTORED_AUDIT_VALUES.contains(field)).forEach(field -> {
			if (!previous.isEmpty()) {
				before.put(field, previous.get(field));
			}
			after.put(field, current.get(field));
		});
		this.auditLog.record(actor, new AuditEvent(action, AuditOutcome.SUCCESS, this.clock.instant(), null, null, null,
				SPOT_TARGET, spotCode, null, changed, before, after, reason, null));
	}

	// The allowlist of the values an audit event may store.
	private static Map<String, String> auditValues(ParkingSpot spot) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("spotCode", spot.spotCode());
		values.put("parkingAreaCode", spot.parkingAreaCode());
		values.put("name", spot.name());
		values.put("status", spot.status().name());
		values.put("notes", spot.notes());
		return values;
	}
}
