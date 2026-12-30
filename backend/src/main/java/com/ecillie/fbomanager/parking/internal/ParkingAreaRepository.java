package com.ecillie.fbomanager.parking.internal;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingArea;
import java.util.List;

public interface ParkingAreaRepository {

	/** Fails with a unique conflict when the area code is taken. */
	ParkingArea insertArea(ParkingArea area);

	/** Replaces the parent, name, notes and active flag of the area by its code. */
	ParkingArea updateArea(ParkingArea area);

	/** Every area, parents before children and siblings by code. */
	List<AreaState> findAreas();

	/**
	 * The area followed by its descendants in the order of {@link #findAreas()};
	 * empty when the area is unknown.
	 */
	List<AreaState> findAreaWithDescendants(String areaCode);

	/**
	 * Locks every area, in code order, until the caller's transaction completes.
	 */
	List<ParkingArea> lockAreas();

	/**
	 * Locks the spots of the area and of everything under it, in code order, until
	 * the caller's transaction completes, and returns their codes.
	 */
	List<String> lockSpotsBeneath(String areaCode);

	/** An area is open when it and every area above it are active. */
	record AreaState(ParkingArea area, boolean open) {
	}

}
