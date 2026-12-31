package com.ecillie.fbomanager.services;

import com.ecillie.fbomanager.services.ServiceModels.ServiceType;
import com.ecillie.fbomanager.shared.ActorContext;
import com.ecillie.fbomanager.shared.RepositoryPage;
import com.ecillie.fbomanager.shared.RepositoryPageRequest;

/** The catalog of service types. */
public interface ServiceTypeService {

	/** Returns all types when {@code active} is null. */
	RepositoryPage<ServiceType> types(Boolean active, RepositoryPageRequest page, ActorContext actor);

	ServiceType type(String code, ActorContext actor);

	/** The new type is always active. Creating an existing code is a conflict. */
	ServiceType createType(ServiceType type, ActorContext actor);

	/**
	 * Replaces the name, fuel flag and default unit of the type with this code and
	 * keeps its active state. The fuel flag cannot change once service requests use
	 * the type.
	 */
	ServiceType updateType(ServiceType type, ActorContext actor);

	/** The reason may be null. */
	ServiceType deactivateType(String code, String reason, ActorContext actor);

	ServiceType activateType(String code, ActorContext actor);

}
