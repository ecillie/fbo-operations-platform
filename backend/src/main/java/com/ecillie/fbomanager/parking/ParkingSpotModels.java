package com.ecillie.fbomanager.parking;

import com.ecillie.fbomanager.parking.ParkingModels.ParkingSpot;
import com.ecillie.fbomanager.shared.NaturalKey;
import com.ecillie.fbomanager.shared.OperationalStatus;

public final class ParkingSpotModels {

	private ParkingSpotModels() {
	}

	/** The preference is null unless the spots were asked for by category. */
	public record SpotView(ParkingSpot spot, boolean occupied, boolean available, SpotPreference preference) {
	}

	/** The source code names the spot or the area that holds the rank. */
	public record SpotPreference(short rank, PreferenceSource source, String sourceCode) {
	}

	public enum PreferenceSource {
		SPOT, AREA
	}

	public record SpotViewFilter(String areaCode, OperationalStatus status, Boolean occupied, Boolean available,
			String preferredForCategory) {
		public SpotViewFilter {
			areaCode = NaturalKey.optionalCode(areaCode);
			preferredForCategory = NaturalKey.optionalCode(preferredForCategory);
		}
	}
}
