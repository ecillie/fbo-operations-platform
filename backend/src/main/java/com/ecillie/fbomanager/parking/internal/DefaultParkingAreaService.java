package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.audit.AuditAction;
import com.ecillie.fbomanager.audit.AuditEvent;
import com.ecillie.fbomanager.audit.AuditLog;
import com.ecillie.fbomanager.audit.AuditOutcome;
import com.ecillie.fbomanager.audit.RefusalAuditedAs;
import com.ecillie.fbomanager.parking.ParkingAreaService;
import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.parking.SpotOccupancyLookup;
import com.ecillie.fbomanager.parking.internal.ParkingAreaRepository.AreaState;
import com.ecillie.fbomanager.persistence.DomainFailures;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.Capability;
import com.ecillie.fbomanager.shared.DomainConflictException;
import com.ecillie.fbomanager.shared.DomainNotFoundException;
import com.ecillie.fbomanager.shared.DomainValidationException;
import com.ecillie.fbomanager.shared.NaturalKey;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DefaultParkingAreaService implements ParkingAreaService {

	private static final String AREA_TARGET = "PARKING_AREA";

	private static final Set<String> UNSTORED_AUDIT_VALUES = Set.of("notes");

	private final ParkingAreaRepository repository;
	private final SpotOccupancyLookup occupancy;
	private final AuditLog auditLog;
	private final Clock clock;

	public DefaultParkingAreaService(ParkingAreaRepository repository, SpotOccupancyLookup occupancy, AuditLog auditLog,
			Clock clock) {
		this.repository = repository;
		this.occupancy = occupancy;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public List<AreaNode> areas(ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		List<AreaState> states = this.repository.findAreas();
		Map<String, List<AreaState>> children = childrenByParent(states);
		return states.stream().filter(state -> state.area().parentAreaCode() == null)
				.map(state -> node(state, children)).toList();
	}

	@Override
	@Transactional(readOnly = true)
	public AreaNode area(String areaCode, ActorContext actor) {
		actor.require(Capability.PARKING_READ);
		return subtree(NaturalKey.code(areaCode));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_CREATE, targetType = AREA_TARGET)
	@Transactional
	public AreaNode createArea(ParkingArea area, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return DomainFailures.translate("PARKING_CONFLICT", () -> {
			requireParent(area, byCode(this.repository.lockAreas()));
			ParkingArea saved = this.repository.insertArea(withActive(area, true));
			record(actor, AuditAction.PARKING_AREA_CREATE, saved.areaCode(), Map.of(), auditValues(saved), null);
			return subtree(saved.areaCode());
		});
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_UPDATE, targetType = AREA_TARGET)
	@Transactional
	public AreaNode updateArea(ParkingArea area, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return change(area.areaCode(), AuditAction.PARKING_AREA_UPDATE, null, actor,
				previous -> new ParkingArea(previous.areaCode(), area.parentAreaCode(), area.name(), area.notes(),
						previous.active(), null));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_DEACTIVATE, targetType = AREA_TARGET)
	@Transactional
	public AreaNode deactivateArea(String areaCode, String reason, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		// An audit reason cannot be blank or padded.
		String given = reason == null || reason.isBlank() ? null : reason.strip();
		return change(NaturalKey.code(areaCode), AuditAction.PARKING_AREA_DEACTIVATE, given, actor,
				previous -> withActive(previous, false));
	}

	@Override
	@RefusalAuditedAs(action = AuditAction.PARKING_AREA_ACTIVATE, targetType = AREA_TARGET)
	@Transactional
	public AreaNode activateArea(String areaCode, ActorContext actor) {
		actor.require(Capability.PARKING_WRITE);
		return change(NaturalKey.code(areaCode), AuditAction.PARKING_AREA_ACTIVATE, null, actor,
				previous -> withActive(previous, true));
	}

	private AreaNode change(String areaCode, AuditAction action, String reason, ActorContext actor,
			UnaryOperator<ParkingArea> change) {
		return DomainFailures.translate("PARKING_CONFLICT", () -> {
			Map<String, ParkingArea> areas = byCode(this.repository.lockAreas());
			ParkingArea previous = areas.get(areaCode);
			if (previous == null) {
				throw areaNotFound(areaCode);
			}
			ParkingArea next = change.apply(previous);
			requireParent(next, areas);
			if (isOpen(previous, areas) && !isOpen(next, areas)) {
				requireEmpty(areaCode);
			}
			ParkingArea saved = this.repository.updateArea(next);
			record(actor, action, areaCode, auditValues(previous), auditValues(saved), reason);
			return subtree(areaCode);
		});
	}

	// An arrival locks its spot before it takes it. Locking the spots first and
	// reading occupancy in a later statement therefore sees an arrival that got
	// there first, and makes a later one wait until the area is closed.
	private void requireEmpty(String areaCode) {
		List<String> spots = this.repository.lockSpotsBeneath(areaCode);
		Set<String> occupied = this.occupancy.occupiedSpotCodes();
		String blocking = spots.stream().filter(occupied::contains).collect(Collectors.joining(","));
		if (!blocking.isEmpty()) {
			throw new DomainConflictException("PARKING_SPOT_OCCUPIED", "The parking area has occupied spots.",
					Map.of("parkingSpotCodes", blocking));
		}
	}

	private static void requireParent(ParkingArea area, Map<String, ParkingArea> areas) {
		String parent = area.parentAreaCode();
		// Walking up from the new parent reaches the area only if the parent is
		// the area or lies beneath it.
		for (String code = parent; code != null; code = parentOf(code, areas)) {
			if (code.equals(area.areaCode())) {
				throw new DomainValidationException("PARKING_AREA_CYCLE",
						"A parking area cannot be placed under itself or an area beneath it.",
						Map.of("parkingAreaCode", area.areaCode()));
			}
		}
		if (parent != null && !areas.containsKey(parent)) {
			throw areaNotFound(parent);
		}
	}

	private static String parentOf(String areaCode, Map<String, ParkingArea> areas) {
		ParkingArea area = areas.get(areaCode);
		return area == null ? null : area.parentAreaCode();
	}

	private static boolean isOpen(ParkingArea area, Map<String, ParkingArea> areas) {
		return area.active() && (area.parentAreaCode() == null || isOpen(areas.get(area.parentAreaCode()), areas));
	}

	private AreaNode subtree(String areaCode) {
		List<AreaState> states = this.repository.findAreaWithDescendants(areaCode);
		if (states.isEmpty()) {
			throw areaNotFound(areaCode);
		}
		return node(states.getFirst(), childrenByParent(states));
	}

	private static Map<String, List<AreaState>> childrenByParent(List<AreaState> states) {
		return states.stream().filter(state -> state.area().parentAreaCode() != null)
				.collect(Collectors.groupingBy(state -> state.area().parentAreaCode()));
	}

	private static AreaNode node(AreaState state, Map<String, List<AreaState>> children) {
		return new AreaNode(state.area(), state.open(), children.getOrDefault(state.area().areaCode(), List.of())
				.stream().map(child -> node(child, children)).toList());
	}

	private static Map<String, ParkingArea> byCode(List<ParkingArea> areas) {
		return areas.stream().collect(Collectors.toMap(ParkingArea::areaCode, Function.identity()));
	}

	private static ParkingArea withActive(ParkingArea area, boolean active) {
		return new ParkingArea(area.areaCode(), area.parentAreaCode(), area.name(), area.notes(), active, area.audit());
	}

	private static DomainNotFoundException areaNotFound(String areaCode) {
		return new DomainNotFoundException("PARKING_AREA_NOT_FOUND", "The parking area was not found.",
				Map.of("parkingAreaCode", areaCode));
	}

	private void record(ActorContext actor, AuditAction action, String areaCode, Map<String, String> previous,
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
				AREA_TARGET, areaCode, null, changed, before, after, reason, null));
	}

	// The allowlist of the values an audit event may store.
	private static Map<String, String> auditValues(ParkingArea area) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("areaCode", area.areaCode());
		values.put("parentAreaCode", area.parentAreaCode());
		values.put("name", area.name());
		values.put("notes", area.notes());
		values.put("active", Boolean.toString(area.active()));
		return values;
	}

}
