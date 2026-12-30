package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import com.ecillie.fbomanager.shared.ActorContext;
import java.util.List;

/**
 * Parking areas, which nest. Closing an area closes everything beneath it.
 * Every write answers the changed area with its descendants as they are after
 * the change.
 */
public interface ParkingAreaService {

	/** The root areas, each with its descendants, siblings by code. */
	List<AreaNode> areas(ActorContext actor);

	AreaNode area(String areaCode, ActorContext actor);

	/** The new area is always active, also under a closed parent. */
	AreaNode createArea(ParkingArea area, ActorContext actor);

	/** Replaces the parent, name and notes and keeps the active state. */
	AreaNode updateArea(ParkingArea area, ActorContext actor);

	/** The reason may be null. */
	AreaNode deactivateArea(String areaCode, String reason, ActorContext actor);

	AreaNode activateArea(String areaCode, ActorContext actor);

	/** An area is open when it and every area above it are active. */
	record AreaNode(ParkingArea area, boolean open, List<AreaNode> children) {
	}

}
