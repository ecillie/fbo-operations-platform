package com.ecillie.fbomanager.aircraft;

import com.ecillie.fbomanager.administration.AdministrationModels.CustomerSummary;
import com.ecillie.fbomanager.shared.AuditMetadata;
import com.ecillie.fbomanager.shared.NaturalKey;

/** Aircraft catalog and physical-aircraft persistence models. */
public final class AircraftModels {

	private AircraftModels() {
	}

	public record AircraftCategory(String code, String name, String description, AuditMetadata audit) {
		public AircraftCategory {
			code = NaturalKey.code(code);
			name = NaturalKey.name(name);
		}
	}

	public record AircraftOperationType(String code, String name, String description, boolean active,
			AuditMetadata audit) {
		public AircraftOperationType {
			code = NaturalKey.code(code);
			name = NaturalKey.name(name);
		}
	}

	/** A null {@code active} selects operation types in either state. */
	public record AircraftOperationTypeFilter(Boolean active) {
	}

	public record AircraftManufacturer(String name, AuditMetadata audit) {
		public AircraftManufacturer {
			name = NaturalKey.name(name);
		}
	}

	public record AircraftModelKey(String manufacturerName, String modelName) {
		public AircraftModelKey {
			manufacturerName = NaturalKey.name(manufacturerName);
			modelName = NaturalKey.name(modelName);
		}
	}

	/**
	 * A null {@code manufacturerName} selects every manufacturer's models, a null
	 * {@code active} selects models in either state.
	 */
	public record AircraftModelFilter(String manufacturerName, Boolean active) {
		public AircraftModelFilter {
			manufacturerName = NaturalKey.optionalName(manufacturerName);
		}

		public AircraftModelFilter(Boolean active) {
			this(null, active);
		}
	}

	public record AircraftModel(AircraftModelKey key, String aircraftCategoryCode, String icaoTypeCode, boolean active,
			AuditMetadata audit) {
		public AircraftModel {
			if (key == null) {
				throw new IllegalArgumentException("key must not be null");
			}
			aircraftCategoryCode = NaturalKey.code(aircraftCategoryCode);
			icaoTypeCode = NaturalKey.optionalCode(icaoTypeCode);
		}
	}

	public record Aircraft(String tailNumber, AircraftModelKey modelKey, String operationTypeCode, String fuelTypeCode,
			Long ownerCustomerId, Long operatorCustomerId, String notes, boolean active, AuditMetadata audit) {
		public Aircraft {
			tailNumber = NaturalKey.identifier(tailNumber);
			if (modelKey == null) {
				throw new IllegalArgumentException("modelKey must not be null");
			}
			operationTypeCode = NaturalKey.code(operationTypeCode);
			fuelTypeCode = NaturalKey.code(fuelTypeCode);
		}
	}

	public record AircraftFuelType(String code, String name, String defaultUnit, boolean active) {
	}

	/** An aircraft without an owner or operator has a null summary for it. */
	public record AircraftDetail(Aircraft aircraft, AircraftModel model, AircraftCategory category,
			AircraftFuelType fuelType, CustomerSummary owner, CustomerSummary operator) {
	}

	public record AircraftFilter(Boolean active, String operationTypeCode, String categoryCode, String query) {
		public AircraftFilter {
			operationTypeCode = NaturalKey.optionalCode(operationTypeCode);
			categoryCode = NaturalKey.optionalCode(categoryCode);
			query = query == null ? null : NaturalKey.text(query);
		}
	}
}
