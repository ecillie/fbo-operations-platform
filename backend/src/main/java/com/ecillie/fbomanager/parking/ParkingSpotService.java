package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotView;
import com.ecillie.fbomanager.parking.ParkingSpotModels.SpotViewFilter;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

/**
 * Parking spots and their availability. Reads need {@code PARKING_READ} and
 * writes {@code PARKING_WRITE}. Each write answers the spot as read after the
 * change.
 */
public interface ParkingSpotService {

	SpotView spot(String spotCode, ActorContext actor);

	/**
	 * The area filter includes sub-areas and must name an existing area. A
	 * preferred category that no spot or area ranks gives an empty page.
	 */
	RepositoryPage<SpotView> spots(SpotViewFilter filter, RepositoryPageRequest page, ActorContext actor);

	/** The spot starts in service, whatever status is given. */
	SpotView createSpot(ParkingSpot spot, ActorContext actor);

	/** Replaces the area, name and notes, and keeps the stored status. */
	SpotView updateSpot(SpotUpdate update, ActorContext actor);

	/** The reason is kept in the audit log and may be null. */
	SpotView takeOutOfService(String spotCode, String reason, ActorContext actor);

	SpotView returnToService(String spotCode, ActorContext actor);

	/** The new values of the spot with this code. */
	record SpotUpdate(String spotCode, String areaCode, String name, String notes) {
		public SpotUpdate {
			spotCode = NaturalKey.code(spotCode);
			areaCode = NaturalKey.code(areaCode);
			name = NaturalKey.name(name);
		}
	}
}
